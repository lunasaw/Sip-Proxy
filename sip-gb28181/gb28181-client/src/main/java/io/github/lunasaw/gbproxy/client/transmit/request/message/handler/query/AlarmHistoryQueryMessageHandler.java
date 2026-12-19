package io.github.lunasaw.gbproxy.client.transmit.request.message.handler.query;

import io.github.lunasaw.gb28181.common.history.AlarmHistory;
import io.github.lunasaw.gb28181.common.history.AlarmHistoryXml;
import io.github.lunasaw.gbproxy.client.eventbus.internal.ClientListenerAdapter;
import io.github.lunasaw.gbproxy.client.transmit.cmd.ClientCommandSender;
import io.github.lunasaw.gbproxy.client.transmit.request.message.MessageClientHandlerAbstract;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.sip.RequestEvent;
import java.util.List;

/** Distinct route. No fallback to Query/Alarm, Notify/Alarm, or the subscription path. */
@Component
@RequiredArgsConstructor
public class AlarmHistoryQueryMessageHandler extends MessageClientHandlerAbstract {
    private final ClientListenerAdapter adapter;

    @Override public String getRootType() { return QUERY; }
    @Override public String getCmdType() { return AlarmHistory.COMMAND; }
    @Override public boolean needResponseAck() { return false; }

    @Override
    public void handForEvt(RequestEvent event) {
        DeviceSession session;
        List<AlarmHistory.Page> pages;
        try {
            var query = AlarmHistoryXml.readQuery(getXmlStr());
            if (!getClientDeviceSupplier().checkDevice(event)) throw new SecurityException();
            session = getDeviceSession(event);
            if (session.getToDevice() == null || !session.getSipId().equals(session.getToDevice().getUserId())) {
                throw new SecurityException();
            }
            pages = adapter.alarmHistory(session.getSipId(), session.getUserId(), query);
        } catch (UnsupportedOperationException disabled) {
            responseError(event, 501, "AlarmHistory disabled");
            return;
        } catch (SecurityException denied) {
            responseError(event, 403, "Forbidden");
            return;
        } catch (IllegalArgumentException malformed) {
            responseError(event, 400, "Invalid AlarmHistory");
            return;
        } catch (RuntimeException unavailable) {
            responseError(event, 480, "AlarmHistory unavailable");
            return;
        }
        responseAck(event);
        ClientCommandSender.sendAlarmHistory(session.getFromDevice(), session.getToDevice(), pages);
    }
}
