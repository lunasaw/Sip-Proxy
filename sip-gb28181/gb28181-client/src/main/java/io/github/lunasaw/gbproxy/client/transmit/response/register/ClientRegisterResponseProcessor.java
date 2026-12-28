package io.github.lunasaw.gbproxy.client.transmit.response.register;

import gov.nist.javax.sip.message.SIPResponse;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterChallengeEvent;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterFailureEvent;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterRedirectEvent;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientRegisterSuccessEvent;
import org.springframework.context.ApplicationEventPublisher;
import io.github.lunasaw.gbproxy.client.transmit.response.ClientAbstractSipResponseProcessor;
import io.github.lunasaw.sip.common.constant.SipHeaderConstants;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.service.ClientDeviceSupplier;
import io.github.lunasaw.sip.common.service.TimeSyncService;
import io.github.lunasaw.sip.common.transmit.SipSender;
import io.github.lunasaw.sip.common.transmit.SipMessageTransmitter;
import io.github.lunasaw.sip.common.transmit.request.RegisterAttempt;
import io.github.lunasaw.sip.common.utils.SipUtils;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.sip.ClientTransaction;
import javax.sip.ResponseEvent;
import javax.sip.address.SipURI;
import javax.sip.header.AuthorizationHeader;
import javax.sip.header.CSeqHeader;
import javax.sip.header.CallIdHeader;
import javax.sip.header.ViaHeader;
import javax.sip.header.ContactHeader;
import javax.sip.header.DateHeader;
import javax.sip.header.ExpiresHeader;
import javax.sip.header.Header;
import javax.sip.header.WWWAuthenticateHeader;
import javax.sip.message.Request;
import javax.sip.message.Response;
import java.util.Calendar;

/**
 * Register响应处理器
 * 只负责SIP协议层面的处理，业务逻辑通过RegisterProcessorHandler接口实现
 * 这个是客户端发起的REGISTER后，服务端回复的REGISTER响应处理器
 *
 * @author luna
 */
@Slf4j
@Getter
@Setter
@Component("clientRegisterResponseProcessor")
public class ClientRegisterResponseProcessor extends ClientAbstractSipResponseProcessor {

    public static final String METHOD = "REGISTER";

    private String method = METHOD;

    @Autowired
    private ClientDeviceSupplier deviceSupplier;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired
    private TimeSyncService timeSyncService;

    /**
     * 处理Register响应
     *
     * @param evt 事件
     */
    @Override
    public void process(ResponseEvent evt) {
        try {
            SIPResponse response = (SIPResponse) evt.getResponse();
            String callId = response.getCallIdHeader().getCallId();
            if (StringUtils.isBlank(callId)) {
                log.warn("Register响应处理失败：callId为空");
                return;
            }

            String toUserId = SipUtils.getUserIdFromToHeader(response);
            int statusCode = response.getStatusCode();

            if (statusCode == Response.UNAUTHORIZED) {
                handleUnauthorizedResponse(evt, toUserId, callId);
            } else if (statusCode == Response.OK) {
                // 处理注册成功，包括时间同步
                handleRegisterSuccess(response, toUserId);
            } else if (statusCode == Response.MOVED_TEMPORARILY || statusCode == Response.MOVED_PERMANENTLY) {
                // GB28181-2022 §9.1.2.3 注册重定向：解析 Contact 头中的新 SIP 服务器地址，重新发起 REGISTER
                handleRedirectResponse(evt, response, toUserId, callId);
            } else {
                publisher.publishEvent(new ClientRegisterFailureEvent(this, toUserId, statusCode));
                log.warn("Register失败：toUserId = {}, statusCode = {}", toUserId, statusCode);
            }
        } catch (Exception e) {
            log.error("处理Register响应异常：evt = {}", evt, e);
        }
    }

