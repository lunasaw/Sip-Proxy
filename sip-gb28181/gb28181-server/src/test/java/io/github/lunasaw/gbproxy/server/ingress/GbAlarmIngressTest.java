package io.github.lunasaw.gbproxy.server.ingress;

import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gb28181.common.entity.notify.DeviceAlarmNotify;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerNotifyEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.message.ServerMessageRequestProcessor;
import io.github.lunasaw.gbproxy.server.transmit.request.message.notify.AlarmNotifyMessageHandler;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.DefaultSipListener;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessorAbstract;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import javax.sip.SipFactory;
import javax.sip.message.Response;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class GbAlarmIngressTest {
    static final String OWNER = "34020000001110000001";
    static final String SERVER = "34020000002000000001";
    static final Path FIXTURES = Path.of("../../doc/plans/1.8.13/device-event-v1");

    @Test
    void queuedMessageCannotAcquireAnotherAlarmsBody() throws Exception {
        List<Runnable> queue = new ArrayList<>();
        var executor = mock(ThreadPoolTaskExecutor.class);
        doAnswer(i -> queue.add(i.getArgument(0))).when(executor).execute(any(Runnable.class));
        var listener = new DefaultSipListener(executor, null);
        var devices = mock(ServerDeviceSupplier.class);
        when(devices.checkDevice(any())).thenReturn(true);
        when(devices.getServerFromDevice()).thenReturn(new FromDevice());
        when(devices.getDevice(OWNER)).thenReturn(new FromDevice());
        var processor = new ServerMessageRequestProcessor();
        processor.setServerDeviceSupplier(devices);
        var tx = mock(ServerTransaction.class);
        List<Object> deliveries = new ArrayList<>();
        doAnswer(i -> deliveries.add(((Response) i.getArgument(0)).getStatusCode())).when(tx).sendResponse(any());
        var handler = new AlarmNotifyMessageHandler(deliveries::add, devices);
        handler.afterPropertiesSet();
        listener.addRequestProcessor("MESSAGE", processor);
        try {
            var body = Files.readString(FIXTURES.resolve("alarm.xml"));
            var request = (SIPRequest) SipFactory.getInstance().createMessageFactory().createRequest(
                    "MESSAGE sip:" + SERVER + "@192.0.2.1:5060 SIP/2.0\r\n"
                    + "Via: SIP/2.0/TCP 192.0.2.2:5060;branch=z9hG4bK-event\r\n"
                    + "From: <sip:" + OWNER + "@192.0.2.2>;tag=a\r\n"
                    + "To: <sip:" + SERVER + "@192.0.2.1>\r\n"
                    + "Call-ID: alarm@192.0.2.2\r\nCSeq: 1 MESSAGE\r\nMax-Forwards: 70\r\n"
                    + "Content-Type: Application/MANSCDP+xml\r\nContent-Length: " + body.getBytes(UTF_8).length
                    + "\r\n\r\n" + body);
            listener.processRequest(new RequestEvent(this, tx, null, request));
            assertThat(deliveries).isEmpty();
            assertThat(queue).hasSize(1);
            request.setMessageContent(body.replace("000074", "000075").getBytes(UTF_8));
            queue.get(0).run();
            assertThat(deliveries).hasSize(2);
            assertThat(deliveries.get(0)).isEqualTo(200);
            var notification = (ServerNotifyEvent) deliveries.get(1);
            var alarm = (DeviceAlarmNotify) notification.getPayload();
            assertThat(alarm.getSn()).as("must preserve the original alarm before the executor queue").isEqualTo("000074");
        } finally {
            listener.removeRequestProcessor("MESSAGE", processor);
            SipRequestProcessorAbstract.MESSAGE_HANDLER_CMD_MAP.get("Notify").remove("MESSAGE_Alarm", handler);
            listener.destroy();
        }
    }
}
