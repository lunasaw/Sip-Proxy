package io.github.lunasaw.gbproxy.server.transmit.request.message.response;

import io.github.lunasaw.gb28181.common.history.AlarmHistory;
import io.github.lunasaw.gb28181.common.history.AlarmHistoryXml;
import io.github.lunasaw.gbproxy.server.transmit.cmd.ServerCommandSender;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerQueryResponseEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.message.MessageServerHandlerAbstract;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import javax.sip.RequestEvent;

/** Deliver only a complete, correlated result to the response listener. Never publish ServerNotifyEvent. */
@Component
@Slf4j
public class AlarmHistoryResponseMessageHandler extends MessageServerHandlerAbstract {
    private final ServerCommandSender sender;

    public AlarmHistoryResponseMessageHandler(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier,
                                              ServerCommandSender sender) {
        super(publisher, supplier);
        this.sender = sender;
    }

    @Override public String getRootType() { return RESPONSE; }
    @Override public String getCmdType() { return AlarmHistory.COMMAND; }
    @Override public boolean needResponseAck() { return false; }

    @Override
    public void handForEvt(RequestEvent event) {
        var session = getDeviceSession(event);
        if (!preCheck(event) || !session.getSipId().equals(serverDeviceSupplier.getServerFromDevice().getUserId())) {
            responseError(event, 403, "Forbidden");
            return;
        }
        AlarmHistory.Result result;
        try {
            result = sender.acceptAlarmHistoryPage(session.getUserId(), AlarmHistoryXml.readPage(getXmlStr()));
        } catch (IllegalArgumentException malformed) {
            responseError(event, 400, "Invalid AlarmHistory");
            return;
        } catch (IllegalStateException unknown) {
            responseError(event, 481, "No matching AlarmHistory query");
            return;
        }
        responseAck(event);
        if (result != null) {
            try {
                publisher.publishEvent(new ServerQueryResponseEvent(this, session.getUserId(), result.query().sn(), result));
            } catch (RuntimeException observerError) {
                log.error("AlarmHistory listener failed after receipt");
            }
        }
    }
}
