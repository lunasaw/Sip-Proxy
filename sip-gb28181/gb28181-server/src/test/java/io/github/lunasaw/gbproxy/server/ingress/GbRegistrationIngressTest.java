package io.github.lunasaw.gbproxy.server.ingress;

import gov.nist.javax.sip.message.SIPRequest;
import gov.nist.javax.sip.parser.PipelinedMsgParser;
import gov.nist.javax.sip.stack.TCPMessageChannel;
import gov.nist.javax.sip.stack.UDPMessageChannel;
import io.github.lunasaw.gb28181.common.entity.notify.DeviceAlarmNotify;
import io.github.lunasaw.gbproxy.server.api.dto.LifecycleType;
import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import io.github.lunasaw.gbproxy.server.api.ingress.GbRegistrationSession;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerLifecycleEvent;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerNotifyEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.message.ServerMessageRequestProcessor;
import io.github.lunasaw.gbproxy.server.transmit.request.message.notify.AlarmNotifyMessageHandler;
import io.github.lunasaw.gbproxy.server.transmit.request.register.ServerRegisterRequestProcessor;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.CustomerSipListener;
import io.github.lunasaw.sip.common.transmit.DefaultSipListener;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessorAbstract;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import javax.sip.SipFactory;
import javax.sip.header.WWWAuthenticateHeader;
import javax.sip.message.Response;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.lunasaw.gbproxy.server.ingress.GbAlarmIngressTest.*;
import static io.github.lunasaw.sip.common.service.RegistrationDecision.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class GbRegistrationIngressTest {
    private static final Instant START = Instant.parse("2026-12-26T09:00:04.123456789Z");
    private static final String CHANNEL = "34020000001320000009";
    private final Clock clock = mock(Clock.class);
    private final GbIngressRegistry registry = new GbIngressRegistry(clock);
    private final List<Runnable> queue = new ArrayList<>();
    private final List<Response> replies = new ArrayList<>();
    private final List<ServerLifecycleEvent> lifecycle = new ArrayList<>();
    private final List<ServerNotifyEvent> alarms = new ArrayList<>();
    private final ServerRegisterRequestProcessor registrar = new ServerRegisterRequestProcessor();
    private final ServerMessageRequestProcessor messages = new ServerMessageRequestProcessor();
    private final ServerDeviceSupplier devices = mock(ServerDeviceSupplier.class);
    private final AlarmNotifyMessageHandler handler = new AlarmNotifyMessageHandler(e -> alarms.add((ServerNotifyEvent) e), devices);
    private final ServerTransaction tx = mock(ServerTransaction.class);
    private final TCPMessageChannel transport = connection();
    private DefaultSipListener listener;
    private Instant now = START;
    private int branch;

    @BeforeEach
    void setUp() throws Exception {
        when(clock.instant()).thenAnswer(i -> now);
        var executor = mock(ThreadPoolTaskExecutor.class);
        doAnswer(i -> queue.add(i.getArgument(0))).when(executor).execute(any(Runnable.class));
        listener = new DefaultSipListener(executor, null);
        doAnswer(i -> replies.add(i.getArgument(0))).when(tx).sendResponse(any());
        when(devices.checkDevice(any())).thenReturn(true);
        when(devices.getDevice(anyString())).thenReturn(new FromDevice());
        when(devices.getServerFromDevice()).thenReturn(new FromDevice());
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(VERIFIED);
        messages.setServerDeviceSupplier(devices);
        messages.setIngress(registry);
        registrar.setServerDeviceSupplier(devices);
        registrar.setPublisher(e -> lifecycle.add((ServerLifecycleEvent) e));
        registrar.setIngress(registry);
        listener.addRequestProcessor("REGISTER", registrar);
        listener.addRequestProcessor("MESSAGE", messages);
        handler.afterPropertiesSet();
    }

    @AfterEach
    void cleanUp() {
        listener.removeRequestProcessor("REGISTER", registrar);
        listener.removeRequestProcessor("MESSAGE", messages);
        SipRequestProcessorAbstract.MESSAGE_HANDLER_CMD_MAP.get("Notify").remove("MESSAGE_Alarm", handler);
        listener.destroy();
        registry.close();
    }

    @Test
    void oldQueuedMessageAndNewSameNumberAreDistinctEvenOnTheSameConnection() throws Exception {
        var old = register(transport);
        assertThat(old.senderId()).isEqualTo(OWNER);
        assertThat(old.receivedAt()).isEqualTo(START);
        assertThat(old.expiresAt()).isEqualTo(START.plusSeconds(3600));
        assertThat(old.isCurrent()).isTrue();
        var lookups = new AtomicInteger();
        Object parentAndChannelA = new Object();
        assertThat(old.bind(xml -> {
            lookups.incrementAndGet();
            return CHANNEL.equals(xml) ? parentAndChannelA : null;
        })).isTrue();
        assertThat(old.bind(id -> new Object())).isFalse();
        var paused = enqueue(message(transport, OWNER, "alarm.xml"));
        assertThat(lookups).hasValue(1);
        assertThat(alarms).isEmpty();
        now = START.plusSeconds(3);
        var fresh = register(transport);
        assertThat(fresh.generation()).isNotEqualTo(old.generation());
        assertThat(old.isCurrent()).isFalse();
        assertThat(old.bind(id -> new Object())).isFalse();
        Object parentAndChannelB = new Object();
        assertThat(fresh.bind(id -> parentAndChannelB)).isTrue();
        paused.run();
        assertThat(alarms).hasSize(1);
        var original = alarms.get(0).getReceipt();
        assertThat(original.session()).isSameAs(old);
        assertThat(original.binding()).isSameAs(parentAndChannelA);
        assertThat(original.receivedAt()).isEqualTo(START);
        var mutable = (DeviceAlarmNotify) alarms.get(0).getPayload();
        mutable.setSn("changed");
        mutable.getInfo().setAlarmType("changed");
        assertThat(original).isEqualTo(new GbAlarmReceipt(START, old, CHANNEL, "000074", "5", "2",
                "2026-12-26T17:00:01.123456789+08:00", "2", parentAndChannelA));
        var later = deliver(transport, OWNER, "alarm.xml");
        assertThat(later.receivedAt()).isEqualTo(now);
        assertThat(later.binding()).isSameAs(parentAndChannelB);
        assertThat(later.session()).isSameAs(fresh);
        assertThat(lookups).hasValue(1);
        assertThat(alarms).hasSize(2);
    }

    @Test
    void noLateBindingEvenIfThePlatformCommitsBeforeTheWorkerRuns() throws Exception {
        var current = register(transport);
        var paused = enqueue(message(transport, OWNER, "alarm.xml"));
        assertThat(current.bind(id -> "registered")).isTrue();
        paused.run();
        assertThat(alarms.get(0).getReceipt().binding()).isNull();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("registered");
        current.invalidate();
        assertThat(current.isCurrent()).isFalse();
        assertThat(current.bind(id -> "other")).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void tcpEndpointReuseAndWrongSenderGetNoBindingButStillOneLegacyCallback() throws Exception {
        var first = register(transport);
        assertThat(first.bind(id -> "first")).isTrue();
        var replacement = connection();
        assertThat(deliver(replacement, OWNER, "alarm.xml").session()).isNull();
        assertThat(deliver(transport, CHANNEL, "alarm.xml").session()).isNull();
        var second = register(replacement);
        assertThat(second.bind(id -> "second")).isTrue();
        assertThat(first.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(deliver(replacement, OWNER, "alarm.xml").binding()).isEqualTo("second");
        assertThat(alarms).hasSize(4);
        assertThat(replies).extracting(Response::getStatusCode).containsExactly(401, 200, 200, 200, 401, 200, 200, 200);
    }

    @Test
    void changedSocketOnTheSameJainChannelCannotInheritTheSession() throws Exception {
        var first = register(transport);
        assertThat(first.bind(id -> "original")).isTrue();
        ReflectionTestUtils.setField(transport, "mySock", socket());
        assertThat(first.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void missingOrChangedParserAndClosedConnectionsFailClosed() throws Exception {
        var first = register(transport);
        assertThat(first.bind(id -> "original")).isTrue();
        ReflectionTestUtils.setField(transport, "myParser", null);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        var replacement = connection();
        var session = register(replacement);
        assertThat(session.bind(id -> "replacement")).isTrue();
        var socket = (Socket) ReflectionTestUtils.getField(replacement, "mySock");
        when(socket.isClosed()).thenReturn(true);
        assertThat(session.isCurrent()).isFalse();
        assertThat(deliver(replacement, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void udpAndUntrustedTransportsPreserveLegacyResponsesOnly() throws Exception {
        for (Object channel : new Object[] {mock(UDPMessageChannel.class), null, new Object()}) {
            assertThat(register(channel)).isNull();
            var receipt = deliver(channel, OWNER, "alarm.xml");
            assertThat(receipt.session()).isNull();
            assertThat(receipt.binding()).isNull();
        }
        assertThat(alarms).hasSize(3);
        assertThat(replies).extracting(Response::getStatusCode).containsExactly(401, 200, 200, 401, 200, 200, 401, 200, 200);
    }

    @Test
    void legacyAuthenticateStillControlsTheResponseButCannotAssertProof() throws Exception {
        var supplier = mock(ServerDeviceSupplier.class, CALLS_REAL_METHODS);
        registrar.setServerDeviceSupplier(supplier);
        assertThat(register(transport)).isNull();
        verify(supplier, times(1)).authenticate(eq(OWNER), any());
        doReturn(false).when(supplier).authenticate(eq(OWNER), any());
        var attempt = authorized(transport, challenge(transport), OWNER, "a", 2, 3600);
        enqueue(attempt).run();
        assertThat(replies).extracting(Response::getStatusCode).containsExactly(401, 200, 401, 403);
        assertThat(lifecycle).extracting(ServerLifecycleEvent::getType)
                .containsExactly(LifecycleType.CHALLENGE, LifecycleType.REGISTER, LifecycleType.ONLINE, LifecycleType.CHALLENGE);
    }

    @Test
    void challengeCannotBeReusedOrMovedAcrossConnectionOwnerTransactionOrTimeout() throws Exception {
        String consumed = challenge(transport);
        assertThat(complete(authorized(transport, consumed, OWNER, "a", 2, 3600))).isNotNull();
        assertThat(complete(authorized(transport, consumed, OWNER, "a", 2, 3600))).isNull();
        assertThat(complete(authorized(connection(), challenge(transport), OWNER, "a", 2, 3600))).isNull();
        assertThat(complete(authorized(transport, challenge(transport), CHANNEL, "a", 2, 3600))).isNull();
        assertThat(complete(authorized(transport, challenge(transport), OWNER, "b", 2, 3600))).isNull();
        assertThat(complete(authorized(transport, challenge(transport), OWNER, "a", 1, 3600))).isNull();
        var expired = challenge(transport);
        now = START.plusSeconds(60);
        assertThat(complete(authorized(transport, expired, OWNER, "a", 2, 3600))).isNull();
    }

    @Test
    void outOfOrderSuccessfulRegistrationsCannotReinstateTheEarlierConnection() throws Exception {
        var delayed = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 3600));
        var replacement = connection();
        var fresh = register(replacement);
        assertThat(fresh.bind(id -> "current")).isTrue();
        delayed.run();
        assertThat(lastRegistration()).isNull();
        assertThat(fresh.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(deliver(replacement, OWNER, "alarm.xml").binding()).isEqualTo("current");
    }

    @Test
    void delayedProofFromAnEarlierChallengeCannotSupersedeNewRegistration() throws Exception {
        String delayed = challenge(transport);
        var replacement = connection();
        var session = register(replacement);
        assertThat(session.bind(id -> "current")).isTrue();
        assertThat(complete(authorized(transport, delayed, OWNER, "a", 2, 3600))).isNull();
        assertThat(session.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(deliver(replacement, OWNER, "alarm.xml").binding()).isEqualTo("current");
    }

    @Test
    void earlierChallengeCannotOvertakeANewerProofWaitingInTheQueue() throws Exception {
        String earlier = challenge(transport);
        var replacement = connection();
        var pending = enqueue(authorized(replacement, challenge(replacement), OWNER, "a", 2, 3600));
        assertThat(complete(authorized(transport, earlier, OWNER, "a", 2, 3600))).isNull();
        pending.run();
        var fresh = lastRegistration();
        assertThat(fresh).isNotNull();
        assertThat(fresh.bind(id -> "fresh")).isTrue();
        assertThat(deliver(replacement, OWNER, "alarm.xml").binding()).isEqualTo("fresh");
    }

    @Test
    void bindingPublishedAfterTheReceiveBoundaryCannotBeSelectedInTheSameClockTick() throws Exception {
        var current = register(transport);
        var first = new AtomicInteger();
        doAnswer(i -> {
            if (first.getAndIncrement() == 0) {
                assertThat(current.bind(id -> "late")).isTrue();
            }
            return now;
        }).when(clock).instant();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("late");
    }

    @Test
    void readingTheMessageBodyCannotDelayReceiptUntilAPendingBind() throws Exception {
        var current = register(transport);
        var event = message(transport, OWNER, "alarm.xml");
        var request = spy((SIPRequest) event.getRequest());
        var first = new AtomicInteger();
        doAnswer(i -> {
            if (first.getAndIncrement() == 0) {
                assertThat(current.bind(id -> "late")).isTrue();
                now = START.plusSeconds(1);
            }
            return i.callRealMethod();
        }).when(request).getRawContent();
        enqueue(new RequestEvent(this, tx, null, request)).run();
        assertThat(alarms.get(0).getReceipt().receivedAt()).isEqualTo(START);
        assertThat(alarms.get(0).getReceipt().binding()).isNull();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("late");
    }

    @Test
    void repeatedAlarmsAreDeliveredIndividuallyWithoutSdkDeduplication() throws Exception {
        var session = register(transport);
        assertThat(session.bind(id -> "original")).isTrue();
        var first = deliver(transport, OWNER, "alarm.xml");
        now = START.plusSeconds(2);
        var replay = deliver(transport, OWNER, "alarm.xml");
        assertThat(first.binding()).isEqualTo("original");
        assertThat(replay.binding()).isSameAs(first.binding());
        assertThat(replay.session()).isSameAs(first.session());
        assertThat(replay.receivedAt()).isEqualTo(now);
        assertThat(alarms).hasSize(2);
    }

    @Test
    void parserRejectsHistoricalDuplicateMalformedOrOversizedBodies() throws Exception {
        String original = Files.readString(FIXTURES.resolve("alarm.xml"));
        for (String bad : List.of(original.replace("Notify", "Response"),
                original.replace("</SN>", "</SN><SN>0075</SN>"),
                original.replace("</Info>", "</Info><Info/>"),
                original.replace("</AlarmType>", "</AlarmType><AlarmType>3</AlarmType>"),
                original.replace("<Notify>", "<!DOCTYPE Notify><Notify>"),
                original.replace("</Notify>", ""),
                original.replace("<SN>", "<SN><SN>1</SN>"),
                original.replace("<SN>", "<SN>" + "0".repeat(AlarmFacts.MAX_BODY_BYTES)))) {
            assertThat(AlarmFacts.read(bad.getBytes(UTF_8))).isNull();
        }
    }

    @Test
    void deniedReauthenticationReleasesThePendingFlagWithoutCreatingANewSession() throws Exception {
        var session = register(transport);
        session.bind(id -> "first");
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(DENIED);
        enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 3600)).run();
        assertThat(replies.get(replies.size() - 1).getStatusCode()).isEqualTo(403);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
    }

    @Test
    void pendingLogoutDoesNotLendItsOldBindingToANewerPacket() throws Exception {
        var session = register(transport);
        session.bind(id -> "old");
        var pendingLogout = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 0));
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        pendingLogout.run();
        assertThat(session.isCurrent()).isFalse();
    }

    @Test
    void multiplexedSendersOnOneSocketAreAmbiguousUntilReconnect() throws Exception {
        var original = register(transport);
        assertThat(original.bind(id -> "one")).isTrue();
        enqueue(authorized(transport, null, CHANNEL, "b", 1, 3600)).run();
        var nonce = ((WWWAuthenticateHeader) replies.get(replies.size() - 1).getHeader(WWWAuthenticateHeader.NAME)).getNonce();
        assertThat(complete(authorized(transport, nonce, CHANNEL, "b", 2, 3600))).isNull();
        assertThat(original.isCurrent()).isFalse();
        assertThat(register(transport)).isNull();
        assertThat(register(connection())).isNotNull();
    }

    @Test
    void logoutTimeoutAndStopRevokeWithoutReusingAnEarlierBinding() throws Exception {
        var first = register(transport);
        assertThat(first.bind(id -> "old")).isTrue();
        var logout = authorized(transport, challenge(transport), OWNER, "a", 2, 0);
        enqueue(logout).run();
        assertThat(lifecycle.get(lifecycle.size() - 1).getType()).isEqualTo(LifecycleType.OFFLINE);
        assertThat(lifecycle.get(lifecycle.size() - 1).getSession()).isSameAs(first);
        assertThat(first.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        var next = register(transport);
        now = next.expiresAt();
        assertThat(next.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        var last = register(transport);
        registry.close();
        assertThat(last.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void invalidAlarmFieldsAreNeverGuessedOrLastValueWins() throws Exception {
        var session = register(transport);
        assertThat(session.bind(id -> "known")).isTrue();
        assertThat(deliver(transport, OWNER, "alarm-ambiguous.xml")).isNull();
        var other = deliver(transport, OWNER, "alarm-other.xml");
        assertThat(other.alarmMethod()).isEqualTo("2");
        assertThat(other.alarmType()).isNull();
        assertThat(alarms).hasSize(2);
    }

    @Test
    void throwingOrMissingLookupDoesNotSkipOldDispatchOrRetryTheResolver() throws Exception {
        var calls = new AtomicInteger();
        var session = register(transport);
        assertThat(session.bind(id -> {
            calls.incrementAndGet();
            throw new IllegalStateException("sensitive details must stay out of logs");
        })).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(alarms).hasSize(1);
        assertThat(calls).hasValue(1);
        assertThat(replies).extracting(Response::getStatusCode).containsExactly(401, 200, 200);
    }

    @Test
    void synchronousListenerAlsoCapturesOnlyOnceAndKeepsTheOriginalInstant() throws Exception {
        var session = register(transport);
        var calls = new AtomicInteger();
        session.bind(id -> calls.incrementAndGet());
        var event = message(transport, OWNER, "alarm.xml");
        CustomerSipListener.getInstance().processRequest(event);
        assertThat(alarms).hasSize(1);
        assertThat(calls).hasValue(1);
        assertThat(alarms.get(0).getReceipt().receivedAt()).isEqualTo(START);
        assertThat(alarms.get(0).getReceipt().binding()).isEqualTo(1);
    }

    private static TCPMessageChannel connection() {
        var channel = mock(TCPMessageChannel.class);
        var parser = mock(PipelinedMsgParser.class);
        ReflectionTestUtils.setField(parser, "mythread", Thread.currentThread());
        ReflectionTestUtils.setField(channel, "myParser", parser);
        ReflectionTestUtils.setField(channel, "mySock", socket());
        return channel;
    }

    private static Socket socket() {
        var socket = mock(Socket.class);
        when(socket.isConnected()).thenReturn(true);
        return socket;
    }

    private GbAlarmReceipt deliver(Object channel, String sender, String fixture) throws Exception {
        int count = alarms.size();
        enqueue(message(channel, sender, fixture)).run();
        assertThat(alarms).hasSize(count + 1);
        return alarms.get(count).getReceipt();
    }

    private RequestEvent message(Object channel, String sender, String fixture) throws Exception {
        return request(channel, sender, "alarm", 1, "MESSAGE", "Content-Type: Application/MANSCDP+xml\r\n",
                Files.readString(FIXTURES.resolve(fixture)));
    }

    private GbRegistrationSession register(Object channel) throws Exception {
        return complete(authorized(channel, challenge(channel), OWNER, "a", 2, 3600));
    }

    private GbRegistrationSession complete(RequestEvent event) {
        enqueue(event).run();
        return lastRegistration();
    }

    private GbRegistrationSession lastRegistration() {
        assertThat(lifecycle.get(lifecycle.size() - 1).getType()).isEqualTo(LifecycleType.ONLINE);
        var registration = lifecycle.get(lifecycle.size() - 2);
        assertThat(registration.getType()).isEqualTo(LifecycleType.REGISTER);
        return registration.getSession();
    }

    private String challenge(Object channel) throws Exception {
        enqueue(authorized(channel, null, OWNER, "a", 1, 3600)).run();
        var reply = replies.get(replies.size() - 1);
        assertThat(reply.getStatusCode()).isEqualTo(401);
        return ((WWWAuthenticateHeader) reply.getHeader(WWWAuthenticateHeader.NAME)).getNonce();
    }

    private RequestEvent authorized(Object channel, String nonce, String sender, String call, int seq, int expires) throws Exception {
        String auth = nonce == null ? "" : "Authorization: Digest username=\"" + sender
                + "\",realm=\"3402000000\",nonce=\"" + nonce + "\",uri=\"sip:" + SERVER + "@192.0.2.1:5060\"\r\n";
        return request(channel, sender, call, seq, "REGISTER", "Contact: <sip:" + sender
                + "@192.0.2.2:5060>\r\nExpires: " + expires + "\r\n" + auth, "");
    }

    private RequestEvent request(Object transport, String sender, String call, int seq,
                                 String method, String headers, String body) throws Exception {
        String via = transport instanceof UDPMessageChannel ? "UDP" : "TCP";
        String to = "REGISTER".equals(method) ? sender : SERVER;
        var request = (SIPRequest) SipFactory.getInstance().createMessageFactory().createRequest(
                method + " sip:" + SERVER + "@192.0.2.1:5060 SIP/2.0\r\n"
                + "Via: SIP/2.0/" + via + " 192.0.2.2:5060;branch=z9hG4bK-event-" + ++branch + "\r\n"
                + "From: <sip:" + sender + "@192.0.2.2>;tag=a\r\nTo: <sip:" + to + "@192.0.2.1>\r\n"
                + "Call-ID: " + call + "@192.0.2.2\r\nCSeq: " + seq + " " + method + "\r\n"
                + "Max-Forwards: 70\r\n" + headers + "Content-Length: " + body.getBytes(UTF_8).length + "\r\n\r\n" + body);
        request.setLocalAddress(InetAddress.getByName("192.0.2.1"));
        request.setPeerPacketSourceAddress(InetAddress.getByName("192.0.2.2"));
        request.setPeerPacketSourcePort(5060);
        request.setMessageChannel(transport);
        return new RequestEvent(this, tx, null, request);
    }

    private Runnable enqueue(RequestEvent event) {
        listener.processRequest(event);
        assertThat(queue).hasSize(1);
        return queue.remove(0);
    }
}
