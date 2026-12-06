package io.github.lunasaw.gbproxy.server.transmit.response.invite;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import io.github.lunasaw.gbproxy.server.api.DeviceSessionListener;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerSessionEvent;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TalkInviteResponseTest {
    private static final String ANSWER = "v=0\r\nc=IN IP4 127.0.0.1\r\nm=audio 39001 RTP/AVP 8\r\na=recvonly\r\n";

    @Test void onlyTalkExposesTheBoundedUnmodifiedAnswer() {
        assertEquals(ANSWER, InviteResponseProcessor.selectTalkAnswer(bytes("v=0\r\ns=Talk\r\n"), bytes(ANSWER)));
        assertNull(InviteResponseProcessor.selectTalkAnswer(bytes("v=0\r\ns=Play\r\n"), bytes(ANSWER)));
        assertNull(InviteResponseProcessor.selectTalkAnswer(bytes("v=0\r\ns=Talk\r\n"), new byte[8193]));
        assertNull(InviteResponseProcessor.selectTalkAnswer(null, bytes(ANSWER)));
    }

    @Test void previousListenerAndEventFactoriesStayCompatible() {
        var legacy = new AtomicReference<String>();
        var listener = new DeviceSessionListener() {
            @Override public void onInviteOk(String device, String callId) { legacy.set(callId); }
        };
        listener.onInviteOk("device", "call-id", ANSWER);
        assertEquals("call-id", legacy.get());
        assertNull(ServerSessionEvent.inviteOk(this, "device", "call-id").getRawSdp());
        assertEquals(ANSWER, ServerSessionEvent.inviteOk(this, "device", "call-id", ANSWER).getRawSdp());
    }

    @Test void duplexIsNegotiatedWithoutChangingLegacySendOnly() {
        var udp = io.github.lunasaw.gb28181.common.entity.enums.StreamModeEnum.UDP;
        var legacy = io.github.lunasaw.gbproxy.server.entity.InviteEntity
            .getInviteTalkBody(udp, "34020000001320000092", "127.0.0.1", 39001, "12345").toString();
        var duplex = io.github.lunasaw.gbproxy.server.entity.InviteEntity
            .getInviteTalkBody(udp, "34020000001320000092", "127.0.0.1", 39001, "12345", true).toString();
        org.junit.jupiter.api.Assertions.assertTrue(legacy.contains("a=sendonly\r\n"));
        org.junit.jupiter.api.Assertions.assertTrue(duplex.contains("a=sendrecv\r\n"));
    }

    private static byte[] bytes(String text) { return text.getBytes(UTF_8); }
}