    /**
     * 处理未授权响应
     *
     * @param evt      响应事件
     * @param toUserId 目标用户ID
     * @param callId   呼叫ID
     */
    private void handleUnauthorizedResponse(ResponseEvent evt, String toUserId, String callId) {
        ClientTransaction tx = evt.getClientTransaction();
        Request original = tx == null ? null : tx.getRequest();
        // 迟到、重复或未匹配到本地事务的响应不能触发新的注册。
        if (original == null || !Request.REGISTER.equals(original.getMethod())
                || !(original.getHeader(CallIdHeader.NAME) instanceof CallIdHeader id)
                || !callId.equals(id.getCallId())
                || !(original.getHeader(CSeqHeader.NAME) instanceof CSeqHeader seq)
                || !(evt.getResponse().getHeader(CSeqHeader.NAME) instanceof CSeqHeader reply)
                || !Request.REGISTER.equals(reply.getMethod()) || seq.getSeqNumber() != reply.getSeqNumber()) {
            return;
        }

        WWWAuthenticateHeader www = (WWWAuthenticateHeader) evt.getResponse().getHeader(WWWAuthenticateHeader.NAME);
        if (original.getHeader(AuthorizationHeader.NAME) != null
                || !(tx.getApplicationData() instanceof RegisterAttempt attempt)
                || www == null || !"Digest".equalsIgnoreCase(www.getScheme())
                || StringUtils.isAnyBlank(www.getNonce(), www.getRealm())) {
            publisher.publishEvent(new ClientRegisterFailureEvent(this, toUserId, Response.UNAUTHORIZED));
            return;
        }

        try {
            Request retry = attempt.respond(original, www);
            if (retry == null) return;
            publisher.publishEvent(new ClientRegisterChallengeEvent(this, toUserId, callId));
            ViaHeader via = (ViaHeader) original.getHeader(ViaHeader.NAME);
            SipMessageTransmitter.transmitStateful(via.getHost(), retry);
        } catch (RuntimeException e) {
            log.warn("注册认证请求发送失败: callId={}, type={}", callId, e.getClass().getSimpleName());
            publisher.publishEvent(new ClientRegisterFailureEvent(this, toUserId, Response.UNAUTHORIZED));
        }
    }

    /**
     * GB28181-2022 §9.1.2.3 注册重定向（302 / 301）。
     *
     * <p>从 302 响应的 Contact 头提取新 SIP 服务器地址，重新对该新地址发起 REGISTER。
     * 同时发布 {@link ClientRegisterRedirectEvent}，便于业务层做审计。
     */
    private void handleRedirectResponse(ResponseEvent evt, SIPResponse response, String originalToUserId, String callId) {
        try {
            ContactHeader contactHeader = (ContactHeader) response.getHeader(ContactHeader.NAME);
            if (contactHeader == null) {
                log.warn("Register 重定向响应缺少 Contact 头，按失败处理: callId = {}", callId);
                publisher.publishEvent(new ClientRegisterFailureEvent(this, originalToUserId, response.getStatusCode()));
                return;
            }
            javax.sip.address.Address contactAddress = contactHeader.getAddress();
            if (!(contactAddress.getURI() instanceof SipURI redirectUri)) {
                log.warn("Register 重定向响应 Contact 不是 SIP URI: {}", contactAddress.getURI());
                publisher.publishEvent(new ClientRegisterFailureEvent(this, originalToUserId, response.getStatusCode()));
                return;
            }
            String redirectUserId = redirectUri.getUser();
            String redirectHost = redirectUri.getHost();
            int redirectPort = redirectUri.getPort();
            ExpiresHeader expiresHeader = (ExpiresHeader) response.getHeader(ExpiresHeader.NAME);
            Integer expires = expiresHeader == null ? null : expiresHeader.getExpires();

            // 发布事件供业务层观察
            publisher.publishEvent(new ClientRegisterRedirectEvent(this, originalToUserId,
                    contactAddress.toString(), redirectUserId, redirectHost,
                    redirectPort > 0 ? redirectPort : null, expires));

            // 协议层自动按新地址重新注册
            FromDevice fromDevice = deviceSupplier.getClientFromDevice();
            if (fromDevice == null) {
                log.error("注册重定向失败：本端 FromDevice 为空");
                return;
            }
            ToDevice newServer = ToDevice.getInstance(redirectUserId,
                    redirectHost,
                    redirectPort > 0 ? redirectPort : 5060);
            int expire = expires != null ? expires : 3600;

            log.info("收到 302 注册重定向：旧 toUserId={}, 新目标={}@{}:{}, callId={}",
                    originalToUserId, redirectUserId, redirectHost, redirectPort, callId);

            // 直接发起新的 REGISTER（按 RFC 3261 §8.3 应当用新事务，新 callId）
            // 仅对与已配置端点一致的上级使用其凭据，不能把原上级凭据转发给重定向目标。
            ToDevice configured = deviceSupplier.getToDevice(redirectUserId);
            if (configured != null && redirectHost.equalsIgnoreCase(configured.getIp())
                    && newServer.getPort() == configured.getPort()) {
                newServer.setPassword(configured.getPassword());
                newServer.setTransport(configured.getTransport());
            }
            SipSender.doRegisterRequest(fromDevice, newServer, expire);
        } catch (Exception e) {
            log.error("处理注册重定向异常: callId = {}", callId, e);
            publisher.publishEvent(new ClientRegisterFailureEvent(this, originalToUserId, response.getStatusCode()));
        }
    }

