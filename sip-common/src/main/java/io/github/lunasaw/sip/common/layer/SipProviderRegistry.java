package io.github.lunasaw.sip.common.layer;

import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.sip.ListeningPoint;
import javax.sip.ObjectInUseException;
import javax.sip.SipListener;
import javax.sip.SipStack;

import gov.nist.javax.sip.SipProviderImpl;
import lombok.extern.slf4j.Slf4j;

/** One transport. Publish a new per-address snapshot only when a listener changes. */
@Slf4j
final class SipProviderRegistry {
    private static final String ANY = "0.0.0.0";

    private static final class Binding {
        final SipProviderImpl provider;
        final SipListener listener;

        Binding(SipProviderImpl provider, SipListener listener) {
            this.provider = provider;
            this.listener = listener;
        }

        void detach(boolean sharedStack) {
            if (listener != null) {
                try {
                    provider.removeSipListener(listener);
                } catch (Exception ex) {
                    log.debug("移除 SIP 监听器失败", ex);
                }
            }
            try {
                SipStack stack = provider.getSipStack();
                ListeningPoint point = provider.getListeningPoint();
                if (sharedStack) {
                    // RI 删除最后一个 provider 会自动停栈，最后一个端口留给 SipLayer 统一停栈。
                    try {
                        provider.removeListeningPoint(point);
                    } catch (ObjectInUseException busy) {
                        // 有待处理消息时由 deleteSipProvider 关闭仍关联的传输端。
                        log.debug("SIP 监听点正在使用", busy);
                    }
                    stack.deleteSipProvider(provider);
                }
                deleteListeningPoint(stack, point);
            } catch (ObjectInUseException | RuntimeException ex) {
                log.warn("释放 SIP 监听点失败", ex);
            }
        }

        private static void deleteListeningPoint(SipStack stack, ListeningPoint point) throws ObjectInUseException {
            try {
                stack.deleteListeningPoint(point);
            } catch (ConcurrentModificationException | NullPointerException startupRace) {
                // RI 1.3.0-91 先移除处理器并关闭 socket，随后遍历异步初始化的 UDP 通道列表。
                // 立即关闭时列表可能为空引用或仍在追加，此时再删一次只清除残留的监听点登记。
                if (!ListeningPoint.UDP.equalsIgnoreCase(point.getTransport())) {
                    throw startupRace;
                }
                log.debug("补清理启动期间关闭的 UDP 监听点", startupRace);
                stack.deleteListeningPoint(point);
            }
        }
    }

    private final Map<String, Map<Integer, Binding>> byAddress = new ConcurrentHashMap<>();

    void add(String ip, int port, SipProviderImpl provider, SipListener listener) {
        byAddress.compute(ip, (key, current) -> {
            // IP-only callers historically used the last provider added on this address.
            Map<Integer, Binding> next = new LinkedHashMap<>();
            next.put(port, new Binding(provider, listener));
            if (current != null) current.forEach(next::putIfAbsent);
            return next;
        });
    }

    SipProviderImpl find(String ip, int port) {
        Map<Integer, Binding> exact = ip == null || ip.isEmpty() ? null : byAddress.get(ip);
        Map<Integer, Binding> wildcard = byAddress.get(ANY);
        if (port > 0) {
            Binding match = exact == null ? null : exact.get(port);
            if (match == null && wildcard != null) match = wildcard.get(port);
            if (match != null) return match.provider;
        }
        // A translated public Via port need not be a local socket. Preserve IP-only selection.
        if (ip == null || ip.isEmpty() || (ANY.equals(ip) && exact == null)) return first();
        return latest(exact == null ? wildcard : exact);
    }

    String boundAddress(SipProviderImpl provider, int port) {
        for (var row : byAddress.entrySet()) {
            Binding point = row.getValue().get(port);
            if (point != null && point.provider == provider) return row.getKey();
        }
        return null;
    }

    SipProviderImpl first() {
        return byAddress.values().stream().findFirst().map(SipProviderRegistry::latest).orElse(null);
    }

    private static SipProviderImpl latest(Map<Integer, Binding> entries) {
        return entries == null ? null : entries.values().iterator().next().provider;
    }

    Map<String, SipProviderImpl> snapshot() {
        Map<String, SipProviderImpl> result = new HashMap<>();
        byAddress.forEach((ip, entries) -> result.put(ip, latest(entries)));
        return result;
    }

    boolean contains(String ip) {
        return byAddress.containsKey(ip);
    }

    void remove(String ip, int port, boolean sharedStack) {
        byAddress.computeIfPresent(ip, (key, current) -> {
            if (!current.containsKey(port)) return current;
            Map<Integer, Binding> next = new LinkedHashMap<>(current);
            next.remove(port).detach(sharedStack);
            return next.isEmpty() ? null : next;
        });
    }
}
