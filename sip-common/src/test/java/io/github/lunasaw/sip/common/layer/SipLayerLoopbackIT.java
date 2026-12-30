package io.github.lunasaw.sip.common.layer;

import io.github.lunasaw.sip.common.transmit.AbstractSipListener;
import io.github.lunasaw.sip.common.transmit.CustomerSipListener;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.io.IOException;
import java.net.BindException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.Iterator;

import javax.sip.SipStack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Explicit loopback check (-Dtest=SipLayerLoopbackIT), outside the default offline unit suite. */
class SipLayerLoopbackIT {
    private static final String IP = "127.0.0.1";

    @Test
    void closingIdleOrRetiredContextsLeavesTheCurrentOwnerListening() throws IOException {
        int port = freePort();
        try (var old = new AnnotationConfigApplicationContext(SipLayer.class);
             var current = new AnnotationConfigApplicationContext(SipLayer.class)) {
            SipLayer first = old.getBean(SipLayer.class);
            first.addListeningPoint(IP, port, CustomerSipListener.getInstance(), false);
            SipStack stack = SipLayer.getUdpSipProvider().getSipStack();
            new AnnotationConfigApplicationContext(SipLayer.class).close();
            assertListening(first, port);
            first.clearAllListeningPoints();
            first.clearAllListeningPoints();
            assertReleased(port);
            assertEndpoints(stack, 0);

            SipLayer next = current.getBean(SipLayer.class);
            next.addListeningPoint(IP, port, CustomerSipListener.getInstance(), false);
            old.close();
            assertListening(next, port);
        }
        assertReleased(port);
    }

    @Test
    void sharedStackReleasesOnlyTheRequestedPortAndAllowsRebinding() throws IOException {
        int port = freePort();
        try (var first = new AnnotationConfigApplicationContext(SipLayer.class);
             var second = new AnnotationConfigApplicationContext(SipLayer.class)) {
            SipLayer owner = first.getBean(SipLayer.class);
            SipLayer sibling = second.getBean(SipLayer.class);
            var listener = CustomerSipListener.getInstance();
            owner.addListeningPoint(IP, port, listener, false);
            SipStack stack = SipLayer.getUdpSipProvider().getSipStack();
            int other = freePort();
            sibling.addListeningPoint(IP, other, new AbstractSipListener() {}, true);
            assertThat(sibling.hasActiveListeningPoint(IP, other)).isFalse();
            assertReleased(other);
            sibling.addListeningPoint(IP, other, listener, true);
            assertThat(sibling.hasActiveListeningPoint(IP, other)).isTrue();
            sibling.removeListeningPoint(IP, other);
            assertReleased(other);
            assertEndpoints(stack, 1);
            sibling.addListeningPoint(IP, other, listener, true);
            assertListening(sibling, other);
            assertThat(SipLayer.getTcpSipProvider(IP, other).getSipStack()).isSameAs(stack);
            assertEndpoints(stack, 2);
            second.close();
            assertReleased(other);
            assertEndpoints(stack, 1);
            assertListening(owner, port);
        }
        assertReleased(port);
    }

    private static void assertEndpoints(SipStack stack, int count) {
        assertThat((Iterator<?>)stack.getSipProviders()).toIterable().hasSize(2 * count);
        assertThat((Iterator<?>)stack.getListeningPoints()).toIterable().hasSize(2 * count);
    }

    private static int freePort() throws IOException {
        for (int attempt = 0; attempt < 10; attempt++) {
            try (ServerSocket tcp = new ServerSocket()) {
                tcp.bind(new InetSocketAddress(IP, 0));
                int port = tcp.getLocalPort();
                try (DatagramSocket udp = new DatagramSocket(new InetSocketAddress(IP, port))) {
                    return port;
                } catch (BindException occupied) {
                    // A TCP ephemeral port may already be in use by UDP.
                }
            }
        }
        throw new IOException("No free TCP/UDP loopback port");
    }

    private static void assertListening(SipLayer layer, int port) throws IOException {
        assertThat(layer.hasActiveListeningPoint(IP, port)).isTrue();
        assertThat(SipLayer.isShuttingDown()).isFalse();
        var address = new InetSocketAddress(IP, port);
        try (ServerSocket tcp = new ServerSocket(); DatagramSocket udp = new DatagramSocket(null)) {
            assertThrows(BindException.class, () -> tcp.bind(address));
            assertThrows(BindException.class, () -> udp.bind(address));
        }
    }

    private static void assertReleased(int port) throws IOException {
        var address = new InetSocketAddress(IP, port);
        try (ServerSocket tcp = new ServerSocket(); DatagramSocket udp = new DatagramSocket(null)) {
            tcp.bind(address);
            udp.bind(address);
        }
    }
}