    /**
     * 处理注册成功响应，包括时间同步
     *
     * @param response 注册成功响应
     * @param toUserId 目标用户ID
     */
    private void handleRegisterSuccess(SIPResponse response, String toUserId) {
        try {
            // GBT-28181-2022 附录 I：解析平台 X-GB-Ver 头
            String peerProtocolVersion = parsePeerProtocolVersion(response);

            // 发布注册成功事件（携带对端协议版本）
            publisher.publishEvent(new ClientRegisterSuccessEvent(this, toUserId, peerProtocolVersion));
            log.info("Register成功：toUserId = {}, peerProtocolVersion = {}", toUserId, peerProtocolVersion);

            // 处理SIP校时 - 从Date头域同步时间
            handleSipTimeSync(response);

        } catch (Exception e) {
            log.error("处理注册成功响应异常：toUserId = {}", toUserId, e);
        }
    }

    /**
     * GBT-28181-2022 附录 I：从注册响应头里解析对端 X-GB-Ver 协议版本号。
     * 缺失时返回 null，表示对端为 2016 之前实现。
     */
    private String parsePeerProtocolVersion(SIPResponse response) {
        Header header = response.getHeader(SipHeaderConstants.X_GB_VER_HEADER);
        if (header == null) {
            return null;
        }
        String headerValue = header.toString();
        int colonIdx = headerValue.indexOf(':');
        if (colonIdx <= 0) {
            return null;
        }
        String version = headerValue.substring(colonIdx + 1).trim();
        return version.isEmpty() ? null : version;
    }

    /**
     * 处理SIP校时
     *
     * @param response SIP响应消息
     */
    private void handleSipTimeSync(SIPResponse response) {
        try {
            DateHeader dateHeader = (DateHeader) response.getHeader(DateHeader.NAME);
            if (dateHeader == null) {
                log.debug("未找到Date头域，跳过SIP校时");
                return;
            }

            // 获取Date头域的值
            Calendar calendar = dateHeader.getDate();
            // 将Calendar转换为标准的ISO格式字符串
            String dateValue = String.format("%04d-%02d-%02dT%02d:%02d:%02d",
                    calendar.get(Calendar.YEAR),
                    calendar.get(Calendar.MONTH) + 1, // Calendar.MONTH 是从0开始的
                    calendar.get(Calendar.DAY_OF_MONTH),
                    calendar.get(Calendar.HOUR_OF_DAY),
                    calendar.get(Calendar.MINUTE),
                    calendar.get(Calendar.SECOND));
            log.debug("收到Date头域：{}", dateValue);

            // 执行时间同步
            boolean syncSuccess = timeSyncService.syncTimeFromSip(dateValue);
            if (syncSuccess) {
                log.info("SIP校时成功");
                
                // 检查是否需要进一步校时
                if (timeSyncService.needsTimeSync()) {
                    log.warn("时间偏差仍然较大，建议检查系统时间设置");
                }
            } else {
                log.warn("SIP校时失败");
            }

        } catch (Exception e) {
            log.error("SIP校时处理异常", e);
        }
    }
}
