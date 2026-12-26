package io.github.lunasaw.sip.common.conf.msg;

import gov.nist.javax.sip.message.SIPRequest;
import gov.nist.javax.sip.stack.TCPMessageChannel;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class TcpInboundStreamTest {
    private static final String HEADER = "MESSAGE sip:server@192.0.2.1 SIP/2.0\r\n"
            + "Via: SIP/2.0/TCP 192.0.2.2;branch=z9hG4bK-test\r\n"
            + "From: <sip:sender@192.0.2.2>;tag=a\r\nTo: <sip:server@192.0.2.1>\r\n"
            + "Call-ID: a@192.0.2.2\r\nCSeq: 1 MESSAGE\r\nMax-Forwards: 70\r\nContent-Length: 4\r\n\r\n";
    private final AtomicInteger position = new AtomicInteger();
    private final Socket socket = mock(Socket.class);
    private final TCPMessageChannel channel = mock(TCPMessageChannel.class);
    private final TcpInboundStream.Observer observer = (source, length) -> {
        int start = position.getAndAdd(length);
        return offset -> start + offset;
    };

    @Test
    void headerReadBeforeBodyLeavesExactNextFrameAndOnlyOneClaim() throws Exception {
        var stream = stream(HEADER + "body" + HEADER + "body", observer);
        assertThat(stream.read(new byte[HEADER.length()])).isEqualTo(HEADER.length());
        var first = parse(HEADER);
        assertThat(stream.read()).isEqualTo('b');
        assertThat(stream.read(new byte[4096])).isEqualTo(HEADER.length() + 7);
        assertThat(TcpInboundStream.take(first, mock(Socket.class), observer)).isNull();
        assertThat(TcpInboundStream.take(first, socket, observer)).isEqualTo(0);
        assertThat(TcpInboundStream.take(first, socket, observer)).isNull();
        var next = parse(HEADER);
        assertThat(TcpInboundStream.take(next, socket, observer)).isEqualTo(HEADER.length() + 4);
    }

    @Test
    void parserMismatchDisablesFurtherClaimsWithoutAffectingOriginalBytes() throws Exception {
        var stream = stream(HEADER + "body" + HEADER + "body", observer);
        byte[] actual = new byte[4096];
        int count = stream.read(actual);
        assertThat(new String(actual, 0, count, UTF_8)).isEqualTo(HEADER + "body" + HEADER + "body");
        var changed = parse(HEADER.replace("1 MESSAGE", "2 MESSAGE"));
        assertThat(TcpInboundStream.take(changed, socket, observer)).isNull();
        assertThat(TcpInboundStream.take(parse(HEADER), socket, observer)).isNull();
    }

    @Test
    void overflowAndThrowingObserversLeaveTheDataPathAvailable() throws Exception {
        var full = stream(HEADER + "body" + HEADER + "body", observer);
        for (int n = 0; n < 257; n++) {
            assertThat(full.read()).isGreaterThanOrEqualTo(0);
        }
        assertThat(full.read(new byte[4096])).isPositive();
        assertThat(TcpInboundStream.take(parse(HEADER), socket, observer)).isNull();
        TcpInboundStream.Observer failure = (source, length) -> { throw new IllegalStateException("stopped"); };
        var unavailable = stream(HEADER + "body", failure);
        assertThat(unavailable.read(new byte[4096])).isEqualTo(HEADER.length() + 4);
        assertThat(TcpInboundStream.take(parse(HEADER), socket, failure)).isNull();
    }

    @Test
    void closedStreamCannotOfferOrRetainAnOutstandingObservation() throws Exception {
        var stream = stream(HEADER + "body", observer);
        assertThat(stream.read(new byte[4096])).isPositive();
        var parsed = parse(HEADER);
        stream.close();
        assertThat(TcpInboundStream.take(parsed, socket, observer)).isNull();
    }

    private TcpInboundStream stream(String wire, TcpInboundStream.Observer capture) {
        var input = new TcpInboundStream(new ByteArrayInputStream(wire.getBytes(UTF_8)), socket, capture);
        ReflectionTestUtils.setField(channel, "myClientInputStream", input);
        return input;
    }

    private SIPRequest parse(String wire) throws Exception {
        String normalized = wire.substring(0, wire.length() - 2).replace("\r\n", "\n") + "\r\n\r\n";
        var message = (SIPRequest) new StringMsgParserFactory().createMessageParser(null)
                .parseSIPMessage(normalized.getBytes(UTF_8), false, false, channel);
        message.setMessageChannel(channel);
        return message;
    }
}
