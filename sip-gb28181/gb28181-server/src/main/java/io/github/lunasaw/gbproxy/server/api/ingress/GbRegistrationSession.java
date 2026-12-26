package io.github.lunasaw.gbproxy.server.api.ingress;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;

/** Process-local, single-registration identity. Never send the handle or its binding over the wire. */
public interface GbRegistrationSession {
    /** Unique even across restarts and subsequent registrations on the same connection. */
    UUID generation();

    /** Authenticated SIP user, independent of the XML reporting device/channel. */
    String senderId();

    /** First receipt of the authenticated REGISTER. */
    Instant receivedAt();

    /** Exclusive registration deadline. */
    Instant expiresAt();

    /** Also checks revocation, expiry and the underlying transport instance. */
    boolean isCurrent();

    /**
     * Install a lookup over an immutable snapshot once, after the application transaction commits.
     * It runs synchronously at ingress with the XML DeviceID. It must not block, perform I/O or
     * resolve a new registration later. Return null for unknown or ambiguous ownership.
     *
     * @return false for an expired, revoked or previously bound registration
     */
    boolean bind(Function<String, ?> lookup);

    /** Permanently revoke this generation without affecting its replacements. */
    void invalidate();
}
