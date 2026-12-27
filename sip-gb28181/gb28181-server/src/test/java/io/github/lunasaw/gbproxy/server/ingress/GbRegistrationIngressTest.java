package io.github.lunasaw.gbproxy.server.ingress;

import gov.nist.javax.sip.message.SIPRequest;
import gov.nist.javax.sip.parser.Pipeline;
import gov.nist.javax.sip.parser.PipelinedMsgParser;
import gov.nist.javax.sip.stack.SIPTransactionStack;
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
import io.github.lunasaw.sip.common.conf.msg.SipTcpNetworkLayer;
import io.github.lunasaw.sip.common.conf.msg.StringMsgParserFactory;
import io.github.lunasaw.sip.common.layer.SipLayer;
import io.github.lunasaw.sip.common.conf.msg.TcpInboundStream;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.service.RegistrationDecision;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.CustomerSipListener;
import io.github.lunasaw.sip.common.transmit.DefaultSipListener;
import io.github.lunasaw.sip.common.transmit.SipSender;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessor;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessorAbstract;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import javax.sip.SipException;
import javax.sip.SipFactory;
import javax.sip.SipProvider;
import javax.sip.header.WWWAuthenticateHeader;
import javax.sip.message.Response;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
        assertThat(deliver(transport, OWNER, "alarm.xml")).isNull();
        var replacement = connection();
        var session = register(replacement);
        assertThat(session.bind(id -> "replacement")).isTrue();
        var socket = (Socket) ReflectionTestUtils.getField(replacement, "mySock");
        when(socket.isClosed()).thenReturn(true);
        assertThat(session.isCurrent()).isFalse();
        assertThat(deliver(replacement, OWNER, "alarm.xml")).isNull();
    }

    @Test
    void udpAndUntrustedTransportsPreserveLegacyResponsesOnly() throws Exception {
        for (Object channel : new Object[] {mock(UDPMessageChannel.class), null, new Object()}) {
            assertThat(register(channel)).isNull();
            var receipt = deliver(channel, OWNER, "alarm.xml");
            assertThat(receipt).isNull();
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
        assertThat(current.bind(id -> "late")).isTrue();
        now = START.plusSeconds(1);
        enqueue(event).run();
        assertThat(alarms.get(0).getReceipt().receivedAt()).isEqualTo(START);
        assertThat(alarms.get(0).getReceipt().binding()).isNull();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("late");
    }

    @Test
    void unobservedOrClonedMessageHasNoStreamEvidenceEvenOnTheRightConnection() throws Exception {
        var current = register(transport);
        assertThat(current.bind(id -> "old")).isTrue();
        var event = message(transport, OWNER, "alarm.xml");
        var replay = (SIPRequest) event.getRequest().clone();
        replay.setMessageChannel(transport);
        enqueue(new RequestEvent(this, tx, null, replay)).run();
        assertThat(alarms).hasSize(1);
        assertThat(alarms.get(0).getReceipt()).isNull();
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
    void pendingForeignCredentialsProtectNewFramesAndDoNotRetagThemAfterDenial() throws Exception {
        var original = register(transport);
        assertThat(original.bind(id -> "first")).isTrue();
        var nonce = issue(transport, CHANNEL, "other", 1, 3600);
        var pending = enqueue(authorized(transport, nonce, CHANNEL, "other", 2, 3600));
        var queued = enqueue(message(transport, OWNER, "alarm.xml"));
        var captured = message(transport, OWNER, "alarm.xml");
        decide(pending, DENIED);
        queued.run();
        enqueue(captured).run();
        assertThat(alarms).hasSize(2).allSatisfy(alarm -> {
            assertThat(alarm.getReceipt().binding()).isNull();
            assertThat(alarm.getReceipt().session()).isNull();
        });
        assertThat(original.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
    }

    @Test
    void denialOfOneForeignProofCannotUnblockAnotherProofOfTheSameIdentity() throws Exception {
        var original = register(transport);
        assertThat(original.bind(id -> "first")).isTrue();
        var first = issue(transport, CHANNEL, "one", 1, 3600);
        var second = issue(transport, CHANNEL, "two", 1, 0);
        var pending = enqueue(authorized(transport, first, CHANNEL, "one", 2, 3600));
        var logout = enqueue(authorized(transport, second, CHANNEL, "two", 2, 0));
        decide(logout, DENIED);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        decide(pending, DENIED);
        assertThat(original.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
    }

    @Test
    void pendingForeignIdentityIsIsolatedToItsOwnPhysicalSocket() throws Exception {
        var original = register(transport);
        assertThat(original.bind(id -> "first")).isTrue();
        var other = connection();
        var nonce = issue(other, CHANNEL, "other", 1, 3600);
        var pending = enqueue(authorized(other, nonce, CHANNEL, "other", 2, 3600));
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
        decide(pending, VERIFIED);
        assertThat(lastRegistration().isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
    }

    @Test
    void authenticationFailureBeforeApprovalReleasesOnlyItsReservation() throws Exception {
        var original = register(transport);
        assertThat(original.bind(id -> "first")).isTrue();
        var nonce = issue(transport, CHANNEL, "other", 1, 0);
        var pending = enqueue(authorized(transport, nonce, CHANNEL, "other", 2, 0));
        when(devices.authenticateRegistration(eq(CHANNEL), any())).thenThrow(new IllegalStateException());
        int count = replies.size();
        pending.run();
        assertThat(replies).hasSize(count);
        assertThat(original.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
    }

    @Test
    void rejectedRenewalSubmissionDoesNotLeaveTheActiveSenderPermanentlyBlocked() throws Exception {
        var original = register(transport);
        assertThat(original.bind(id -> "first")).isTrue();
        var rejected = authorized(transport, challenge(transport), OWNER, "a", 2, 0);
        var stopped = mock(ThreadPoolTaskExecutor.class);
        doThrow(new RejectedExecutionException()).when(stopped).execute(any(Runnable.class));
        var other = new DefaultSipListener(stopped, null);
        try {
            other.processRequest(rejected);
        } finally {
            other.destroy();
        }
        assertThat(original.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("first");
    }

    @Test
    void earlierProcessorFailureReleasesTheUncalledRegistrationAction() throws Exception {
        var active = register(transport);
        assertThat(active.bind(id -> "old")).isTrue();
        var pending = authorized(transport, challenge(transport), OWNER, "a", 2, 0);
        int count = replies.size();
        SipRequestProcessor abort = event -> {
            throw new IllegalStateException("dispatch aborted");
        };
        listener.removeRequestProcessor("REGISTER", registrar);
        listener.addRequestProcessor("REGISTER", abort);
        listener.addRequestProcessor("REGISTER", registrar);
        try {
            var task = enqueue(pending);
            assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
            task.run();
        } finally {
            listener.removeRequestProcessor("REGISTER", abort);
        }
        assertThat(replies.subList(count, replies.size())).extracting(Response::getStatusCode).containsExactly(200);
        assertThat(active.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("old");
    }

    @Test
    void listenerCreatedTransactionConfirmsChallengeAndRegistrationWithoutFallback() throws Exception {
        var provider = mock(SipProvider.class);
        when(provider.getNewServerTransaction(any())).thenReturn(tx);
        var first = authorized(transport, null, OWNER, "a", 1, 3600);
        try (var fallback = mockStatic(SipSender.class)) {
            enqueue(new RequestEvent(provider, null, null, first.getRequest())).run();
            assertThat(replies).extracting(Response::getStatusCode).containsExactly(401);
            var challenge = (WWWAuthenticateHeader) replies.get(0).getHeader(WWWAuthenticateHeader.NAME);
            var proof = authorized(transport, challenge.getNonce(), OWNER, "a", 2, 3600);
            enqueue(new RequestEvent(provider, null, null, proof.getRequest())).run();
            assertThat(replies).extracting(Response::getStatusCode).containsExactly(401, 200);
            fallback.verifyNoInteractions();
        }
        verify(provider, times(2)).getNewServerTransaction(any());
        assertThat(lastRegistration().bind(id -> "new")).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("new");
    }

    @Test
    void unconfirmedChallengeKeepsLegacyLifecycleWithoutGrantingANewSession() throws Exception {
        var request = authorized(transport, null, OWNER, "a", 1, 3600);
        var failed = mock(ServerTransaction.class);
        doThrow(new SipException("simulated failure")).when(failed).sendResponse(any());
        try (var fallback = mockStatic(SipSender.class)) {
            fallback.when(() -> SipSender.transmitRequest(anyString(), any(Response.class)))
                    .thenAnswer(i -> {
                        replies.add(i.getArgument(1));
                        return null;
                    });
            enqueue(new RequestEvent(this, failed, null, request.getRequest())).run();
            fallback.verify(() -> SipSender.transmitRequest(anyString(), any(Response.class)));
        }
        assertThat(replies).extracting(Response::getStatusCode).containsExactly(401);
        var challenge = (WWWAuthenticateHeader) replies.get(0).getHeader(WWWAuthenticateHeader.NAME);
        assertThat(complete(authorized(transport, challenge.getNonce(), OWNER, "a", 2, 3600))).isNull();
        assertThat(replies).extracting(Response::getStatusCode).containsExactly(401, 200);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(register(transport).isCurrent()).isTrue();
    }

    @Test
    void approvedForeignIdentityRevokesBeforeTheReplyIsHandedOff() throws Exception {
        duringHandoff(transport, CHANNEL, 3600, UNVERIFIED);
    }

    @Test
    void approvedForeignLogoutRevokesBeforeTheReplyIsHandedOff() throws Exception {
        duringHandoff(transport, CHANNEL, 0, VERIFIED);
    }

    @Test
    void approvedSameSenderLogoutImmediatelyRevokesAnAlreadyCapturedAlarm() throws Exception {
        duringHandoff(transport, OWNER, 0, VERIFIED);
    }

    @Test
    void approvedReplacementRevokesItsPredecessorOnAnotherSocketBeforeReturning() throws Exception {
        duringHandoff(connection(), OWNER, 3600, VERIFIED);
    }

    private void duringHandoff(TCPMessageChannel source, String sender, int expires, RegistrationDecision decision)
            throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        var paused = enqueue(message(transport, OWNER, "alarm.xml"));
        String nonce = issue(source, sender, "other", 3, expires);
        var proof = authorized(source, nonce, sender, "other", 4, expires);
        when(devices.authenticateRegistration(eq(sender), any())).thenReturn(decision);
        var wire = mock(ServerTransaction.class);
        var sent = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(i -> {
            Response response = i.getArgument(0);
            assertThat(response.getStatusCode()).isEqualTo(200);
            sent.countDown();
            assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(wire).sendResponse(any());
        Runnable worker = enqueue(new RequestEvent(this, wire, null, proof.getRequest()));
        var task = new FutureTask<>(worker, null);
        new Thread(task, "test-register-handoff").start();
        try {
            assertThat(sent.await(6, TimeUnit.SECONDS)).isTrue();
            paused.run();
            assertThat(alarms).hasSize(1);
            var before = alarms.get(0).getReceipt();
            assertThat(before.binding()).isEqualTo("old");
            assertThat(before.session()).isSameAs(old);
            assertThat(before.session().isCurrent()).isFalse();
            assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        } finally {
            release.countDown();
            task.get(8, TimeUnit.SECONDS);
        }
        verify(wire).sendResponse(any());
        assertThat(old.isCurrent()).isFalse();
        if (expires == 0) {
            var offline = lifecycle.get(lifecycle.size() - 1);
            assertThat(offline.getType()).isEqualTo(LifecycleType.OFFLINE);
            assertThat(offline.getSession()).isSameAs(sender.equals(OWNER) ? old : null);
        } else if (sender.equals(OWNER)) {
            var fresh = lastRegistration();
            assertThat(fresh.bind(id -> "fresh")).isTrue();
            assertThat(deliver(source, OWNER, "alarm.xml").binding()).isEqualTo("fresh");
        } else {
            assertThat(lastRegistration()).isNull();
        }
    }

    @Test
    void failedTransactionalReplyCannotGrantTrustThroughTheLegacyFallback() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        var proof = authorized(transport, challenge(transport), OWNER, "a", 2, 3600);
        var failed = mock(ServerTransaction.class);
        doThrow(new SipException("simulated failure")).when(failed).sendResponse(any());
        try (var fallback = mockStatic(SipSender.class)) {
            enqueue(new RequestEvent(this, failed, null, proof.getRequest())).run();
            fallback.verify(() -> SipSender.transmitRequest(anyString(), any(Response.class)));
        }
        assertThat(lastRegistration()).isNull();
        assertThat(old.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertThat(register(transport).isCurrent()).isTrue();
    }

    @Test
    void failedLogoutResponseNeverRestoresPredecessorEvenIfBothSendsThrow() throws Exception {
        failedReply(OWNER, 0);
        assertThat(register(transport).isCurrent()).isTrue();
    }

    @Test
    void uncertainForeignResponseCannotRestoreSharedSocketTrust() throws Exception {
        failedReply(CHANNEL, 3600);
        assertNoTrustUntilReconnect();
    }

    private void failedReply(String sender, int expires) throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String nonce = issue(transport, sender, "other", 3, expires);
        var request = authorized(transport, nonce, sender, "other", 4, expires);
        int count = lifecycle.size();
        var failed = mock(ServerTransaction.class);
        doThrow(new SipException("simulated failure after write")).when(failed).sendResponse(any());
        try (var fallback = mockStatic(SipSender.class)) {
            fallback.when(() -> SipSender.transmitRequest(anyString(), any(Response.class)))
                    .thenThrow(new IllegalStateException("fallback unavailable"));
            enqueue(new RequestEvent(this, failed, null, request.getRequest())).run();
            fallback.verify(() -> SipSender.transmitRequest(anyString(), any(Response.class)));
        }
        assertThat(lifecycle).hasSize(count);
        assertThat(old.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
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
    void rejectedLaterProofCannotClearAnEarlierPendingLogout() throws Exception {
        var registered = register(transport);
        assertThat(registered.bind(id -> "old")).isTrue();
        var logout = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 0));
        var next = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 3600));
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(DENIED);
        next.run();
        assertThat(replies.get(replies.size() - 1).getStatusCode()).isEqualTo(403);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(VERIFIED);
        logout.run();
        assertThat(replies.get(replies.size() - 1).getStatusCode()).isEqualTo(200);
        assertThat(registered.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void acceptedLogoutIsPermanentEvenWhenALaterPendingProofIsDenied() throws Exception {
        var registered = register(transport);
        assertThat(registered.bind(id -> "old")).isTrue();
        var logout = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 0));
        var next = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 3600));
        logout.run();
        assertThat(replies.get(replies.size() - 1).getStatusCode()).isEqualTo(200);
        assertThat(registered.isCurrent()).isFalse();
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(DENIED);
        next.run();
        assertThat(replies.get(replies.size() - 1).getStatusCode()).isEqualTo(403);
        assertThat(registered.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void lateEarlierLogoutCannotInvalidateAnAlreadyAppliedReRegistration() throws Exception {
        var registered = register(transport);
        assertThat(registered.bind(id -> "old")).isTrue();
        var logout = enqueue(authorized(transport, challenge(transport), OWNER, "a", 2, 0));
        var fresh = register(transport);
        assertThat(fresh.bind(id -> "new")).isTrue();
        assertThat(registered.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("new");
        logout.run();
        assertThat(replies.get(replies.size() - 1).getStatusCode()).isEqualTo(200);
        assertThat(fresh.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("new");
    }

    @Test
    void deniedRenewalDoesNotSuppressEarlierLogoutOnSameCall() throws Exception {
        crossedLogoutAndRenewal("a", false, false);
    }

    @Test
    void deniedRenewalDoesNotSuppressEarlierLogoutOnAnotherCall() throws Exception {
        crossedLogoutAndRenewal("independent", false, false);
    }

    @Test
    void pendingRenewalCannotHideEarlierLogoutOnSameCall() throws Exception {
        crossedLogoutAndRenewal("a", true, false);
    }

    @Test
    void pendingRenewalCannotHideEarlierLogoutOnAnotherCall() throws Exception {
        crossedLogoutAndRenewal("independent", true, false);
    }

    @Test
    void successOfNewerChallengeSupersedesOldLogoutEvenWhenProofWasReceivedFirst() throws Exception {
        crossedLogoutAndRenewal("independent", false, true);
    }

    @Test
    void newerRenewalCanCompleteAfterACrossedEarlierLogout() throws Exception {
        crossedLogoutAndRenewal("a", true, true);
    }

    /** The initiation order is logout, renewal. The proof order is renewal, logout. */
    private void crossedLogoutAndRenewal(String renewalCall, boolean logoutFirst, boolean renew) throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String logout = issue(transport, OWNER, "a", 3, 0);
        String renewal = issue(transport, OWNER, renewalCall, 4, 3600);
        var retry = enqueue(authorized(transport, renewal, OWNER, renewalCall, 5, 3600));
        if (!logoutFirst) {
            decide(retry, renew ? VERIFIED : DENIED);
        }
        var latest = !logoutFirst && renew ? lastRegistration() : null;
        if (latest != null) {
            assertThat(latest.bind(id -> "new")).isTrue();
        }
        var revoke = enqueue(authorized(transport, logout, OWNER, "a", 6, 0));
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo(latest == null ? null : "new");
        decide(revoke, VERIFIED);
        var offline = lifecycle.get(lifecycle.size() - 1);
        assertThat(offline.getType()).isEqualTo(LifecycleType.OFFLINE);
        assertThat(offline.getSession()).isSameAs(latest == null ? old : null);
        assertThat(old.isCurrent()).isFalse();
        if (logoutFirst) {
            decide(retry, renew ? VERIFIED : DENIED);
            if (renew) {
                latest = lastRegistration();
                assertThat(latest).isNotNull();
                assertThat(latest.bind(id -> "new")).isTrue();
            }
        }
        assertThat(old.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo(renew ? "new" : null);
        if (renew) {
            assertThat(latest.isCurrent()).isTrue();
        }
    }

    @Test
    void deniedEarlierLogoutCannotRevokeANewerSuccessfulGeneration() throws Exception {
        var old = register(transport);
        var logout = issue(transport, OWNER, "out", 3, 0);
        var renew = issue(transport, OWNER, "in", 4, 3600);
        var retry = enqueue(authorized(transport, renew, OWNER, "in", 5, 3600));
        var revoke = enqueue(authorized(transport, logout, OWNER, "out", 6, 0));
        decide(retry, VERIFIED);
        var current = lastRegistration();
        assertThat(current.bind(id -> "new")).isTrue();
        decide(revoke, DENIED);
        assertThat(old.isCurrent()).isFalse();
        assertThat(current.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("new");
    }

    @Test
    void failedRenewalBetweenLogoutSubmissionAndCompletionCannotUnblockOldSession() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String logout = issue(transport, OWNER, "out", 3, 0);
        String renewal = issue(transport, OWNER, "in", 4, 3600);
        var retry = enqueue(authorized(transport, renewal, OWNER, "in", 5, 3600));
        var revoke = enqueue(authorized(transport, logout, OWNER, "out", 6, 0));
        decide(retry, DENIED);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        decide(revoke, VERIFIED);
        assertThat(old.isCurrent()).isFalse();
        assertThat(lifecycle.get(lifecycle.size() - 1).getSession()).isSameAs(old);
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
    }

    @Test
    void unverifiedRenewalForTheSameSenderRequiresFreshProofButNotANewSocket() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String renewal = issue(transport, OWNER, "renew", 3, 3600);
        decide(enqueue(authorized(transport, renewal, OWNER, "renew", 4, 3600)), UNVERIFIED);
        assertThat(lastRegistration()).isNull();
        assertThat(old.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(VERIFIED);
        var fresh = register(transport);
        assertThat(fresh.generation()).isNotEqualTo(old.generation());
        assertThat(fresh.bind(id -> "fresh")).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("fresh");
    }

    @Test
    void viaMismatchCannotConcealAnAcceptedIdentityOnTheActualTcpSocket() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String nonce = issue(transport, CHANNEL, "b", 1, 3600);
        decide(enqueue(registration(transport, nonce, CHANNEL, "b", 2, 3600, "UDP")), UNVERIFIED);
        assertThat(lastRegistration()).isNull();
        assertThat(old.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertNoTrustUntilReconnect();
    }

    @Test
    void viaMismatchOnFirstIdentityCanOnlyRemoveTrust() throws Exception {
        String nonce = issue(transport, CHANNEL, "b", 1, 3600);
        decide(enqueue(registration(transport, nonce, CHANNEL, "b", 2, 3600, "UDP")), VERIFIED);
        assertThat(lastRegistration()).isNull();
        assertNoTrustUntilReconnect();
    }

    @Test
    void rejectedIdentityWithAMismatchedViaDoesNotChangeTcpOwnership() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        var nonce = issue(transport, CHANNEL, "b", 1, 3600);
        decide(enqueue(registration(transport, nonce, CHANNEL, "b", 2, 3600, "UDP")), DENIED);
        assertThat(old.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("old");
    }

    @Test
    void acceptedLogoutByADifferentIdentityAlsoDisprovesExclusiveTcpOwnership() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String nonce = issue(transport, CHANNEL, "other", 1, 0);
        decide(enqueue(authorized(transport, nonce, CHANNEL, "other", 2, 0)), VERIFIED);
        var offline = lifecycle.get(lifecycle.size() - 1);
        assertThat(offline.getType()).isEqualTo(LifecycleType.OFFLINE);
        assertThat(offline.getSession()).isNull();
        assertThat(old.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertNoTrustUntilReconnect();
    }

    @Test
    void unverifiedLogoutBeforeAnotherIdentityAlsoPreventsTrustOnThisSocket() throws Exception {
        String nonce = issue(transport, CHANNEL, "other", 1, 0);
        decide(enqueue(authorized(transport, nonce, CHANNEL, "other", 2, 0)), UNVERIFIED);
        assertThat(lifecycle.get(lifecycle.size() - 1).getType()).isEqualTo(LifecycleType.OFFLINE);
        assertNoTrustUntilReconnect();
    }

    @Test
    void rejectedLogoutByADifferentIdentityKeepsTheExistingOwner() throws Exception {
        var old = register(transport);
        assertThat(old.bind(id -> "old")).isTrue();
        String nonce = issue(transport, CHANNEL, "other", 1, 0);
        decide(enqueue(authorized(transport, nonce, CHANNEL, "other", 2, 0)), DENIED);
        assertThat(old.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("old");
    }

    @Test
    void logoutFollowedByTheSameOwnerGetsANewGenerationOnTheSameSocket() throws Exception {
        var old = register(transport);
        String nonce = issue(transport, OWNER, "out", 3, 0);
        decide(enqueue(authorized(transport, nonce, OWNER, "out", 4, 0)), VERIFIED);
        assertThat(lifecycle.get(lifecycle.size() - 1).getSession()).isSameAs(old);
        assertThat(old.isCurrent()).isFalse();
        var fresh = register(transport);
        assertThat(fresh.generation()).isNotEqualTo(old.generation());
        assertThat(fresh.bind(id -> "fresh")).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("fresh");
    }

    @Test
    void acceptedUnverifiedSecondIdentityPermanentlyRetiresSharedSocket() throws Exception {
        var first = register(transport);
        assertThat(first.bind(id -> "first")).isTrue();
        String nonce = issue(transport, CHANNEL, "b", 1, 3600);
        decide(enqueue(authorized(transport, nonce, CHANNEL, "b", 2, 3600)), UNVERIFIED);
        assertThat(lastRegistration()).isNull();
        assertThat(first.isCurrent()).isFalse();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        assertNoTrustUntilReconnect();
    }

    @Test
    void earlierUnverifiedIdentityAlsoPreventsTrustForAnotherSender() throws Exception {
        String nonce = issue(transport, CHANNEL, "b", 1, 3600);
        decide(enqueue(authorized(transport, nonce, CHANNEL, "b", 2, 3600)), UNVERIFIED);
        assertThat(lastRegistration()).isNull();
        assertNoTrustUntilReconnect();
    }

    @Test
    void rejectionOfAnotherIdentityLeavesExistingSessionAlone() throws Exception {
        var registered = register(transport);
        assertThat(registered.bind(id -> "current")).isTrue();
        String nonce = issue(transport, CHANNEL, "b", 1, 3600);
        decide(enqueue(authorized(transport, nonce, CHANNEL, "b", 2, 3600)), DENIED);
        assertThat(registered.isCurrent()).isTrue();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isEqualTo("current");
    }

    @Test
    void compatibilityAcceptanceWithoutMatchingNonceAlsoDetectsASecondIdentity() throws Exception {
        var registered = register(transport);
        assertThat(registered.bind(id -> "current")).isTrue();
        decide(enqueue(authorized(transport, "unknown", CHANNEL, "b", 2, 3600)), UNVERIFIED);
        assertThat(lastRegistration()).isNull();
        assertThat(registered.isCurrent()).isFalse();
        assertNoTrustUntilReconnect();
    }

    @Test
    void lateAcceptedSecondIdentityStillPoisonsItsSocketButNotItsReplacement() throws Exception {
        var registered = register(transport);
        assertThat(registered.bind(id -> "current")).isTrue();
        var earlier = issue(transport, CHANNEL, "b", 1, 3600);
        var delayed = enqueue(authorized(transport, earlier, CHANNEL, "b", 2, 3600));
        var replacement = connection();
        var fresh = issue(replacement, CHANNEL, "new", 3, 3600);
        var next = complete(authorized(replacement, fresh, CHANNEL, "new", 4, 3600));
        assertThat(next.bind(id -> "second")).isTrue();
        decide(delayed, UNVERIFIED);
        assertThat(registered.isCurrent()).isFalse();
        assertThat(next.isCurrent()).isTrue();
        assertThat(deliver(replacement, CHANNEL, "alarm.xml").binding()).isEqualTo("second");
        assertNoTrustUntilReconnect();
    }

    private void assertNoTrustUntilReconnect() throws Exception {
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(VERIFIED);
        assertThat(register(transport)).isNull();
        assertThat(deliver(transport, OWNER, "alarm.xml").binding()).isNull();
        var fresh = connection();
        var replacement = register(fresh);
        assertThat(replacement.bind(id -> "fresh")).isTrue();
        assertThat(deliver(fresh, OWNER, "alarm.xml").binding()).isEqualTo("fresh");
    }

    private void decide(Runnable request, RegistrationDecision result) {
        when(devices.authenticateRegistration(anyString(), any())).thenReturn(result);
        int count = replies.size();
        request.run();
        assertThat(replies).hasSize(count + 1);
        assertThat(replies.get(count).getStatusCode()).isEqualTo(result == DENIED ? 403 : 200);
    }

    private String issue(Object connection, String sender, String call, int sequence, int expires) throws Exception {
        enqueue(authorized(connection, null, sender, call, sequence, expires)).run();
        var reply = replies.get(replies.size() - 1);
        assertThat(reply.getStatusCode()).isEqualTo(401);
        return ((WWWAuthenticateHeader) reply.getHeader(WWWAuthenticateHeader.NAME)).getNonce();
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

    @Test
    void springServerInstallsTheObserverBeforeOpeningListeningPoints() throws Exception {
        var factory = mock(SipFactory.class);
        var stack = mock(gov.nist.javax.sip.SipStackImpl.class);
        var network = new SipTcpNetworkLayer();
        when(stack.getNetworkLayer()).thenReturn(network);
        when(factory.createSipStack(any())).thenAnswer(invocation -> {
            Properties properties = invocation.getArgument(0);
            assertThat(properties.getProperty("gov.nist.javax.sip.NETWORK_LAYER")).isEqualTo(network.getClass().getName());
            assertThat(properties.getProperty("gov.nist.javax.sip.REENTRANT_LISTENER")).isEqualTo("true");
            assertThat(properties.getProperty("gov.nist.javax.sip.TCP_POST_PARSING_THREAD_POOL_SIZE", "0")).isEqualTo("0");
            return stack;
        });
        try (var context = new AnnotationConfigApplicationContext(); var sip = mockStatic(SipFactory.class)) {
            sip.when(SipFactory::getInstance).thenReturn(factory);
            context.registerBean(GbIngressRegistry.class, () -> registry);
            context.register(SipLayer.class);
            context.refresh();
            var layer = context.getBean(SipLayer.class);
            Object created = ReflectionTestUtils.invokeMethod(layer, "getOrCreateSipStack", "192.0.2.1", false);
            assertThat(created).isSameAs(stack);
            assertThat(ReflectionTestUtils.getField(network, "observer")).isSameAs(registry);
            verify(stack).setMessageParserFactory(any(StringMsgParserFactory.class));
            verify(stack, never()).createListeningPoint(anyString(), anyInt(), anyString());
        }
    }

    @Test
    void nativePipelinePauseCannotLendALateBindingOrTimestampToEarlierBytes() throws Exception {
        try (var wire = new NativePipe()) {
            var registered = wire.registerAndPause();
            byte[] alarm = wire.alarm();
            wire.submit(alarm);
            assertThat(alarms).isEmpty();
            now = START.plusSeconds(3);
            assertThat(registered.bind(id -> "later")).isTrue();
            wire.release.countDown();
            wire.awaitFrame();
            var first = alarms.get(0).getReceipt();
            assertThat(first.receivedAt()).isEqualTo(START);
            assertThat(first.binding()).isNull();
            wire.submit(alarm);
            wire.awaitFrame();
            assertThat(alarms).hasSize(2);
            assertThat(alarms.get(1).getReceipt().receivedAt()).isEqualTo(now);
            assertThat(alarms.get(1).getReceipt().binding()).isEqualTo("later");
        }
    }

    @Test
    void fragmentedHeadersBodiesKeepalivesAndCoalescedFramesUseTheirFirstByte() throws Exception {
        try (var wire = new NativePipe()) {
            var registered = wire.registerAndPause();
            byte[] alarm = wire.alarm();
            wire.submit("\r\n\r\n".getBytes(UTF_8), Arrays.copyOfRange(alarm, 0, 5));
            now = START.plusSeconds(3);
            assertThat(registered.bind(id -> "later")).isTrue();
            wire.submit(Arrays.copyOfRange(alarm, 5, alarm.length), alarm, Arrays.copyOf(alarm, alarm.length - 9));
            now = START.plusSeconds(4);
            wire.submit(Arrays.copyOfRange(alarm, alarm.length - 9, alarm.length), alarm);
            wire.release.countDown();
            for (int i = 0; i < 4; i++) {
                wire.awaitFrame();
            }
            assertThat(alarms).extracting(e -> e.getReceipt().receivedAt())
                    .containsExactly(START, START.plusSeconds(3), START.plusSeconds(3), now);
            assertThat(alarms).extracting(e -> e.getReceipt().binding())
                    .containsExactly(null, "later", "later", "later");
        }
    }

    @Test
    void staleConnectionBytesAreNeverReboundToAnotherRegistration() throws Exception {
        try (var wire = new NativePipe()) {
            var prior = wire.registerAndPause();
            assertThat(prior.bind(id -> "original")).isTrue();
            wire.submit(wire.alarm());
            now = START.plusSeconds(3);
            var other = connection();
            var replacement = register(other);
            assertThat(replacement.bind(id -> "replacement")).isTrue();
            wire.release.countDown();
            wire.awaitFrame();
            assertThat(prior.isCurrent()).isFalse();
            assertThat(alarms).hasSize(1);
            assertThat(alarms.get(0).getReceipt().receivedAt()).isEqualTo(START);
            assertThat(alarms.get(0).getReceipt().binding()).isNull();
            assertThat(deliver(other, OWNER, "alarm.xml").binding()).isEqualTo("replacement");
        }
    }

    @Test
    void directPipelineWritesHaveNoProofButStillOneOriginalAlarm() throws Exception {
        try (var wire = new NativePipe()) {
            var session = wire.registerAndPause();
            assertThat(session.bind(id -> "current")).isTrue();
            wire.pipe.write(wire.alarm());
            wire.release.countDown();
            wire.awaitFrame();
            assertThat(alarms).hasSize(1);
            assertThat(alarms.get(0).getReceipt()).isNull();
        }
    }

    /** RI parser and SDK listener run normally. Only input bytes, transport and authentication are controlled. */
    private final class NativePipe implements AutoCloseable {
        private final InputStream raw = mock(InputStream.class);
        private final TcpInboundStream stream;
        private final Pipeline pipe;
        private final PipelinedMsgParser parser;
        private final Thread parserThread;
        private final CountDownLatch release = new CountDownLatch(1);
        private final BlockingQueue<Object> completions = new LinkedBlockingQueue<>();
        private final AtomicBoolean pause = new AtomicBoolean();

        NativePipe() throws Exception {
            var stack = mock(SIPTransactionStack.class);
            when(stack.getMessageParserFactory()).thenReturn(new StringMsgParserFactory());
            var socket = (Socket) ReflectionTestUtils.getField(transport, "mySock");
            stream = new TcpInboundStream(raw, socket, registry);
            pipe = new Pipeline(stream, -1, null);
            parser = new PipelinedMsgParser(stack, transport, pipe, 8192);
            ReflectionTestUtils.setField(transport, "myClientInputStream", stream);
            ReflectionTestUtils.setField(transport, "myParser", parser);
            parserThread = (Thread) ReflectionTestUtils.getField(parser, "mythread");
            doAnswer(i -> {
                try {
                    SIPRequest actual = i.getArgument(0);
                    actual.setLocalAddress(InetAddress.getByName("192.0.2.1"));
                    actual.setPeerPacketSourceAddress(InetAddress.getByName("192.0.2.2"));
                    actual.setPeerPacketSourcePort(5060);
                    actual.setMessageChannel(transport);
                    enqueue(new RequestEvent(this, tx, null, actual)).run();
                    boolean hold = pause.getAndSet(false);
                    completions.add(true);
                    if (hold && !release.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("parser gate timed out");
                    }
                } catch (Throwable failure) {
                    completions.add(failure);
                }
                return null;
            }).when(transport).processMessage(any());
            parser.processInput();
        }

        GbRegistrationSession registerAndPause() throws Exception {
            submit(encode(authorized(null, null, OWNER, "a", 1, 3600)));
            awaitFrame();
            assertThat(replies.get(0).getStatusCode()).isEqualTo(401);
            var challenge = (WWWAuthenticateHeader) replies.get(0).getHeader(WWWAuthenticateHeader.NAME);
            pause.set(true);
            submit(encode(authorized(null, challenge.getNonce(), OWNER, "a", 2, 3600)));
            awaitFrame();
            assertThat(replies.get(1).getStatusCode()).isEqualTo(200);
            var created = lastRegistration();
            assertThat(created).isNotNull();
            return created;
        }

        private byte[] encode(RequestEvent event) {
            return ((SIPRequest) event.getRequest()).encodeAsBytes("TCP");
        }

        byte[] alarm() throws Exception {
            return encode(message(null, OWNER, "alarm.xml"));
        }

        void submit(byte[]... parts) throws Exception {
            var merged = new ByteArrayOutputStream();
            for (byte[] part : parts) {
                merged.write(part);
            }
            byte[] data = merged.toByteArray();
            assertThat(data.length).isLessThanOrEqualTo(4096);
            doAnswer(i -> {
                System.arraycopy(data, 0, i.getArgument(0), 0, data.length);
                return data.length;
            }).when(raw).read(any(byte[].class), eq(0), eq(4096));
            byte[] buffer = new byte[4096];
            int count = stream.read(buffer, 0, buffer.length);
            assertThat(count).isEqualTo(data.length);
            pipe.write(buffer, 0, count);
        }

        void awaitFrame() throws Exception {
            Object result = completions.poll(5, TimeUnit.SECONDS);
            if (result instanceof Throwable failure) {
                throw new AssertionError(failure);
            }
            assertThat(result).as("RI frame reached the SDK listener").isEqualTo(true);
        }

        @Override
        public void close() throws Exception {
            release.countDown();
            parser.close();
            pipe.close();
            parserThread.join(5000);
            assertThat(parserThread.isAlive()).isFalse();
        }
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
        return registration(channel, nonce, sender, call, seq, expires, channel instanceof UDPMessageChannel ? "UDP" : "TCP");
    }

    private RequestEvent registration(Object channel, String nonce, String sender, String call, int seq,
                                      int expires, String via) throws Exception {
        String auth = nonce == null ? "" : "Authorization: Digest username=\"" + sender
                + "\",realm=\"3402000000\",nonce=\"" + nonce + "\",uri=\"sip:" + SERVER + "@192.0.2.1:5060\"\r\n";
        return request(channel, sender, call, seq, "REGISTER", "Contact: <sip:" + sender
                + "@192.0.2.2:5060>\r\nExpires: " + expires + "\r\n" + auth, "", via);
    }

    private RequestEvent request(Object transport, String sender, String call, int seq,
                                 String method, String headers, String body) throws Exception {
        return request(transport, sender, call, seq, method, headers, body,
                transport instanceof UDPMessageChannel ? "UDP" : "TCP");
    }

    private RequestEvent request(Object transport, String sender, String call, int seq,
                                 String method, String headers, String body, String via) throws Exception {
        String to = "REGISTER".equals(method) ? sender : SERVER;
        String wire = method + " sip:" + SERVER + "@192.0.2.1:5060 SIP/2.0\r\n"
                + "Via: SIP/2.0/" + via + " 192.0.2.2:5060;branch=z9hG4bK-event-" + ++branch + "\r\n"
                + "From: <sip:" + sender + "@192.0.2.2>;tag=a\r\nTo: <sip:" + to + "@192.0.2.1>\r\n"
                + "Call-ID: " + call + "@192.0.2.2\r\nCSeq: " + seq + " " + method + "\r\n"
                + "Max-Forwards: 70\r\n" + headers + "Content-Length: " + body.getBytes(UTF_8).length + "\r\n\r\n" + body;
        SIPRequest request;
        if (transport instanceof TCPMessageChannel channel) {
            var raw = wire.getBytes(UTF_8);
            var owner = (Socket) ReflectionTestUtils.getField(channel, "mySock");
            var stream = new TcpInboundStream(new ByteArrayInputStream(raw), owner, registry);
            ReflectionTestUtils.setField(channel, "myClientInputStream", stream);
            assertThat(stream.read(new byte[4096])).isEqualTo(raw.length);
            // RI 1.3.0-91 emits LF header lines and two terminating CRLFs.
            String header = wire.substring(0, wire.indexOf("\r\n\r\n") + 2)
                    .replace("\r\n", "\n") + "\r\n\r\n";
            request = (SIPRequest) new StringMsgParserFactory().createMessageParser(null)
                    .parseSIPMessage(header.getBytes(UTF_8), false, false, channel);
            request.setMessageContent(body.getBytes(UTF_8));
        } else {
            request = (SIPRequest) SipFactory.getInstance().createMessageFactory().createRequest(wire);
        }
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
