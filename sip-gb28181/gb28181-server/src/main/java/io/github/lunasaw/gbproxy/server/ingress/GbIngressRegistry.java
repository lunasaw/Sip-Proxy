package io.github.lunasaw.gbproxy.server.ingress;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import io.github.lunasaw.gbproxy.server.api.ingress.GbRegistrationSession;
import io.github.lunasaw.sip.common.service.RegistrationDecision;
import io.github.lunasaw.sip.common.utils.SipUtils;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sip.header.AuthorizationHeader;
import java.net.Socket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** Process-local transport proofs. No durable IDs or database calls belong in this registry. */
@Slf4j
@Component
public final class GbIngressRegistry {
    /** Upper bound on synchronous body copying and parsing. Larger messages retain legacy processing. */
    public static final int MAX_BODY_BYTES = AlarmFacts.MAX_BODY_BYTES;
    private static final Duration CHALLENGE_TTL = Duration.ofSeconds(60);
    private final Cache<String, Attempt> challenges = Caffeine.newBuilder()
            .maximumSize(16_384).expireAfterWrite(CHALLENGE_TTL).build();
    private final Cache<String, Slot> registrations = Caffeine.newBuilder()
            .maximumSize(65_536).expireAfterAccess(Duration.ofHours(24)).build();
    // Weak keys use reference identity. A multiplexed connection cannot become trusted again.
    private final Cache<Socket, String> principals = Caffeine.newBuilder().weakKeys().build();
    private final AtomicLong arrival = new AtomicLong();
    private final Clock clock;
    private volatile boolean closed;

    public GbIngressRegistry() {
        this(Clock.systemUTC());
    }

    GbIngressRegistry(Clock clock) {
        this.clock = clock;
    }

    /** Capture order and consume the one-use challenge on receipt, never on an executor thread. */
    public Attempt begin(SIPRequest request) {
        long order = arrival.incrementAndGet();
        Instant received = clock.instant();
        String sender = SipUtils.getUserIdFromFromHeader(request);
        var auth = (AuthorizationHeader) request.getHeader(AuthorizationHeader.NAME);
        if (closed || sender == null || sender.isBlank()) {
            return null;
        }
        var channel = TcpIngressConnection.capture(request);
        String call = SipUtils.getCallId(request);
        long sequence = request.getCSeq().getSeqNumber();
        int expires = request.getExpires().getExpires();
        if (auth == null) {
            return new Attempt(received, sender, call, sequence, expires, channel, order, null);
        }
        Slot slot = registrations.get(sender, key -> new Slot());
        Attempt proof = auth.getNonce() == null ? null : challenges.asMap().remove(auth.getNonce());
        boolean verified = proof != null && channel != null && channel.same(proof.channel)
                && sender.equals(auth.getUsername()) && sender.equals(proof.sender)
                && call != null && call.equals(proof.call) && sequence > proof.sequence
                && !received.isBefore(proof.received) && received.isBefore(proof.received.plus(CHALLENGE_TTL));
        synchronized (slot) {
            if (verified && (proof.order <= slot.applied || proof.order <= slot.newestProof)) {
                return null;
            }
            if (verified) {
                slot.newestProof = proof.order;
                slot.pending = Math.max(slot.pending, order);
            }
            return new Attempt(received, sender, call, sequence, expires, verified ? channel : null, order, slot);
        }
    }

    /** Freeze the verified generation and its lookup before parsing or dispatching this message. */
    public Function<byte[], GbAlarmReceipt> prepareAlarm(SIPRequest request) {
        long order = arrival.incrementAndGet();
        Instant received = clock.instant();
        String sender = SipUtils.getUserIdFromFromHeader(request);
        Slot slot = sender == null ? null : registrations.getIfPresent(sender);
        Session session = slot == null || slot.pending != 0 ? null : slot.current;
        // A platform commit can race with this read even when both instants compare equal.
        Binding snapshot = session == null ? null : session.lookup;
        if (session == null || session.receivedAt().isAfter(received) || !session.isCurrent()
                || !session.channel.same(TcpIngressConnection.capture(request))) {
            return body -> capture(received, null, null, body);
        }
        Function<String, ?> lookup = snapshot == null || snapshot.published() >= order ? null : snapshot.lookup();
        return body -> capture(received, session, lookup, body);
    }

