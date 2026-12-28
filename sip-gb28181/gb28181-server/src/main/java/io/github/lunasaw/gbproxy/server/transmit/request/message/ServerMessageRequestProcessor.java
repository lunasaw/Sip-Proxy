package io.github.lunasaw.gbproxy.server.transmit.request.message;

import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import io.github.lunasaw.gbproxy.server.ingress.GbIngressRegistry;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.service.ServerMessageRequestInterceptor;
import io.github.lunasaw.sip.common.transmit.event.message.SipMessageRequestProcessorAbstract;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import java.util.function.Consumer;
import java.util.List;

/**
 * Server模块MESSAGE请求处理器
 *
 * @author luna
 */
@Component("serverMessageRequestProcessor")
@Getter
@Setter
@Slf4j
public class ServerMessageRequestProcessor extends SipMessageRequestProcessorAbstract {

    public static final String METHOD = "MESSAGE";

    private String method = METHOD;

    @Autowired
    private ServerDeviceSupplier serverDeviceSupplier;

    @Autowired
    private GbIngressRegistry ingress;

    @Autowired(required = false)
    private List<ServerMessageRequestInterceptor> requestInterceptors = List.of();

    @Override
    public Consumer<ServerTransaction> prepare(RequestEvent evt) {
        SIPRequest request = (SIPRequest) evt.getRequest();
        var capture = ingress == null ? null : ingress.prepareAlarm(request);
        byte[] bytes = request.getRawContent();
        if (bytes == null || bytes.length > GbIngressRegistry.MAX_BODY_BYTES) {
            return null;
        }
        byte[] frozen = bytes.clone();
        GbAlarmReceipt receipt = capture == null ? null : capture.apply(frozen);
        return tx -> process(evt, tx, frozen, receipt);
    }

    @Override
    public void process(RequestEvent evt) {
        process(evt, null);
    }

    @Override
    public void process(RequestEvent evt, ServerTransaction serverTransaction) {
        process(evt, serverTransaction, evt.getRequest().getRawContent(), null);
    }

    private void process(RequestEvent evt, ServerTransaction serverTransaction, byte[] body, GbAlarmReceipt receipt) {
        try {
            if (serverDeviceSupplier.isClientRequest(evt)) return;
            for (ServerMessageRequestInterceptor interceptor : requestInterceptors) {
                if (interceptor != null && interceptor.intercept(evt, serverTransaction, body)) return;
            }
            if (!serverDeviceSupplier.checkDevice(evt)) {
                log.warn("MESSAGE请求权限验证失败");
                return;
            }

            FromDevice fromDevice = serverDeviceSupplier.getServerFromDevice();
            if (fromDevice == null) {
                log.warn("MESSAGE请求无法获取发送设备信息");
                return;
            }

            processMessageRequest(evt, fromDevice, serverTransaction, body, receipt);

        } catch (Exception e) {
            log.error("处理MESSAGE请求异常, type={}", e.getClass().getSimpleName());
        }
    }

}
