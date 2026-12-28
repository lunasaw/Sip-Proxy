package io.github.lunasaw.gbproxy.client.transmit.request.bye;

import io.github.lunasaw.gbproxy.client.eventbus.event.ClientByeEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import javax.sip.Dialog;
import javax.sip.RequestEvent;
import javax.sip.message.Response;

import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.sip.common.transmit.ResponseCmd;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessorAbstract;
import io.github.lunasaw.sip.common.utils.SipUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import lombok.Getter;
import lombok.Setter;

/**
 * 客户端 BYE 请求处理器，接收平台下发的 BYE 请求，自动回 200 OK 并发布 {@link ClientByeEvent}。
 */
@Component("byeRequestProcessorClient")
@Getter
@Setter
@Slf4j
public class ByeRequestProcessorClient extends SipRequestProcessorAbstract {

    public static final String METHOD = "BYE";

    private String method = METHOD;

    @Autowired
    private ApplicationEventPublisher publisher;

    @Autowired(required = false)
    private io.github.lunasaw.sip.common.service.ClientDeviceSupplier supplier;

    @Override
    public void process(RequestEvent evt) {
        if (supplier != null && !supplier.acceptsBye(evt)) return;
        try {
            SIPRequest request = (SIPRequest) evt.getRequest();
            String fromUserId = SipUtils.getUserIdFromFromHeader(request);
            String toUserId = SipUtils.getUserIdFromToHeader(request);
            String callId = SipUtils.getCallId(request);

            log.debug("收到BYE请求: from={}, to={}, callId={}", fromUserId, toUserId, callId);

            ResponseCmd.sendResponse(Response.OK, evt);

            Dialog dialog = evt.getDialog();
            if (dialog != null) {
                publisher.publishEvent(new ClientByeEvent(this, dialog.getCallId().getCallId(), Response.OK));
            }

        } catch (Exception e) {
            log.error("处理BYE请求时发生异常: evt = {}", evt, e);
            ResponseCmd.sendResponse(Response.SERVER_INTERNAL_ERROR, evt);
        }
    }
}
