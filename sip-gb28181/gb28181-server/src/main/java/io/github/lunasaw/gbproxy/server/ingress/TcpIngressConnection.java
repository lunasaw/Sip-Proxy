package io.github.lunasaw.gbproxy.server.ingress;

import gov.nist.javax.sip.message.SIPRequest;
import gov.nist.javax.sip.parser.PipelinedMsgParser;
import gov.nist.javax.sip.stack.ConnectionOrientedMessageChannel;
import gov.nist.javax.sip.stack.TCPMessageChannel;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.Socket;

/**
 * JAIN-SIP RI 1.3.0-91 OIO only. A TCPMessageChannel can replace its socket during send.
 * Its current parser owns a dedicated thread for the direct, reentrant receive path. Both
 * identities are needed to reject packets still draining from a previous parser. Neither a
 * Via address, a transaction nor a channel key proves connection identity.
 *
 * The RI does not expose this tuple as public API. Keep the version-specific access here
 * and disable proof if its internals or threading model differ.
 */
final class TcpIngressConnection {
    private static final Field SOCKET = field(ConnectionOrientedMessageChannel.class, "mySock");
    private static final Field PARSER = field(ConnectionOrientedMessageChannel.class, "myParser");
    private static final Field THREAD = field(PipelinedMsgParser.class, "mythread");

    private final WeakReference<TCPMessageChannel> channel;
    private final WeakReference<Socket> socket;
    private final WeakReference<PipelinedMsgParser> parser;

    private TcpIngressConnection(TCPMessageChannel channel, Socket socket, PipelinedMsgParser parser) {
        this.channel = new WeakReference<>(channel);
        this.socket = new WeakReference<>(socket);
        this.parser = new WeakReference<>(parser);
    }

    /** Physical source only. A conflicting Via may rule out trust but cannot hide socket reuse. */
    static TcpIngressConnection capture(SIPRequest request) {
        Object source = request.getMessageChannel();
        if (source == null || source.getClass() != TCPMessageChannel.class) {
            return null;
        }
        if (!(read(SOCKET, source) instanceof Socket socket)
                || !(read(PARSER, source) instanceof PipelinedMsgParser parser)
                || read(THREAD, parser) != Thread.currentThread()) {
            return null;
        }
        var captured = new TcpIngressConnection((TCPMessageChannel) source, socket, parser);
        return captured.open() ? captured : null;
    }

    boolean same(TcpIngressConnection other) {
        return other != null && channel.get() == other.channel.get() && socket.get() == other.socket.get()
                && parser.get() == other.parser.get() && open();
    }

    Socket identity() {
        return socket.get();
    }

    boolean open() {
        TCPMessageChannel source = channel.get();
        Socket connection = socket.get();
        PipelinedMsgParser current = parser.get();
        return source != null && connection != null && current != null
                && connection.isConnected() && !connection.isClosed() && !connection.isInputShutdown()
                && read(SOCKET, source) == connection && read(PARSER, source) == current
                && read(THREAD, current) instanceof Thread thread && thread.isAlive();
    }

    private static Field field(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            return field.trySetAccessible() ? field : null;
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    private static Object read(Field field, Object instance) {
        try {
            return field == null ? null : field.get(instance);
        } catch (IllegalAccessException | RuntimeException unavailable) {
            return null;
        }
    }
}
