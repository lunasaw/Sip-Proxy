package io.github.lunasaw.gbproxy.client.transmit.request.subscribe;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import gov.nist.javax.sip.message.MessageFactoryImpl;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gbproxy.client.transmit.cmd.ClientCommandSender;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.transmit.SipMessageTransmitter;
import java.util.ArrayList;
import java.util.List;
import javax.sip.RequestEvent;
import io.github.lunasaw.gb28181.common.entity.query.DeviceMobileQuery;
import io.github.lunasaw.gb28181.common.entity.xml.XmlBean;
import javax.sip.ServerTransaction;
import javax.sip.header.*;
import javax.sip.message.Request;
import javax.sip.message.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SubscriptionDialogsTest {
    private final FromDevice local = FromDevice.getInstance("local", "192.0.2.2", 19061);
    private final ToDevice peer = ToDevice.getInstance("upper", "192.0.2.1", 5060);
    private final DeviceSession session = new DeviceSession("local", "upper");
    private final List<Request> sent = new ArrayList<>();
    private SubscriptionDialogs.Storage storage;
    private long cseq = 11;
    private String incomingTransport = "UDP";
    private String sourceIp = "192.0.2.1";

    SubscriptionDialogsTest() {
        peer.setTransport("UDP");
        session.setFromDevice(local);
        session.setToDevice(peer);
    }

    @AfterEach void cleanup() { SubscriptionDialogs.clear(); }

    private Response accept(String call, String event, String command, int expires, String tag, boolean expected)
        throws Exception {
        var wire = "SUBSCRIBE sip:local@192.0.2.2 SIP/2.0\r\n"
            + "Via: SIP/2.0/" + incomingTransport + " 192.0.2.1:5060;branch=z9hG4bK-test\r\n"
            + "From: <sip:upper@192.0.2.1>;tag=up\r\nTo: <sip:local@192.0.2.2>" + (tag == null ? "" : ";tag=" + tag)
            + "\r\nCall-ID: " + call + "\r\nCSeq: " + (++cseq) + " SUBSCRIBE\r\nMax-Forwards: 70\r\n"
            + "Event: " + event + "\r\nExpires: " + expires + "\r\nContent-Length: 0\r\n\r\n";
        var request = spy((SIPRequest) new MessageFactoryImpl().createRequest(wire));
        var channel = mock(gov.nist.javax.sip.stack.MessageChannel.class);
        when(channel.getTransport()).thenReturn(incomingTransport);
        doReturn(channel).when(request).getMessageChannel();
        doReturn(java.net.InetAddress.getByName(sourceIp)).when(request).getRemoteAddress();
        doReturn(java.net.InetAddress.getByName(sourceIp)).when(request).getPeerPacketSourceAddress();
        doReturn(5060).when(request).getPeerPacketSourcePort();
        var tx = mock(ServerTransaction.class);
        assertEquals(expected, SubscriptionDialogs.accept(new RequestEvent(this, tx, null, request), session, command, "7", storage));
        var response = ArgumentCaptor.forClass(Response.class);
        verify(tx).sendResponse(response.capture());
        return response.getValue();
    }

    @Test void verifiedTransportSwitchPreservesDialogAndMonotonicSequence() throws Exception {
        var saved = new java.util.concurrent.atomic.AtomicReference<SubscriptionDialogs.Checkpoint>();
        storage = new SubscriptionDialogs.Storage() {
            public SubscriptionDialogs.Checkpoint active(String peer, String command) { return saved.get(); }
            public void save(SubscriptionDialogs.Checkpoint checkpoint) { saved.set(checkpoint); }
        };
        try (var sender = mockStatic(SipMessageTransmitter.class)) {
            var first = accept("cat", "Catalog;id=23", "Catalog", 60, null, true);
            String tag = ((ToHeader) first.getHeader("To")).getTag();
            assertEquals("cat", ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            peer.setTransport("TCP");
            assertNull(ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
            incomingTransport = "TCP";
            sourceIp = "192.0.2.3";
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
            sourceIp = "192.0.2.1";
            cseq = saved.get().peerSequence() - 1;
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
            assertEquals(200, accept("cat", "Catalog;id=23", "Catalog", 60, tag, true).getStatusCode());
            assertEquals("cat", ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals("TCP", saved.get().transport());
            assertEquals(2, saved.get().localSequence());
            SubscriptionDialogs.clear();
            incomingTransport = "UDP";
            peer.setTransport("UDP");
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, "stale", false).getStatusCode());
            assertEquals(200, accept("cat", "Catalog;id=23", "Catalog", 60, tag, true).getStatusCode());
            assertEquals("cat", ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals("UDP", saved.get().transport());
            assertEquals(3, saved.get().localSequence());
        }
    }

    @Test void restartCanRecoverAcceptedSubscriptionAfterFirstNotifyFailed() throws Exception {
        var saved = new java.util.concurrent.atomic.AtomicReference<SubscriptionDialogs.Checkpoint>();
        storage = new SubscriptionDialogs.Storage() {
            public SubscriptionDialogs.Checkpoint active(String peer, String command) { return saved.get(); }
            public void save(SubscriptionDialogs.Checkpoint checkpoint) { saved.set(checkpoint); }
        };
        try (var sender = mockStatic(SipMessageTransmitter.class)) {
            sender.when(() -> SipMessageTransmitter.transmitStateful(anyString(), any(), any()))
                .thenThrow(new IllegalStateException("transport unavailable")).thenReturn(null);
            var first = accept("cat", "Catalog", "Catalog", 60, null, true);
            String tag = ((ToHeader) first.getHeader("To")).getTag();
            assertNull(ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals(1, saved.get().localSequence());
            SubscriptionDialogs.clear();
            assertEquals(200, accept("cat", "Catalog", "Catalog", 60, tag, true).getStatusCode());
            assertEquals("cat", ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals(2, saved.get().localSequence());
        }
    }

    @Test void mobileIntervalUsesStandardCaseAndReadsLegacy() {
        for (var key : List.of("Interval", "interval")) {
            var query = (DeviceMobileQuery) XmlBean.parseObj(
                "<Query><CmdType>MobilePosition</CmdType><" + key + ">30</" + key + "></Query>", DeviceMobileQuery.class);
            assertEquals("30", query.getInterval());
            assertTrue(query.toString().contains("<Interval>30</Interval>"));
        }
    }

    @Test void restartRequiresTheSameActivePeerDialogAndContinuesLocalSequence() throws Exception {
        var saved = new java.util.concurrent.atomic.AtomicReference<SubscriptionDialogs.Checkpoint>();
        storage = new SubscriptionDialogs.Storage() {
            public SubscriptionDialogs.Checkpoint active(String peer, String command) { return saved.get(); }
            public void save(SubscriptionDialogs.Checkpoint checkpoint) { saved.set(checkpoint); }
        };
        try (var sender = mockStatic(SipMessageTransmitter.class)) {
            sender.when(() -> SipMessageTransmitter.transmitStateful(anyString(), any(), any())).thenAnswer(inv -> {
                sent.add(inv.getArgument(1));
                return null;
            });
            var first = accept("cat", "Catalog;id=23", "Catalog", 60, null, true);
            var tag = ((ToHeader) first.getHeader("To")).getTag();
            ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of());
            assertEquals(1, saved.get().localSequence());
            SubscriptionDialogs.clear();
            assertNull(ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, "wrong", false).getStatusCode());
            assertEquals(481, accept("cat", "Catalog;id=24", "Catalog", 60, tag, false).getStatusCode());
            assertEquals(481, accept("other", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
            peer.setTransport("TCP");
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
            peer.setTransport("UDP");
            cseq = 10;
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
            cseq = 20;
            assertEquals(200, accept("cat", "Catalog;id=23", "Catalog", 60, tag, true).getStatusCode());
            ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of());
            assertEquals(2, ((CSeqHeader) sent.get(1).getHeader("CSeq")).getSeqNumber());
            SubscriptionDialogs.clear();
            saved.set(null);
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 60, tag, false).getStatusCode());
        }
    }

    @Test void notifyUsesOwnDialogAndStopsOnCancel() throws Exception {
        try (var sender = mockStatic(SipMessageTransmitter.class)) {
            sender.when(() -> SipMessageTransmitter.transmitStateful(anyString(), any(), any())).thenAnswer(inv -> {
                sent.add(inv.getArgument(1));
                return null;
            });
            var catalog = accept("cat", "Catalog;id=23", "Catalog", 3600, null, true);
            var tag = ((ToHeader) catalog.getHeader("To")).getTag();
            assertNotNull(tag);
            assertNotNull(catalog.getHeader("Contact"));
            assertNull(catalog.getRawContent());
            assertEquals(200, catalog.getStatusCode());
            accept("alarm", "presence", "Alarm", 3600, null, true);
            assertEquals("cat", ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals("alarm", SubscriptionDialogs.notify(local, peer, "Alarm", "7", null));
            assertNull(SubscriptionDialogs.notify(local, peer, "Alarm", "8", null));
            assertEquals(Request.NOTIFY, sent.get(0).getMethod());
            assertEquals(tag, ((FromHeader) sent.get(0).getHeader("From")).getTag());
            assertEquals("up", ((ToHeader) sent.get(0).getHeader("To")).getTag());
            assertEquals("23", ((EventHeader) sent.get(0).getHeader("Event")).getEventId());
            assertEquals("cat", ((CallIdHeader) sent.get(0).getHeader("Call-ID")).getCallId());
            assertTrue(sent.get(0).toString().contains("DeviceList Num=\"0\""));
            assertTrue(sent.get(0).toString().contains(";rport"));
            assertNull(((EventHeader) sent.get(1).getHeader("Event")).getEventId());
            assertEquals("presence", ((EventHeader) sent.get(1).getHeader("Event")).getEventType());
            assertNull(sent.get(1).getRawContent());
            assertEquals(481, accept("cat", "Catalog;id=23", "Catalog", 0, "wrong", false).getStatusCode());
            assertEquals(200, accept("cat", "Catalog;id=23", "Catalog", 750, tag, true).getStatusCode());
            assertEquals("cat", ClientCommandSender.sendSubscribedCatalog(local, peer, "7", List.of()));
            assertEquals(2L, ((CSeqHeader) sent.get(2).getHeader("CSeq")).getSeqNumber());
            accept("cat", "Catalog;id=23", "Catalog", 0, tag, true);
            assertEquals("terminated", ((SubscriptionStateHeader) sent.get(3).getHeader("Subscription-State")).getState());
            assertNull(SubscriptionDialogs.notify(local, peer, "Catalog", "7", null));
            assertEquals("alarm", SubscriptionDialogs.notify(local, peer, "Alarm", "7", null));
        }
    }
}
