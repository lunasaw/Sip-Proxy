package io.github.lunasaw.gbproxy.server.transmit.cmd;

import io.github.lunasaw.gb28181.common.history.AlarmHistory;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlarmHistoryRequestsTest {
    private static final String OWNER = "34020000001320000007";
    private static final String OTHER = "34020000001320000008";
    private static final Instant TIME = Instant.parse("2026-01-11T10:11:12Z");
    private static final AlarmHistory.Query QUERY = new AlarmHistory.Query("701", OWNER, TIME, TIME.plusSeconds(1), 1, 4, "0", 0);

    @Test
    void completionRequiresOriginalDeviceAndAllPages() {
        var table = new AlarmHistoryRequests();
        var ticket = table.send(OWNER, QUERY, callback -> "call");
        var result = ticket.result().toCompletableFuture();
        var pages = QUERY.pages(OWNER, List.of(new AlarmHistory.Item(1, OWNER, TIME, 1, 5, 2, "active"),
                new AlarmHistory.Item(2, OWNER, TIME, 1, 5, 2, "cleared"),
                new AlarmHistory.Item(3, OWNER, TIME, 1, 2, 1, "active")));
        assertThatThrownBy(() -> table.receive(OTHER, pages.get(0))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> table.send(OWNER, QUERY, callback -> "dup")).isInstanceOf(IllegalStateException.class);
        assertThat(table.receive(OWNER, pages.get(0))).isNull();
        assertThat(result).isNotDone();
        assertThat(table.receive(OWNER, pages.get(1)).items()).hasSize(3);
        assertThat(result).isCompleted();
        assertThatThrownBy(() -> table.receive(OWNER, pages.get(1))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> table.send(OWNER, QUERY, callback -> "reused")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void transactionRejectionCannotProduceAnEmptyHistory() {
        var table = new AlarmHistoryRequests();
        var ticket = table.send(OWNER, QUERY, callback -> {
            callback.response(null);
            return "rejected";
        });
        assertThat(ticket.result().toCompletableFuture()).isCompletedExceptionally();
        assertThatThrownBy(() -> table.receive(OWNER, QUERY.pages(OWNER, List.of()).get(0)))
                .isInstanceOf(IllegalStateException.class);
    }
}
