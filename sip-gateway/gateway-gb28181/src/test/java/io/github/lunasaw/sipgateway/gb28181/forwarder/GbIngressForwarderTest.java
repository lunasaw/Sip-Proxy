package io.github.lunasaw.sipgateway.gb28181.forwarder;

import io.github.lunasaw.gb28181.common.entity.notify.DeviceAlarmNotify;
import io.github.lunasaw.gbproxy.server.api.DeviceLifecycleListener;
import io.github.lunasaw.gbproxy.server.api.DeviceNotifyListener;
import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import io.github.lunasaw.gbproxy.server.api.ingress.GbRegistrationSession;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerLifecycleEvent;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerNotifyEvent;
import io.github.lunasaw.gbproxy.server.transmit.event.internal.ServerListenerAdapter;
import io.github.lunasaw.gbproxy.server.transmit.request.register.RegisterInfo;
import io.github.lunasaw.sip.common.entity.SipTransaction;
import io.github.lunasaw.sipgateway.core.api.BusinessNotifier;
import io.github.lunasaw.sipgateway.core.api.envelope.GatewayEvent;
import io.github.lunasaw.sipgateway.core.config.GatewayProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
class GbIngressForwarderTest {
    private final GbRegistrationSession session = mock(GbRegistrationSession.class);
    private final GbAlarmReceipt receipt = new GbAlarmReceipt(Instant.EPOCH, session, "channel", "1", "5", "2", null, "1", new Object());
    private final DeviceAlarmNotify alarm = new DeviceAlarmNotify("Alarm", "1", "channel");
    private final RegisterInfo info = new RegisterInfo();
    private final SipTransaction tx = new SipTransaction();

    @Test
    void contextualDeliveryAndOriginalListenerReceiveOneEventEachWithoutChangingTheEnvelope() {
        List<GatewayEvent> events = new ArrayList<>();
        List<Object> contexts = new ArrayList<>();
        var notifier = new BusinessNotifier() {
            public void notify(GatewayEvent event) {
                events.add(event);
            }

            public void notify(GatewayEvent event, Object context) {
                events.add(event);
                contexts.add(context);
            }
        };
        var old = mock(DeviceNotifyListener.class, CALLS_REAL_METHODS);
        var oldLife = mock(DeviceLifecycleListener.class, CALLS_REAL_METHODS);
        var adapter = adapter(notifier, old, oldLife);
        adapter.on(ServerLifecycleEvent.register(this, "sender", info, session));
        adapter.on(new ServerNotifyEvent(this, "channel", alarm, receipt));
        adapter.on(ServerLifecycleEvent.offline(this, "sender", info, tx, session));
        assertThat(events).extracting(GatewayEvent::type).containsExactly("gb28181.Lifecycle.Register",
                "gb28181.Notify.Alarm", "gb28181.Lifecycle.Offline");
        assertThat(contexts).containsExactly(session, receipt, session);
        assertThat(events.get(1).deviceId()).isEqualTo("channel");
        assertThat(events.get(1).payload()).containsEntry("sn", "1").doesNotContainKeys("session", "receipt", "binding");
        assertThat(events.get(1).timestampMs()).isPositive();
        verify(old).onAlarmNotify("channel", alarm);
        verify(oldLife).onDeviceRegister("sender", info);
        verify(oldLife).onDeviceOffline("sender", info, tx);
        assertThat(receipt.toString()).doesNotContain("channel", receipt.binding().toString());
    }

    @Test
    void previousNotifierAndOriginalEventConstructorsStillDeliverExactlyOnce() {
        List<GatewayEvent> events = new ArrayList<>();
        var adapter = adapter(events::add, new DeviceNotifyListener() {}, new DeviceLifecycleListener() {});
        adapter.on(ServerLifecycleEvent.register(this, "sender", info));
        adapter.on(new ServerNotifyEvent(this, "channel", alarm));
        adapter.on(new ServerNotifyEvent(this, "channel", alarm, receipt));
        adapter.on(ServerLifecycleEvent.offline(this, "sender", info, tx));
        assertThat(events).extracting(GatewayEvent::type).containsExactly("gb28181.Lifecycle.Register",
                "gb28181.Notify.Alarm", "gb28181.Notify.Alarm", "gb28181.Lifecycle.Offline");
        assertThat(events.get(1).payload()).isEqualTo(events.get(2).payload());
    }

    private ServerListenerAdapter adapter(BusinessNotifier notifier, DeviceNotifyListener old, DeviceLifecycleListener oldLife) {
        var gateway = new Gb28181EventForwarder(notifier, null, new GatewayProperties(), null);
        ObjectProvider<List<DeviceNotifyListener>> notifications = mock(ObjectProvider.class);
        ObjectProvider<List<DeviceLifecycleListener>> lifecycle = mock(ObjectProvider.class);
        when(notifications.getIfAvailable()).thenReturn(List.of(old, gateway));
        when(lifecycle.getIfAvailable()).thenReturn(List.of(oldLife, gateway));
        return new ServerListenerAdapter(null, notifications, lifecycle, null);
    }
}
