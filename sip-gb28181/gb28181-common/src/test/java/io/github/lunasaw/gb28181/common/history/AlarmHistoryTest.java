package io.github.lunasaw.gb28181.common.history;

import io.github.lunasaw.gb28181.common.history.AlarmHistory.Collector;
import io.github.lunasaw.gb28181.common.history.AlarmHistory.Item;
import io.github.lunasaw.gb28181.common.history.AlarmHistory.Page;
import io.github.lunasaw.gb28181.common.history.AlarmHistory.Query;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static io.github.lunasaw.gb28181.common.history.AlarmHistoryXml.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlarmHistoryTest {
    private static final String OWNER = "34020000001320000007";
    private static final String CHANNEL = "34020000001310000007";
    private static final Instant START = Instant.parse("2026-12-19T00:00:00Z");
    private static final Query QUERY = new Query("701", CHANNEL, START, START.plusSeconds(90), 1, 3, "5", 2);

    private static Item row(long id) {
        return new Item(id, CHANNEL, START.plusNanos(id - 1), 1, 5, 2, id % 2 == 1 ? "active" : "cleared");
    }

    @Test
    void explicitEmptyWindowIsDistinctFromUnavailable() {
        String xml = write(QUERY);
        assertThat(readQuery(xml)).isEqualTo(QUERY);
        var pages = answer(xml, OWNER, List.of(), null);
        assertThat(pages).hasSize(1);
        assertThat(pages.get(0)).contains("<AlarmList Num=\"0\"></AlarmList>").doesNotContain("Notify");
        assertThat(new Collector(OWNER, QUERY).accept(readPage(pages.get(0))).items()).isEmpty();
        assertThatThrownBy(() -> answer(xml, OWNER, List.of(), START)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void channelMethodTypePriorityAndHalfOpenWindow() {
        var samples = List.of(
                row(2), row(1),
                new Item(3, CHANNEL, START.minusNanos(1), 1, 5, 2, "active"),
                new Item(4, CHANNEL, QUERY.end(), 1, 5, 2, "active"),
                new Item(5, OWNER, START, 1, 5, 2, "active"),
                new Item(6, CHANNEL, START, 4, 5, 2, "active"),
                new Item(7, CHANNEL, START, 1, 5, 13, "active"),
                new Item(8, CHANNEL, START, 1, 2, 2, "active"));
        assertThat(QUERY.pages(OWNER, samples).get(0).items()).containsExactly(row(1), row(2));
        var all = new Query("702", OWNER, START, QUERY.end(), 1, 4, "2/5", 0);
        assertThat(all.pages(OWNER, samples).get(0).total()).isEqualTo(6);
    }

    @Test
    void outOfOrderPagesAcceptExactDuplicateAndRejectConflictsWithoutLosingProgress() {
        var expected = List.of(row(1), row(2), row(3));
        var pages = QUERY.pages(OWNER, expected);
        var collector = new Collector(OWNER, QUERY);
        assertThat(collector.accept(readPage(write(pages.get(1))))).isNull();
        assertThat(collector.accept(pages.get(1))).isNull();
        assertThatThrownBy(() -> collector.accept(new Page("701", CHANNEL, 3, 2, List.of(row(4)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> collector.accept(new Page("701", CHANNEL, 3, 1, List.of(row(1), row(3)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(collector.accept(readPage(write(pages.get(0)))).items()).isEqualTo(expected);
    }

    @Test
    void malformedWrongDialectBoundsAndOverLimitFailClosed() {
        String query = write(QUERY);
        for (String value : List.of(query.replace("sip-proxy-1", "unknown"), query.replace("AlarmHistory", "Alarm"),
                query.replace("701", "0"), query.replace("701", "701</SN><SN>701"),
                query.replace(QUERY.end().toString(), START.toString()), query.replace("5</AlarmMethod>", "5/5</AlarmMethod>"),
                query.replace("Z</StartAlarmTime>", "</StartAlarmTime>"), "<!DOCTYPE Query>" + query)) {
            assertThatThrownBy(() -> readQuery(value)).isInstanceOf(IllegalArgumentException.class);
        }
        var page = write(QUERY.pages(OWNER, List.of(row(1))).get(0));
        for (String value : List.of(page.replace("Num=\"1\"", "Num=\"0\""), page.replace("active", "unknown"),
                page.replace("<Page>1", "<Page>2"), page.replace("<SumNum>1", "<SumNum>2"))) {
            assertThatThrownBy(() -> readPage(value)).isInstanceOf(IllegalArgumentException.class);
        }
        var rows = IntStream.rangeClosed(1, 257).mapToObj(AlarmHistoryTest::row).toList();
        assertThatThrownBy(() -> QUERY.pages(OWNER, rows)).isInstanceOf(IllegalArgumentException.class);
    }
}
