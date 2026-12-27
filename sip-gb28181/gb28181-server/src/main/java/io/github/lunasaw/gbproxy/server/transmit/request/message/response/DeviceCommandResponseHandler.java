package io.github.lunasaw.gbproxy.server.transmit.request.message.response;

import io.github.lunasaw.gb28181.common.entity.response.DeviceCommandResponse;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerQueryResponseEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.message.MessageServerHandlerAbstract;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import javax.sip.RequestEvent;

/** Only dispatch explicitly supported MESSAGE Response types. Never treat a history result as an alarm. */
public abstract class DeviceCommandResponseHandler extends MessageServerHandlerAbstract {
    private final String type;

    DeviceCommandResponseHandler(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier, String type) {
        super(publisher, supplier);
        this.type = type;
    }

    @Override public String getRootType() { return RESPONSE; }
    @Override public String getCmdType() { return type; }

    @Override
    public void handForEvt(RequestEvent event) {
        if (!preCheck(event)) return;
        var session = getDeviceSession(event);
        var result = parseXml(DeviceCommandResponse.class);
        if (session == null || result == null || !type.equals(result.getCmdType())
                || result.getDeviceId() == null || result.getSn() == null || result.getSn().isBlank()) return;
        // PTZ addresses a channel. Route by the verified SIP sender, never by the XML channel ID.
        // The platform resolves the channel under this parent before displaying a receipt.
        boolean channelPtz = "DeviceControl".equals(type) && "PTZCmd".equals(result.getControlType())
                && result.getDeviceId().matches("[0-9]{20}");
        if (!channelPtz && !session.getUserId().equals(result.getDeviceId())) return;
        publisher.publishEvent(new ServerQueryResponseEvent(this, session.getUserId(), result.getSn(), result));
    }

    @Component
    public static final class Control extends DeviceCommandResponseHandler {
        public Control(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) {
            super(publisher, supplier, "DeviceControl");
        }
    }

    @Component
    public static final class Broadcast extends DeviceCommandResponseHandler {
        public Broadcast(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) {
            super(publisher, supplier, "Broadcast");
        }
    }

    @Component
    public static final class Alarm extends DeviceCommandResponseHandler {
        public Alarm(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) {
            super(publisher, supplier, "Alarm");
        }
    }

    @Component
    public static final class Position extends DeviceCommandResponseHandler {
        public Position(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) {
            super(publisher, supplier, "MobilePosition");
        }
    }
}
