package io.github.lunasaw.gbproxy.server.transmit.request.register;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import javax.sip.header.AuthorizationHeader;
import javax.sip.header.ContactHeader;
import javax.sip.header.Header;
import javax.sip.header.ViaHeader;
import javax.sip.header.WWWAuthenticateHeader;
import javax.sip.message.Request;
import javax.sip.message.Response;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import com.luna.common.date.DateUtils;

import gov.nist.javax.sip.header.SIPDateHeader;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gb28181.common.entity.GbSipDate;
import io.github.lunasaw.gbproxy.server.ingress.GbIngressRegistry;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerLifecycleEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.ServerAbstractSipRequestProcessor;
import io.github.lunasaw.sip.common.constant.SipHeaderConstants;
import io.github.lunasaw.sip.common.entity.RemoteAddressInfo;
import io.github.lunasaw.sip.common.entity.SipTransaction;
import io.github.lunasaw.sip.common.service.RegistrationDecision;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.ResponseCmd;
import io.github.lunasaw.sip.common.transmit.request.GbExtensionHeaderDecorator;
import io.github.lunasaw.sip.common.utils.SipRequestUtils;
import io.github.lunasaw.sip.common.utils.SipUtils;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

/**
 * REGISTER 请求处理器：协议层完成 401 挑战 / 200 OK，业务侧通过事件总线感知。
 *
 * <p>密码校验下沉到 {@link ServerDeviceSupplier#authenticateRegistration(String, SIPRequest)}，
 * 默认兼容原 {@link ServerDeviceSupplier#authenticate(String, SIPRequest)}，仅显式核验可授予可信代次。
 * 业务方一般实现为
 * {@code DigestServerAuthenticationHelper.doAuthenticatePlainTextPassword(request, password)}。
 *
 * <p>注：本版本去除了基于 callId 的续订快路径，所有 REGISTER 都走完整 401→Auth→200 OK，
 * 简化状态管理。
 *
 * @author luna
 */
@Getter
@Setter
@Component("serverRegisterRequestProcessor")
@Slf4j
public class ServerRegisterRequestProcessor extends ServerAbstractSipRequestProcessor {

    public static final String METHOD = "REGISTER";

    private String method = METHOD;

    @Autowired
    private ServerDeviceSupplier serverDeviceSupplier;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired
    private GbIngressRegistry ingress;

    @Override
    public Consumer<ServerTransaction> prepare(RequestEvent evt) {
        if (ingress == null) {
            return null;
        }
        SIPRequest original = (SIPRequest) evt.getRequest();
        SIPRequest frozen = (SIPRequest) original.clone();
        var attempt = ingress.begin(original);
        return new PreparedRegistration(evt, frozen, attempt);
    }

    /** Prepared registrations also need cleanup when an executor rejects submission. */
    private final class PreparedRegistration implements Consumer<ServerTransaction>, AutoCloseable {
        private final RequestEvent event;
        private final SIPRequest request;
        private final GbIngressRegistry.Attempt attempt;

        PreparedRegistration(RequestEvent event, SIPRequest request, GbIngressRegistry.Attempt attempt) {
            this.event = event;
            this.request = request;
            this.attempt = attempt;
        }

        @Override
        public void accept(ServerTransaction transaction) {
            process(event, request, attempt, transaction);
        }

        @Override
        public void close() {
            if (attempt != null) {
                attempt.finish();
            }
        }
    }

    @Override
    public void process(RequestEvent evt) {
        process(evt, (SIPRequest) evt.getRequest(), null, null);
    }

    private void process(RequestEvent evt, SIPRequest request, GbIngressRegistry.Attempt attempt,
                         ServerTransaction transaction) {
        try {
            int expires = request.getExpires().getExpires();
            boolean isRegister = expires > 0;
            String userId = SipUtils.getUserIdFromFromHeader(request);

            log.debug("处理{}请求，过期时间 = {}", isRegister ? "注册" : "注销", expires);

            RegisterInfo registerInfo = buildRegisterInfo(request, expires);
            SipTransaction sipTransaction = SipUtils.getSipTransaction(request);

            processRegistration(evt, request, userId, registerInfo, sipTransaction, isRegister, attempt, transaction);
        } catch (Exception e) {
            log.error("处理REGISTER请求异常, type={}", e.getClass().getSimpleName());
        } finally {
            if (attempt != null) {
                attempt.finish();
            }
        }
    }

    private void processRegistration(RequestEvent evt, SIPRequest request, String userId,
                                     RegisterInfo registerInfo, SipTransaction sipTransaction, boolean isRegister,
                                     GbIngressRegistry.Attempt attempt, ServerTransaction transaction) {
        AuthorizationHeader authHead = (AuthorizationHeader) request.getHeader(AuthorizationHeader.NAME);
        if (authHead == null) {
            sendAuthChallenge(evt, userId, attempt, transaction);
            return;
        }

        RegistrationDecision decision = serverDeviceSupplier.authenticateRegistration(userId, request);
        if (decision == null || decision == RegistrationDecision.DENIED) {
            log.warn("REGISTER鉴权失败");
            if (attempt != null) {
                attempt.finish();
            }
            ResponseCmd.sendResponse(Response.FORBIDDEN, "Forbidden", evt, transaction);
            return;
        }

        if (attempt != null) {
            attempt.beforeSuccessResponse();
        }
        List<Header> okHeaderList = getRegisterOkHeaderList(request);
        boolean confirmed = ResponseCmd.response(Response.OK).phrase("OK").requestEvent(evt)
                .serverTransaction(transaction).headers(okHeaderList).sendAndConfirmTransaction();
        var session = attempt == null ? null : attempt.accepted(
                confirmed ? decision : RegistrationDecision.UNVERIFIED, userId, registerInfo.getExpire());
        if (isRegister) {
            publisher.publishEvent(ServerLifecycleEvent.register(this, userId, registerInfo, session));
            publisher.publishEvent(ServerLifecycleEvent.online(this, userId, sipTransaction));
        } else {
            publisher.publishEvent(ServerLifecycleEvent.offline(this, userId, registerInfo, sipTransaction, session));
        }
    }

