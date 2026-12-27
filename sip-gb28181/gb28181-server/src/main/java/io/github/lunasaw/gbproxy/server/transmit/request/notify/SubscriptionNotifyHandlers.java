package io.github.lunasaw.gbproxy.server.transmit.request.notify;

import io.github.lunasaw.gbproxy.server.transmit.request.message.notify.AlarmNotifyMessageHandler;
import io.github.lunasaw.gbproxy.server.transmit.request.message.notify.MobilePositionNotifyMessageHandler;
import io.github.lunasaw.gbproxy.server.transmit.request.notify.catalog.CatalogNotifyHandler;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import javax.sip.message.Request;

/** Preserve unsolicited MESSAGE support and route the same payload inside a SUBSCRIBE dialog. */
public final class SubscriptionNotifyHandlers {
    private SubscriptionNotifyHandlers() {}

    @Component
    public static final class Catalog extends CatalogNotifyHandler {
        public Catalog(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) { super(publisher, supplier); }
        @Override public String getMethod() { return Request.NOTIFY; }
    }

    @Component
    public static final class Position extends MobilePositionNotifyMessageHandler {
        public Position(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) { super(publisher, supplier); }
        @Override public String getMethod() { return Request.NOTIFY; }
    }

    @Component
    public static final class Alarm extends AlarmNotifyMessageHandler {
        public Alarm(ApplicationEventPublisher publisher, ServerDeviceSupplier supplier) { super(publisher, supplier); }
        @Override public String getMethod() { return Request.NOTIFY; }
    }
}
