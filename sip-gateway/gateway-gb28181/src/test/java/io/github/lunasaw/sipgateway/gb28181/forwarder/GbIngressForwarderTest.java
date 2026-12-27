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

import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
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

    @Configuration
    @EnableAsync(proxyTargetClass = true)
    static class Proxies implements AsyncConfigurer {
        final BlockingQueue<String> calls = new LinkedBlockingQueue<>();

        @Bean
        public Legacy legacy() {
            return new Legacy(calls);
        }

        @Bean
        public ThreadPoolTaskExecutor legacyExecutor() {
            var pool = new ThreadPoolTaskExecutor();
            pool.setThreadNamePrefix("original-");
            return pool;
        }

        @Override
        public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
            return (failure, method, args) -> calls.add("caught:" + method.getName());
        }
    }

    static class Legacy implements BusinessNotifier, DeviceNotifyListener, DeviceLifecycleListener {
        private final BlockingQueue<String> calls;
        Legacy(BlockingQueue<String> calls) { this.calls = calls; }

        @Override
        @Async("legacyExecutor")
        public void notify(GatewayEvent event) {
            calls.add("business:" + Thread.currentThread().getName());
        }

        @Override
        @Async("legacyExecutor")
        public void onAlarmNotify(String sender, DeviceAlarmNotify event) {
            calls.add("alarm:" + Thread.currentThread().getName());
        }

        @Override
        @Async("legacyExecutor")
        public void onDeviceRegister(String sender, RegisterInfo info) {
            calls.add("register:" + Thread.currentThread().getName());
        }

        @Override
        @Async("legacyExecutor")
        public void onDeviceOffline(String sender, RegisterInfo info, SipTransaction transaction) {
            calls.add("offline:" + Thread.currentThread().getName());
            throw new IllegalStateException("old callback failure");
        }
    }

    @Test
    void legacyAsyncProxiesRetainExternalDispatchAndIsolateFailures() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(Proxies.class)) {
            var legacy = context.getBean(Legacy.class);
            assertThat(AopUtils.isCglibProxy(legacy)).isTrue();
            var calls = context.getBean(Proxies.class).calls;
            var adapter = adapter(legacy, legacy, legacy);
            adapter.on(new ServerNotifyEvent(this, "channel", alarm));
            adapter.on(new ServerNotifyEvent(this, "channel", alarm, receipt));
            adapter.on(ServerLifecycleEvent.register(this, "sender", info, session));
            adapter.on(ServerLifecycleEvent.offline(this, "sender", info, tx, session));
            context.getBean(ThreadPoolTaskExecutor.class).submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertThat(calls).containsExactly("alarm:original-1", "business:original-1",
                    "alarm:original-1", "business:original-1", "register:original-1", "business:original-1",
                    "offline:original-1", "caught:onDeviceOffline", "business:original-1");
        }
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
