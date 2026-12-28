package io.github.lunasaw.gbproxy.client.transmit.request;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;

import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.sip.common.service.ClientDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.event.message.SipMessageRequestProcessorAbstract;
import io.github.lunasaw.sip.common.utils.SipUtils;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

/** 平台下发的 MESSAGE 和 SUBSCRIBE 共用客户端寻址与鉴权，不切换进程级身份。 */
@Getter
@Setter
@Slf4j
public abstract class ClientXmlRequestProcessor extends SipMessageRequestProcessorAbstract {
    @Autowired
    private ClientDeviceSupplier clientDeviceSupplier;

    @Override
    public void process(RequestEvent event) {
        process(event, event.getServerTransaction());
    }

    @Override
    public void process(RequestEvent event, ServerTransaction transaction) {
        try {
            if (!clientDeviceSupplier.checkDevice(event)) return;
            SIPRequest request = (SIPRequest) event.getRequest();
            String sipId = SipUtils.getUserIdFromFromHeader(request);
            var from = clientDeviceSupplier.getClientFromDevice(sipId);
            if (from == null) return;
            RequestEvent incoming = transaction != null && event.getServerTransaction() == null
                && javax.sip.message.Request.SUBSCRIBE.equals(request.getMethod())
                ? new RequestEvent(event.getSource(), transaction, event.getDialog(), request) : event;
            doMessageHandForEvt(incoming, from, transaction);
        } catch (RuntimeException failure) {
            log.warn("客户端信令处理失败: type={}", failure.getClass().getSimpleName());
        }
    }
}
