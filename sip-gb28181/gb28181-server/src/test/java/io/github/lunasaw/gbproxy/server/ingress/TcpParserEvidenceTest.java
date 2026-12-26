package io.github.lunasaw.gbproxy.server.ingress;

import gov.nist.javax.sip.message.SIPRequest;
import gov.nist.javax.sip.parser.Pipeline;
import gov.nist.javax.sip.parser.PipelinedMsgParser;
import gov.nist.javax.sip.parser.SIPMessageListener;
import io.github.lunasaw.sip.common.conf.msg.StringMsgParserFactory;
import gov.nist.javax.sip.stack.SIPTransactionStack;
import gov.nist.javax.sip.stack.TCPMessageChannel;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Run the pinned RI parser over memory bytes. A pooled continuation must not be mistaken for its reader. */
class TcpParserEvidenceTest {
    @Test
    void nativeParserAcceptsOnlyTheOriginalReceiveThreadAndReleasesOnClose() throws Exception {
        var stack = mock(SIPTransactionStack.class);
        when(stack.getMessageParserFactory()).thenReturn(new StringMsgParserFactory());
        var listener = mock(SIPMessageListener.class);
        var channel = mock(TCPMessageChannel.class);
        var socket = mock(Socket.class);
        when(socket.isConnected()).thenReturn(true);
        var pipe = new Pipeline(InputStream.nullInputStream(), -1, null);
        var parser = new PipelinedMsgParser(stack, listener, pipe, 4096);
        ReflectionTestUtils.setField(channel, "mySock", socket);
        ReflectionTestUtils.setField(channel, "myParser", parser);
        var results = new LinkedBlockingQueue<Observation>();
        doAnswer(i -> {
            SIPRequest request = i.getArgument(0);
            request.setMessageChannel(channel);
            results.add(new Observation(request, TcpIngressConnection.capture(request)));
            return null;
        }).when(listener).processMessage(any());
        var thread = (Thread) ReflectionTestUtils.getField(parser, "mythread");
        parser.processInput();
        Observation first;
        try {
            String body = "MESSAGE sip:server@192.0.2.1 SIP/2.0\r\n"
                    + "Via: SIP/2.0/TCP 192.0.2.2;branch=z9hG4bK-test\r\nFrom: <sip:sender@192.0.2.2>;tag=a\r\n"
                    + "To: <sip:server@192.0.2.1>\r\nCall-ID: a@192.0.2.2\r\nCSeq: 1 MESSAGE\r\n"
                    + "Max-Forwards: 70\r\nContent-Length: 0\r\n\r\n";
            pipe.write(body.getBytes(UTF_8));
            pipe.write(body.replace("1 MESSAGE", "2 MESSAGE").getBytes(UTF_8));
            first = results.poll(5, TimeUnit.SECONDS);
            var second = results.poll(5, TimeUnit.SECONDS);
            assertThat(first).isNotNull();
            assertThat(second).isNotNull();
            assertThat(first.connection()).isNotNull();
            assertThat(first.connection().same(second.connection())).isTrue();
            assertThat(TcpIngressConnection.capture(first.request())).isNull();
        } finally {
            parser.close();
            pipe.close();
            thread.join(5000);
        }
        assertThat(thread.isAlive()).isFalse();
        assertThat(first.connection().open()).isFalse();
    }

    private record Observation(SIPRequest request, TcpIngressConnection connection) {}
}