    private static GbAlarmReceipt capture(Instant received, Session session, Function<String, ?> lookup, byte[] body) {
        var facts = AlarmFacts.read(body);
        if (facts == null) {
            return null;
        }
        Object binding = null;
        if (lookup != null && facts.deviceId() != null && !facts.deviceId().isBlank()) {
            try {
                binding = lookup.apply(facts.deviceId());
            } catch (RuntimeException unavailable) {
                log.warn("Alarm ingress binding unavailable");
            }
        }
        return new GbAlarmReceipt(received, session, facts.deviceId(), facts.sn(), facts.method(),
                facts.type(), facts.time(), facts.priority(), binding);
    }

    /** One REGISTER envelope. Holds no request or credentials. */
    public final class Attempt {
        private final Instant received;
        private final String sender;
        private final String call;
        private final long sequence;
        private final int expires;
        private final TcpIngressConnection channel;
        private final long order;
        private final Slot slot;

        private Attempt(Instant received, String sender, String call, long sequence, int expires,
                        TcpIngressConnection channel, long order, Slot slot) {
            this.received = received;
            this.sender = sender;
            this.call = call;
            this.sequence = sequence;
            this.expires = expires;
            this.channel = channel;
            this.order = order;
            this.slot = slot;
        }

        public void challenge(String nonce) {
            if (!closed && slot == null && channel != null && channel.open()) {
                challenges.put(nonce, this);
            }
        }

        public void cancelChallenge(String nonce) {
            challenges.asMap().remove(nonce, this);
        }

        /** A failed or denied challenge must not keep an older, valid registration blocked. */
        public void finish() {
            if (slot != null) {
                synchronized (slot) {
                    if (slot.pending == order) {
                        slot.pending = 0;
                    }
                }
            }
        }

        /** Apply only after successful authentication and the original 200 response. */
        public GbRegistrationSession accepted(RegistrationDecision decision, String userId, int lifetime) {
            if (closed || slot == null || !sender.equals(userId) || lifetime != expires) {
                return null;
            }
            synchronized (slot) {
                if (order < slot.pending || order <= slot.applied || registrations.getIfPresent(sender) != slot) {
                    return null;
                }
                slot.applied = order;
                Session previous = slot.current;
                if (previous != null) {
                    previous.invalidate();
                }
                if (expires <= 0) {
                    return previous;
                }
                if (decision != RegistrationDecision.VERIFIED || channel == null || !channel.open()
                        || !clock.instant().isBefore(received.plusSeconds(expires))) {
                    return null;
                }
                Socket key = channel.identity();
                if (key == null || !sender.equals(principals.asMap().merge(key, sender,
                        (owner, next) -> owner.equals(next) ? owner : ""))) {
                    return null;
                }
                slot.current = new Session(this);
                return slot.current;
            }
        }
    }

    private static final class Slot {
        private volatile Session current;
        private long applied;
        private long newestProof;
        private volatile long pending;
    }

    private record Binding(long published, Function<String, ?> lookup) {}

    private final class Session implements GbRegistrationSession {
        private final UUID generation = UUID.randomUUID();
        private final String sender;
        private final TcpIngressConnection channel;
        private final Instant received;
        private final Instant expires;
        private final Slot slot;
        private volatile Binding lookup;

        Session(Attempt attempt) {
            this.sender = attempt.sender;
            this.received = attempt.received;
            this.expires = received.plusSeconds(attempt.expires);
            this.slot = attempt.slot;
            this.channel = attempt.channel;
        }

        public UUID generation() { return generation; }
        public String senderId() { return sender; }
        public Instant receivedAt() { return received; }
        public Instant expiresAt() { return expires; }

        public boolean isCurrent() {
            Socket key = channel.identity();
            if (!closed && slot.current == this && registrations.getIfPresent(sender) == slot
                    && key != null && sender.equals(principals.getIfPresent(key))
                    && clock.instant().isBefore(expires) && channel.open()) {
                return true;
            }
            invalidate();
            return false;
        }

        public boolean bind(Function<String, ?> resolver) {
            synchronized (slot) {
                if (resolver == null || lookup != null || !isCurrent()) {
                    return false;
                }
                lookup = new Binding(arrival.incrementAndGet(), resolver);
                return true;
            }
        }

        public void invalidate() {
            synchronized (slot) {
                if (slot.current == this) {
                    slot.current = null;
                }
                lookup = null;
            }
        }
    }

    @PreDestroy
    public void close() {
        closed = true;
        challenges.invalidateAll();
        registrations.asMap().values().forEach(slot -> {
            Session current = slot.current;
            if (current != null) {
                current.invalidate();
            }
        });
        registrations.invalidateAll();
        principals.invalidateAll();
    }
}