    private void sendAuthChallenge(RequestEvent evt, String userId, GbIngressRegistry.Attempt attempt,
                                   ServerTransaction transaction) {
        String nonce = DigestServerAuthenticationHelper.generateNonce();
        try {
            WWWAuthenticateHeader wwwAuthenticateHeader =
                    SipRequestUtils.createWWWAuthenticateHeader(DigestServerAuthenticationHelper.DEFAULT_SCHEME,
                            "3402000000", nonce, DigestServerAuthenticationHelper.DEFAULT_ALGORITHM);

            // GBT-28181-2022 附录 I：401 挑战响应也需携带 X-GB-Ver
            List<Header> headers = new ArrayList<>();
            headers.add(wwwAuthenticateHeader);
            Header xGbVer = buildXGbVerHeader();
            if (xGbVer != null) {
                headers.add(xGbVer);
            }

            if (attempt != null) {
                attempt.challenge(nonce);
            }
            boolean confirmed = ResponseCmd.response(Response.UNAUTHORIZED).phrase("Unauthorized").requestEvent(evt)
                    .serverTransaction(transaction).headers(headers).sendAndConfirmTransaction();
            if (!confirmed && attempt != null) {
                attempt.cancelChallenge(nonce);
            }
            publisher.publishEvent(ServerLifecycleEvent.challenge(this, userId));
        } catch (Exception e) {
            if (attempt != null) {
                attempt.cancelChallenge(nonce);
            }
            log.error("发送认证挑战失败, type={}", e.getClass().getSimpleName());
        }
    }

    private RegisterInfo buildRegisterInfo(SIPRequest request, int expires) {
        RegisterInfo registerInfo = new RegisterInfo();
        registerInfo.setExpire(expires);
        registerInfo.setRegisterTime(DateUtils.getCurrentDate());

        ViaHeader reqViaHeader = (ViaHeader) request.getHeader(ViaHeader.NAME);
        String transport = reqViaHeader.getTransport();
        registerInfo.setTransport("TCP".equalsIgnoreCase(transport) ? "TCP" : "UDP");

        String receiveIp = request.getLocalAddress().getHostAddress();
        RemoteAddressInfo remoteAddressInfo = SipUtils.getRemoteAddressFromRequest(request);

        registerInfo.setLocalIp(receiveIp);
        registerInfo.setRemotePort(remoteAddressInfo.getPort());
        registerInfo.setRemoteIp(remoteAddressInfo.getIp());

        // GBT-28181-2022 附录 I：解析对端协议版本
        Header peerVerHeader = request.getHeader(SipHeaderConstants.X_GB_VER_HEADER);
        if (peerVerHeader != null) {
            registerInfo.setPeerProtocolVersion(extractHeaderValue(peerVerHeader));
        }
        // GBT-28181-2022 §8.3：解析对端 Note / Monitor-User-Identity
        Header noteHeader = request.getHeader(SipHeaderConstants.NOTE_HEADER);
        if (noteHeader != null) {
            registerInfo.setPeerNote(extractHeaderValue(noteHeader));
        }
        Header muiHeader = request.getHeader(SipHeaderConstants.MONITOR_USER_IDENTITY_HEADER);
        if (muiHeader != null) {
            registerInfo.setPeerMonitorUserIdentity(extractHeaderValue(muiHeader));
        }

        return registerInfo;
    }

    /**
     * 把 JAIN-SIP 头域 {@code "Name: value\r\n"} 转换为纯 value，解析失败返回 null。
     */
    private static String extractHeaderValue(Header header) {
        String headerValue = header.toString();
        int colonIdx = headerValue.indexOf(':');
        if (colonIdx <= 0) {
            return null;
        }
        String trimmed = headerValue.substring(colonIdx + 1).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private List<Header> getRegisterOkHeaderList(Request request) {
        List<Header> list = new ArrayList<>();
        SIPDateHeader dateHeader = new SIPDateHeader();
        GbSipDate gbSipDate = new GbSipDate(Calendar.getInstance(Locale.ENGLISH).getTimeInMillis());
        dateHeader.setDate(gbSipDate);
        list.add(dateHeader);
        list.add(request.getHeader(ContactHeader.NAME));
        list.add(request.getExpires());

        // GBT-28181-2022 附录 I：200 OK 响应中携带平台 X-GB-Ver
        Header xGbVer = buildXGbVerHeader();
        if (xGbVer != null) {
            list.add(xGbVer);
        }
        return list;
    }

    /**
     * GBT-28181-2022 附录 I：构造 X-GB-Ver 头域，配置缺失时返回 null（向后兼容）。
     */
    private Header buildXGbVerHeader() {
        GbExtensionHeaderDecorator decorator = GbExtensionHeaderDecorator.getInstance();
        if (decorator == null) {
            return null;
        }
        String version = decorator.getProperties().getProtocolVersion();
        if (version == null || version.isBlank()) {
            return null;
        }
        return SipRequestUtils.createHeader(SipHeaderConstants.X_GB_VER_HEADER, version);
    }
}
