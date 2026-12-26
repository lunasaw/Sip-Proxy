package io.github.lunasaw.sip.common.conf.msg;

import gov.nist.javax.sip.message.SIPMessage;
import gov.nist.javax.sip.message.SIPRequest;
import gov.nist.javax.sip.stack.ConnectionOrientedMessageChannel;
import gov.nist.javax.sip.stack.TCPMessageChannel;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.function.IntFunction;

/**
 * Bridge the RI OIO socket reader and its separate Pipeline parser without changing the wire.
 * The reader fixes evidence before returning a block to Pipeline.write. The RI still parses
 * all headers and determines the body length. Every frame, including responses, consumes its
 * own bytes. No headers, credentials or message content are put in the opaque read evidence.
 */
public final class TcpInboundStream extends FilterInputStream {
    @FunctionalInterface
    public interface Observer {
        /** Take an immutable snapshot now. The supplied index is the first byte of a frame within this read. */
        IntFunction<?> atRead(Socket source, int byteCount);
    }

    // The pinned RI allocates a fresh 4096-byte buffer per read. Keep only a bounded set
    // of references while it queues those same buffers. Loss of alignment is terminal.
    private static final int MAX_BLOCKS = 256;
    private static final Field INPUT = inputField();
    private final ArrayDeque<Block> blocks = new ArrayDeque<>();
    private final Socket owner;
    private final Observer observer;
    private volatile boolean unavailable;
    private int remainingBody;
    private WeakReference<SIPRequest> parsed;
    private Object evidence;

    public TcpInboundStream(InputStream source, Socket owner, Observer observer) {
        super(source);
        this.owner = owner;
        this.observer = observer;
    }

    @Override
    public int read(byte[] bytes, int offset, int len) throws IOException {
        int count = in.read(bytes, offset, len);
        if (count > 0 && !unavailable) {
            try {
                track(bytes, offset, count, observer.atRead(owner, count));
            } catch (RuntimeException failure) {
                discard();
            }
        }
        return count;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public long skip(long amount) throws IOException {
        discard();
        return in.skip(amount);
    }

    @Override
    public void close() throws IOException {
        discard();
        super.close();
    }

    private synchronized void track(byte[] bytes, int offset, int count, IntFunction<?> snapshot) {
        if (unavailable) {
            return;
        }
        int skipped = Math.min(remainingBody, count);
        remainingBody -= skipped;
        if (count == skipped) {
            return;
        }
        if (snapshot == null || blocks.size() >= MAX_BLOCKS || bytes.length > 4096) {
            discard();
            return;
        }
        blocks.addLast(new Block(bytes, offset, count, skipped, snapshot));
    }

    static TcpInboundStream from(Object listener) {
        if (INPUT == null || listener == null || listener.getClass() != TCPMessageChannel.class) {
            return null;
        }
        try {
            Object input = INPUT.get(listener);
            return input instanceof TcpInboundStream ? (TcpInboundStream) input : null;
        } catch (IllegalAccessException | RuntimeException unsupported) {
            return null;
        }
    }

    private static Field inputField() {
        try {
            Field field = ConnectionOrientedMessageChannel.class.getDeclaredField("myClientInputStream");
            return field.trySetAccessible() ? field : null;
        } catch (ReflectiveOperationException | RuntimeException unsupported) {
            return null;
        }
    }

    /** Bind only the parser-created instance. Transactions that bypass the listener cannot shift the next frame. */
    synchronized void onParsed(byte[] header, SIPMessage message) {
        parsed = null;
        evidence = null;
        if (unavailable) {
            return;
        }
        try {
            if (message == null || message.getContentLength() == null || remainingBody != 0) {
                discard();
                return;
            }
            // The RI consumes leading CRLF keepalives without calling the SIP parser.
            while (head() == '\r') {
                expect('\r');
                expect('\n');
            }
            Block first = blocks.getFirst();
            Object stamp = first.snapshot.apply(first.position - first.offset);
            matchHeader(header);
            remainingBody = message.getContentLength().getContentLength();
            if (remainingBody < 0) {
                discard();
                return;
            }
            while (remainingBody > 0 && !blocks.isEmpty()) {
                Block block = blocks.getFirst();
                int skip = Math.min(remainingBody, block.end - block.position);
                remainingBody -= skip;
                advance(block, skip);
            }
            if (message instanceof SIPRequest) {
                parsed = new WeakReference<>((SIPRequest) message);
                evidence = stamp;
            }
        } catch (RuntimeException misaligned) {
            discard();
        }
    }

    // PipelinedMsgParser 1.3.0-91 replaces each non-empty CRLF by LF and
    // appends the terminating empty CRLF twice. Accept only that exact shape.
    private void matchHeader(byte[] header) {
        int end = header.length - 4;
        if (end <= 0 || header[end - 1] != '\n' || header[end] != '\r' || header[end + 1] != '\n'
                || header[end + 2] != '\r' || header[end + 3] != '\n') {
            throw new IllegalArgumentException();
        }
        for (int i = 0; i < end; i++) {
            if (header[i] == '\n') {
                expect('\r');
            }
            expect(header[i]);
        }
        expect('\r');
        expect('\n');
    }

    private byte head() {
        Block block = blocks.getFirst();
        return block.bytes[block.position];
    }

    private void expect(int expected) {
        if (head() != expected) {
            throw new IllegalArgumentException();
        }
        advance(blocks.getFirst(), 1);
    }

    private void advance(Block block, int count) {
        block.position += count;
        if (block.position == block.end) {
            blocks.removeFirst();
        }
    }

    /** Claim once, on the same socket, registry and original request. No address-based fallback. */
    public static Object take(SIPRequest request, Socket socket, Observer observer) {
        TcpInboundStream input = from(request.getMessageChannel());
        if (input == null || input.owner != socket || input.observer != observer) {
            return null;
        }
        synchronized (input) {
            if (input.parsed == null || input.parsed.get() != request) {
                return null;
            }
            Object result = input.evidence;
            input.parsed = null;
            input.evidence = null;
            return result;
        }
    }

    synchronized void discard() {
        unavailable = true;
        blocks.clear();
        parsed = null;
        evidence = null;
    }

    private static final class Block {
        private final byte[] bytes;
        private final int offset;
        private final int end;
        private final IntFunction<?> snapshot;
        private int position;

        private Block(byte[] bytes, int offset, int count, int skipped, IntFunction<?> snapshot) {
            this.bytes = bytes;
            this.offset = offset;
            this.position = offset + skipped;
            this.end = offset + count;
            this.snapshot = snapshot;
        }
    }
}
