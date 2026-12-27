package io.github.lunasaw.gbproxy.server.api.ingress;

import java.time.Instant;

/**
 * Whitelisted Notify.Alarm facts copied at first SDK receipt. A missing session or binding
 * means the application cannot attribute this message. Check session currency again at use.
 * The opaque binding must be immutable and is never part of the wire payload.
 */
public record GbAlarmReceipt(Instant receivedAt, GbRegistrationSession session, String deviceId,
                             String sn, String alarmMethod, String alarmType, String alarmTime,
                             String alarmPriority, Object binding) {
    @Override
    public String toString() {
        return "GbAlarmReceipt[receivedAt=" + receivedAt + ", bound=" + (binding != null) + "]";
    }
}
