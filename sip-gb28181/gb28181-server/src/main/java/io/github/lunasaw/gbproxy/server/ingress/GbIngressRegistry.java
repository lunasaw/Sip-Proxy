package io.github.lunasaw.gbproxy.server.ingress;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import io.github.lunasaw.gbproxy.server.api.ingress.GbRegistrationSession;
import io.github.lunasaw.sip.common.conf.msg.TcpInboundStream;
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
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.IntFunction;

/** Process-local transport proofs. No durable IDs or database calls belong in this registry. */
@Slf4j
@Component
public final class GbIngressRegistry implements TcpInboundStream.Observer {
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

    /**
     * Executed on the socket reader before the RI enqueues any of these bytes.
     * Reserve the range now, so coalesced frames retain their wire order. The
     * returned function only indexes an already frozen snapshot.
     */
    @Override
    public IntFunction<?> atRead(Socket source, int byteCount) {
        long first = arrival.getAndAdd(byteCount) + 1;
        Instant received = clock.instant();
        String owner = principals.getIfPresent(source);
        Slot slot = owner == null || owner.isEmpty() ? null : registrations.getIfPresent(owner);
        Session active = slot == null ? null : slot.ready();
        if (closed || active == null || active.created >= first || active.channel.identity() != source
                || received.isBefore(active.received) || !received.isBefore(active.expires)) {
            return index -> new Evidence(first + index, received, null, null);
        }
        Binding binding = active.lookup;
        Function<String, ?> lookup = binding == null || binding.published() >= first ? null : binding.lookup();
        return index -> new Evidence(first + index, received, active, lookup);
    }

    private record Evidence(long order, Instant received, Session session, Function<String, ?> lookup) {}

    private Evidence take(SIPRequest request, TcpIngressConnection channel) {
        if (channel == null) {
            return null;
        }
        Object stamp = TcpInboundStream.take(request, channel.identity(), this);
        var via = request.getTopmostViaHeader();
        if (via == null || !"TCP".equalsIgnoreCase(via.getTransport())) {
            return null;
        }
        return stamp instanceof Evidence evidence ? evidence : null;
    }

    /** Consume the one-use challenge using the ordering of the original wire bytes. */
    public Attempt begin(SIPRequest request) {
        var channel = TcpIngressConnection.capture(request);
        var observed = take(request, channel);
        long order = observed == null ? arrival.incrementAndGet() : observed.order();
        Instant received = observed == null ? clock.instant() : observed.received();
        String sender = SipUtils.getUserIdFromFromHeader(request);
        var auth = (AuthorizationHeader) request.getHeader(AuthorizationHeader.NAME);
        if (closed || sender == null || sender.isBlank()) {
            return null;
        }
        String call = SipUtils.getCallId(request);
        long sequence = request.getCSeq().getSeqNumber();
        int expires = request.getExpires().getExpires();
        if (auth == null) {
            return new Attempt(received, sender, call, sequence, expires,
                    observed == null ? null : channel, order, null, Proof.UNMATCHED);
        }
        Slot slot = registrations.get(sender, key -> new Slot());
        Attempt proof = auth.getNonce() == null ? null : challenges.asMap().remove(auth.getNonce());
        boolean matched = observed != null && proof != null && proof.issued < order
                && channel.same(proof.channel)
                && sender.equals(auth.getUsername()) && sender.equals(proof.sender)
                && call != null && call.equals(proof.call) && sequence > proof.sequence
                && !received.isBefore(proof.received) && received.isBefore(proof.received.plus(CHALLENGE_TTL));
        // A challenge and its response form one operation. A later proof can still be
        // denied, so only a successful 200 advances the sender's applied order.
        long operation = matched ? proof.order : order;
        synchronized (slot) {
            Proof status = Proof.UNMATCHED;
            if (matched) {
                status = slot.pending.higher(operation) == null ? Proof.MATCHED : Proof.OVERTAKEN;
            }
            if (operation > slot.applied) {
                slot.pending.add(operation);
            }
            return new Attempt(received, sender, call, sequence, expires, channel, operation, slot, status);
        }
    }

    /** A missing stream proof cannot be reconstructed from listener time or the current session. */
    public Function<byte[], GbAlarmReceipt> prepareAlarm(SIPRequest request) {
        var channel = TcpIngressConnection.capture(request);
        var observed = take(request, channel);
        if (observed == null) {
            return body -> null;
        }
        Session session = observed.session();
        if (session == null || !session.sender.equals(SipUtils.getUserIdFromFromHeader(request))
                || session.slot.ready() != session || !session.isCurrent() || !session.channel.same(channel)) {
            return body -> capture(observed.received(), null, null, body);
        }
        return body -> capture(observed.received(), session, observed.lookup(), body);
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

    private enum Proof { UNMATCHED, MATCHED, OVERTAKEN }

    /** One REGISTER envelope. Holds no request or credentials. */
    public final class Attempt {
        private final Instant received;
        private final String sender;
        private final String call;
        private final long sequence;
        private final int expires;
        private final TcpIngressConnection channel;
        private final long order;
        private long issued;
        private final Slot slot;
        private final Proof proof;

        private Attempt(Instant received, String sender, String call, long sequence, int expires,
                        TcpIngressConnection channel, long order, Slot slot, Proof proof) {
            this.received = received;
            this.sender = sender;
            this.call = call;
            this.sequence = sequence;
            this.expires = expires;
            this.channel = channel;
            this.order = order;
            this.slot = slot;
            this.proof = proof;
        }

        public void challenge(String nonce) {
            if (!closed && slot == null && channel != null && channel.open()) {
                issued = arrival.incrementAndGet();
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
                    slot.pending.remove(order);
                }
            }
        }

        /** Apply only after successful authentication and the original 200 response. */
        public GbRegistrationSession accepted(RegistrationDecision decision, String userId, int lifetime) {
            if (closed || slot == null || !sender.equals(userId) || lifetime != expires
                    || decision == null || decision == RegistrationDecision.DENIED) {
                return null;
            }
            // Exclusivity concerns every identity accepted on this socket, including
            // passwordless, stale or unmatched registrations. A 403 never reaches here.
            Socket key = channel == null ? null : channel.identity();
            boolean exclusive = expires > 0 && key != null && sender.equals(principals.asMap().merge(key, sender,
                    (owner, next) -> owner.equals(next) ? owner : ""));
            synchronized (slot) {
                if (order <= slot.applied || registrations.getIfPresent(sender) != slot) {
                    return null;
                }
                // A later denial never undoes a successful logout. Once superseded, older
                // in-flight requests no longer block the successfully applied generation.
                slot.applied = order;
                slot.pending.headSet(order, true).clear();
                Session previous = slot.current;
                if (previous != null) {
                    previous.invalidate();
                }
                if (expires <= 0) {
                    return previous;
                }
                // A crossed earlier proof may revoke its predecessor, but it must not
                // issue a binding while an already queued later operation is unresolved.
                if (decision != RegistrationDecision.VERIFIED || proof == Proof.UNMATCHED
                        || (proof == Proof.OVERTAKEN && !slot.pending.isEmpty()) || !exclusive
                        || !channel.open() || !clock.instant().isBefore(received.plusSeconds(expires))) {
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
        private final NavigableSet<Long> pending = new TreeSet<>();

        synchronized Session ready() {
            return pending.isEmpty() ? current : null;
        }
    }

    private record Binding(long published, Function<String, ?> lookup) {}

    private final class Session implements GbRegistrationSession {
        private final UUID generation = UUID.randomUUID();
        private final long created = arrival.incrementAndGet();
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
