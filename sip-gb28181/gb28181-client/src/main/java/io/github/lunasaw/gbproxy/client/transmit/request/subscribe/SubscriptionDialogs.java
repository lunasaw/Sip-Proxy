package io.github.lunasaw.gbproxy.client.transmit.request.subscribe;

import gov.nist.javax.sip.header.HeaderFactoryImpl;
import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gb28181.common.entity.xml.XmlBean;
import io.github.lunasaw.gbproxy.client.transmit.response.notify.NotifyResponseProcessor.Notification;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.transmit.ResponseCmd;
import io.github.lunasaw.sip.common.transmit.SipMessageTransmitter;
import io.github.lunasaw.sip.common.transmit.request.NotifyRequestBuilder;
import io.github.lunasaw.sip.common.utils.SipRequestUtils;
import java.nio.charset.Charset;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.sip.RequestEvent;
import javax.sip.address.Address;
import javax.sip.header.*;
import javax.sip.message.Request;
import javax.sip.message.Response;
import lombok.extern.slf4j.Slf4j;

/** 按本端、订阅方与命令区分会话。仅保留对话标识，不保存设备口令、整包或连接。 */
@Slf4j
public final class SubscriptionDialogs {
    /** 恢复续订所需的最小字段，不含 SIP 报文、认证信息或媒体信息。 */
    public record Checkpoint(String local, String peer, String command, String serial, String call,
                             String localTag, String peerTag, String event, String eventId, String host,
                             String transport, long localSequence, long peerSequence) {}

    /** 持久化由接入应用按自身的订阅有效期、状态及租户边界实现。 */
    public interface Storage {
        /** 只返回未过期的有效订阅。 */
        Checkpoint active(String peer, String command);

        /** 只更新当前订阅，无匹配时不重建。 */
        void save(Checkpoint checkpoint);
    }

    private record Key(String local, String peer, String command) {}
    private record Entry(String call, String localTag, String peerTag, Address local, Address peer,
                         EventHeader event, String serial, long expiresAt, AtomicLong sequence,
                         String host, String transport, Key key, long peerSequence, Storage storage) {
        void checkpoint() {
            if (storage == null) return;
            try {
                storage.save(new Checkpoint(key.local(), key.peer(), key.command(), serial, call, localTag, peerTag,
                    event.getEventType(), event.getEventId(), host, transport, sequence.get(), peerSequence));
            } catch (RuntimeException failure) {
                log.warn("订阅状态未持久化: type={}", failure.getClass().getSimpleName());
            }
        }

        boolean live() {
            return expiresAt - System.nanoTime() > 0;
        }
    }

    private static final ConcurrentHashMap<Key, Entry> DIALOGS = new ConcurrentHashMap<>();

    private SubscriptionDialogs() {}

    static boolean accept(RequestEvent incoming, DeviceSession session, String command, String serial) {
        return accept(incoming, session, command, serial, null);
    }

