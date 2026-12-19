package io.github.lunasaw.gbproxy.server.transmit.cmd;

import io.github.lunasaw.gb28181.common.history.AlarmHistory;
import io.github.lunasaw.sip.common.transmit.event.Event;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** One bounded correlation table per server command sender. Late responses cannot complete a reused SN. */
public final class AlarmHistoryRequests {
    public record Ticket(String callId, CompletionStage<AlarmHistory.Result> result) {}

    private record Key(String deviceId, String sn) {}
    private record Pending(AlarmHistory.Collector collector, CompletableFuture<AlarmHistory.Result> result) {}

    private final Map<Key, Pending> open = new HashMap<>();
    private final Map<Key, Long> recent = new HashMap<>();

    Ticket send(String owner, AlarmHistory.Query query, Function<Event, String> sender) {
        var key = new Key(owner, query.sn());
        var pending = new Pending(new AlarmHistory.Collector(owner, query), new CompletableFuture<>());
        synchronized (this) {
            long now = System.nanoTime();
            recent.values().removeIf(until -> now - until >= 0);
            if (open.size() >= 256 || open.size() + recent.size() >= 4096 || recent.containsKey(key)
                    || open.putIfAbsent(key, pending) != null) {
                throw new IllegalStateException("AlarmHistory busy or duplicate SN");
            }
        }
        pending.result.orTimeout(30, TimeUnit.SECONDS).whenComplete((result, error) -> {
            synchronized (this) {
                open.remove(key, pending);
                recent.put(key, System.nanoTime() + TimeUnit.SECONDS.toNanos(32));
            }
        });
        try {
            String callId = sender.apply(error -> pending.result.completeExceptionally(
                    new IllegalStateException("AlarmHistory transaction failed")));
            if (callId == null || callId.isBlank()) throw new IllegalStateException("AlarmHistory query not sent");
            return new Ticket(callId, pending.result.minimalCompletionStage());
        } catch (RuntimeException failure) {
            pending.result.completeExceptionally(failure);
            throw failure;
        }
    }

    AlarmHistory.Result receive(String owner, AlarmHistory.Page page) {
        Pending pending;
        synchronized (this) {
            pending = open.get(new Key(owner, page.sn()));
        }
        if (pending == null || pending.result.isDone()) throw new IllegalStateException("Unsolicited AlarmHistory");
        AlarmHistory.Result result = pending.collector.accept(page);
        if (result != null && !pending.result.complete(result)) throw new IllegalStateException("Expired AlarmHistory");
        return result;
    }
}
