package io.github.lunasaw.gb28181.common.history;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Opt-in Sip-Proxy MESSAGE dialect. Never used for Alarm subscriptions, notifications or receipts.
 * A response is complete only after all numbered pages for one source, SN and target have arrived.
 */
public final class AlarmHistory {
    public static final String COMMAND = "AlarmHistory";
    public static final String DIALECT = "sip-proxy-1";
    public static final int MAX_ITEMS = 256;
    public static final int PAGE_SIZE = 2;
    private static final Comparator<Item> ORDER = Comparator.comparing(Item::time).thenComparingLong(Item::eventId);

    private AlarmHistory() {}

    /** Time is UTC. The lower bound is inclusive, the upper bound exclusive. Zero means any method/type. */
    public record Query(String sn, String deviceId, Instant start, Instant end, int minPriority, int maxPriority,
                        String methods, int type) {
        public Query {
            envelope(sn, deviceId);
            instant(start);
            instant(end);
            require(start.isBefore(end) && Duration.between(start, end).compareTo(Duration.ofDays(31)) <= 0);
            require(minPriority >= 1 && minPriority <= maxPriority && maxPriority <= 4);
            require(methods != null && methods.matches("0|[1-7](/[1-7]){0,6}"));
            Set.of(methods.split("/")); // Reject duplicate methods.
            require(type == 0 || methods.length() == 1 && validType(Integer.parseInt(methods), type));
        }

        public boolean matches(String owner, Item item) {
            return (owner.equals(deviceId) || deviceId.equals(item.channelId))
                    && !item.time.isBefore(start) && item.time.isBefore(end)
                    && item.priority >= minPriority && item.priority <= maxPriority
                    && ("0".equals(methods) || methods.indexOf('0' + item.method) >= 0)
                    && (type == 0 || type == item.type);
        }

        /** Filter a local snapshot. Callers must authorize owner, target and retention before answering. */
        public List<Page> pages(String owner, List<Item> source) {
            device(owner);
            var selected = source.stream().filter(i -> matches(owner, i)).limit(MAX_ITEMS + 1L).sorted(ORDER).toList();
            require(selected.size() <= MAX_ITEMS);
            unique(selected);
            var pages = new ArrayList<Page>();
            for (int offset = 0; offset < Math.max(1, selected.size()); offset += PAGE_SIZE) {
                pages.add(new Page(sn, deviceId, selected.size(), pages.size() + 1,
                        selected.subList(offset, Math.min(offset + PAGE_SIZE, selected.size()))));
            }
            return List.copyOf(pages);
        }
    }

    public record Item(long eventId, String channelId, Instant time, int priority, int method, int type, String state) {
        public Item {
            require(eventId > 0 && priority >= 1 && priority <= 4);
            device(channelId);
            instant(time);
            require(method >= 1 && method <= 7 && (type == 0 || validType(method, type)));
            require("active".equals(state) || "cleared".equals(state));
        }
    }

    public record Page(String sn, String deviceId, int total, int number, List<Item> items) {
        public Page {
            envelope(sn, deviceId);
            require(total >= 0 && total <= MAX_ITEMS && number > 0 && number <= pageCount(total));
            require(items != null && items.size() == Math.min(PAGE_SIZE, total - (number - 1) * PAGE_SIZE));
            items = List.copyOf(items);
            unique(items);
            require(items.equals(items.stream().sorted(ORDER).toList()));
        }
    }

    public record Result(Query query, List<Item> items) {
        public Result {
            items = List.copyOf(items);
        }
    }

    /** Accept out-of-order pages, reject conflicting duplicates or rows outside the original query. */
    public static final class Collector {
        private final String owner;
        private final Query query;
        private Page[] pages;
        private int received;

        public Collector(String owner, Query query) {
            device(owner);
            require(query != null);
            this.owner = owner;
            this.query = query;
        }

        /** Returns null for partial or repeated pages. An empty result is a complete, explicit empty page. */
        public synchronized Result accept(Page page) {
            require(query.sn.equals(page.sn) && query.deviceId.equals(page.deviceId));
            for (Item item : page.items) require(query.matches(owner, item));
            if (pages == null) pages = new Page[pageCount(page.total)];
            int index = page.number - 1;
            require(pages.length == pageCount(page.total));
            if (pages[index] != null) {
                require(pages[index].equals(page));
                return null;
            }
            // Validate before insertion. A rejected page must not poison the next retransmission.
            for (Page prior : pages) {
                if (prior == null) continue;
                require(prior.total == page.total);
                for (Item existing : prior.items) {
                    for (Item incoming : page.items) {
                        require(existing.eventId != incoming.eventId);
                        require((prior.number < page.number) == (ORDER.compare(existing, incoming) < 0));
                    }
                }
            }
            pages[index] = page;
            if (++received != pages.length) return null;
            var all = new ArrayList<Item>(page.total);
            for (Page part : pages) all.addAll(part.items);
            require(all.size() == page.total);
            return new Result(query, all);
        }
    }

    private static boolean validType(int method, int type) {
        return type > 0 && switch (method) {
            case 2 -> type <= 5;
            case 5 -> type <= 13;
            case 6 -> type <= 2;
            default -> false;
        };
    }

    private static void unique(List<Item> records) {
        var ids = new HashSet<Long>();
        for (Item item : records) require(ids.add(item.eventId));
    }

    private static int pageCount(int total) {
        return Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private static void envelope(String sn, String id) {
        require(sn != null && sn.matches("[1-9][0-9]{0,9}"));
        device(id);
    }

    private static void device(String value) {
        require(value != null && value.matches("[0-9]{20}"));
    }

    private static void instant(Instant value) {
        require(value != null && value.toString().matches("[0-9]{4}-.*"));
    }

    static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid AlarmHistory data");
    }
}
