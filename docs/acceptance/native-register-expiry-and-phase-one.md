# Native SIP REGISTER expiry and phase-one verification

## Functional regression: isolated UDP, independent registrar

Sip-Proxy 1.8.10's public REGISTER path initially sends statelessly, so the challenged response has no original transaction from which to read `Expires`. The retry falls back to 3600 seconds. A successful SIP response can therefore leave the registered device online after the caller requested unregistration.

The minimal candidate uses the existing JAIN non-INVITE client transaction for the initial REGISTER, keeping the original expiry available. It does not change identity, credentials, digest routing, or MESSAGE and NOTIFY. The two affected Java source blobs on `dev` were byte-for-byte identical to the release baseline (Sip-Proxy `553ac85f27f09732d4cf8783f1251d40b4634bf7`); this local red/green comparison was performed with the released dependencies and replacement compiled classes, not a new SDK publication.

| Ordinary public SDK flow | Released 1.8.10 | Local candidate |
| --- | --- | --- |
| Digest REGISTER and unregister | 120→3600, 0→3600; two successful SIP replies, one active registration left | 120→120, 0→0; two independently validated success replies, zero active registrations left |
| Digest renew with same device ID | Not asserted in this positive comparison | 120→120 initial, 90→90 renewal, 0→0 logout; active 1→1→0 |
| No challenge | Not asserted in this positive comparison | 120 and 0 succeed; zero active left |
| Direct protocol denial | One denial; no typed status event in scope | Same observed behavior |
| Native transaction cleanup | Not asserted in this positive comparison | Authenticated cycle returned transaction table to zero before stack close |

The independent fixture used synthetic credentials and an explicit device-to-platform Digest account mapping. Per-device credential mapping and multiple client identities sharing one provider are separate gaps; they are not addressed here. Initial UDP transaction state and standard retransmission behavior change; TCP/memory/capacity should be assessed separately.

## Capacity and release decision

- The 10,000-device TCP browser-controlled run in [device-simulator #2](https://github.com/lunasaw/device-simulator/pull/2) reported 1,200,000/1,200,000 heartbeat responses (p99 43.314 ms) and 1,200/1,200 point-play signaling transactions (p99 175.403 ms); authenticated unregister left the registry empty. This is a separate native server and load generator result, not an SDK-client scale result, UDP proof, or video-media acceptance.
- Independent generator calibration at 20,000 messages in 1.706 s does not show server throughput. The stock single native server matched only 1,285 heartbeats in the two-second envelope of the recorded comparison; the one-XML-parse candidate did not pass the all-responses gate either. Eventual acknowledgements do not satisfy a two-second deadline.
- Isolated UDP cold start did not achieve lossless first-round acceptance at 20,000 (18,493 matched; 1,507 socket receive drops); the 20,000/20,000 warm round cannot replace that result.
- Phase one remains open. The acceptance gate is all matching fresh replies at the measured deadline plus verified deregistration and zero active devices. Do not use sharding or media-phase results to close it.