    static boolean accept(RequestEvent incoming, DeviceSession session, String command, String serial, Storage storage) {
        var sip = (SIPRequest) incoming.getRequest();
        var from = session.getFromDevice();
        var to = session.getToDevice();
        var event = (EventHeader) sip.getHeader(EventHeader.NAME);
        if (from == null || to == null || event == null || sip.getExpires() == null || sip.getCallId() == null
            || sip.getFrom() == null || sip.getFrom().getTag() == null || sip.getTo() == null
            || serial == null || serial.isBlank() || !session.getSipId().equals(to.getUserId())) {
            ResponseCmd.sendResponse(Response.BAD_REQUEST, incoming);
            return false;
        }
        var key = new Key(from.getUserId(), session.getSipId(), command);
        var old = DIALOGS.get(key);
        String call = sip.getCallId().getCallId();
        String remote = sip.getFrom().getTag();
        String tag = sip.getTo().getTag();
        int seconds = sip.getExpires().getExpires();
        long peerSequence = sip.getCSeq().getSeqNumber();
        // 仅在上层已经验证平台、路由和身份后，对有 To tag 的续订尝试恢复。
        // 未经证实的旧 Call-ID 或单独一个旧 tag 均不足以重建订阅。
        Checkpoint restored = null;
        if (tag != null && old == null && storage != null) {
            try {
                var prior = storage.active(key.peer(), command);
                if (prior != null && key.local().equals(prior.local()) && key.peer().equals(prior.peer())
                    && command.equals(prior.command()) && call.equals(prior.call()) && remote.equals(prior.peerTag())
                    && tag.equals(prior.localTag()) && event.getEventType().equalsIgnoreCase(prior.event())
                    && Objects.equals(event.getEventId(), prior.eventId()) && peerSequence > prior.peerSequence()
                    && Objects.equals(to.getHostAddress(), prior.host())
                    && matchesTransport(sip, to, prior.transport(), prior.peerSequence())
                    && prior.localSequence() >= 0 && prior.localSequence() < Integer.MAX_VALUE) {
                    restored = prior;
                    log.info("恢复已核实的订阅会话: command={}", command);
                }
            } catch (RuntimeException failure) {
                log.warn("无法恢复订阅会话: type={}", failure.getClass().getSimpleName());
            }
        }
        boolean same = old != null && old.live() && call.equals(old.call()) && remote.equals(old.peerTag())
            && Objects.equals(to.getHostAddress(), old.host())
            && matchesTransport(sip, to, old.transport(), old.peerSequence())
            && event.getEventType().equalsIgnoreCase(old.event().getEventType())
            && Objects.equals(event.getEventId(), old.event().getEventId());
        if (restored == null && ((tag != null && (!same || !tag.equals(old.localTag()))) || (seconds == 0 && !same))) {
            ResponseCmd.sendResponse(Response.CALL_OR_TRANSACTION_DOES_NOT_EXIST, incoming);
            return false;
        }
        if (same && peerSequence < old.peerSequence()) {
            ResponseCmd.sendResponse(Response.SERVER_INTERNAL_ERROR, incoming);
            return false;
        }
        String localTag = same ? old.localTag() : restored != null ? restored.localTag() : SipRequestUtils.getNewFromTag();
        var sequence = same ? old.sequence() : new AtomicLong(restored == null ? 0 : restored.localSequence());
        var current = new Entry(call, localTag, remote, (Address) sip.getTo().getAddress().clone(),
            (Address) sip.getFrom().getAddress().clone(), (EventHeader) event.clone(), serial,
            System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds), sequence,
            to.getHostAddress(), to.getTransport(), key, peerSequence, storage);
        ResponseCmd.response(Response.OK).requestEvent(incoming).toTag(localTag)
            .header(SipRequestUtils.createExpiresHeader(seconds))
            .header(SipRequestUtils.createContactHeader(from.getUserId(), from.getHostAddress())).send();
        if (seconds == 0) {
            if (old != null && !DIALOGS.remove(key, old)) return false;
            transmit(current, from, to, command, null, true);
        } else {
            DIALOGS.put(key, current);
        }
        return true;
    }

    // RFC 3261 §12 由 Call-ID 和双方 tag 标识对话。上层先核实注册关系和资源归属。
    // 仅限同一地址上已配置的新传输发来的、严格递增的对话内续订，禁止旧 NOTIFY 自行迁移。
    private static boolean matchesTransport(SIPRequest request, ToDevice to, String previous, long last) {
        String transport = to.getTransport();
        if (Objects.equals(previous, transport)) return true;
        boolean udp = "UDP".equalsIgnoreCase(transport) && "TCP".equalsIgnoreCase(previous);
        boolean tcp = "TCP".equalsIgnoreCase(transport) && "UDP".equalsIgnoreCase(previous);
        if ((!udp && !tcp) || request.getTo().getTag() == null || request.getCSeq().getSeqNumber() <= last
            || !(request.getMessageChannel() instanceof gov.nist.javax.sip.stack.MessageChannel channel)
            || !transport.equalsIgnoreCase(channel.getTransport())
            || !(request.getHeader(ViaHeader.NAME) instanceof ViaHeader via)
            || !transport.equalsIgnoreCase(via.getTransport())) return false;
        var address = udp ? request.getPeerPacketSourceAddress() : request.getRemoteAddress();
        return address != null && address.getHostAddress().equals(to.getIp())
            && (!udp || Objects.equals(request.getPeerPacketSourcePort(), to.getPort()));
    }

    /**
     * 发送指定上级当前订阅的通知。不向过期、已替换的订阅或新地址回退发送 MESSAGE。
     * @param from 注册使用的本端身份
     * @param to 已验证的订阅平台
     * @param command 订阅命令名
     * @param serial 订阅请求序列号
     * @param body 通知正文，空表示仅确认订阅状态
     * @return 发送所用 Call-ID，找不到有效订阅时返回 null
     */
    public static String notify(FromDevice from, ToDevice to, String command, String serial, XmlBean body) {
        var key = new Key(from.getUserId(), to.getUserId(), command);
        var entry = DIALOGS.get(key);
        if (entry == null) return null;
        if (!entry.live()) {
            DIALOGS.remove(key, entry);
            return null;
        }
        if (!Objects.equals(serial, entry.serial()) || !Objects.equals(to.getHostAddress(), entry.host())
            || !Objects.equals(to.getTransport(), entry.transport())) return null;
        return transmit(entry, from, to, command, body, false);
    }

    private static String transmit(Entry dialog, FromDevice from, ToDevice to, String command, XmlBean body, boolean terminated) {
        try {
            String encoding = to.getCharset() == null ? "UTF-8" : to.getCharset();
            if (body != null) body.setCharset(encoding);
            String xml = body == null ? "" : body.toString();
            Request request = new NotifyRequestBuilder().buildNotifyRequest(from, to, xml, null, dialog.call());
            var headers = new HeaderFactoryImpl();
            request.setHeader(headers.createFromHeader(dialog.local(), dialog.localTag()));
            request.setHeader(headers.createToHeader(dialog.peer(), dialog.peerTag()));
            request.setHeader((Header) dialog.event().clone());
            SubscriptionStateHeader state = headers.createSubscriptionStateHeader(terminated ? "terminated" : "active");
            if (terminated) state.setReasonCode("timeout");
            else state.setExpires((int) Math.max(1, TimeUnit.NANOSECONDS.toSeconds(dialog.expiresAt() - System.nanoTime())));
            request.setHeader(state);
            if (body == null) {
                request.removeContent();
                request.removeHeader(ContentTypeHeader.NAME);
            } else {
                request.setContent(xml.getBytes(Charset.forName(encoding)),
                    headers.createContentTypeHeader("Application", "MANSCDP+xml"));
            }
            synchronized (dialog.sequence()) {
                if (!terminated && (DIALOGS.get(dialog.key()) != dialog || !dialog.live())) return null;
                request.setHeader(headers.createCSeqHeader(dialog.sequence().incrementAndGet(), Request.NOTIFY));
                // 在提交事务前保留已接受的续订和本次序号，即使首个 NOTIFY 发送失败，重启也不能回退 CSeq。
                if (!terminated) dialog.checkpoint();
                SipMessageTransmitter.transmitStateful(from.getIp(), request, new Notification(command, body != null));
            }
            return dialog.call();
        } catch (Exception failure) {
            Throwable cause = failure;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            var stack = cause.getStackTrace();
            log.warn("订阅通知发送失败: type={}, cause={}, at={}", failure.getClass().getSimpleName(),
                cause.getClass().getSimpleName(), stack.length == 0 ? "-" : stack[0]);
            return null;
        }
    }

    /** 删除已失效的内存记录。 */
    public static void removeExpired() {
        DIALOGS.entrySet().removeIf(entry -> !entry.getValue().live());
    }

    static void clear() { DIALOGS.clear(); }
}
