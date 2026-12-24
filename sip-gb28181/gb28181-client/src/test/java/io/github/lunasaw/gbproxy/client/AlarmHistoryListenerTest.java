package io.github.lunasaw.gbproxy.client;

import io.github.lunasaw.gb28181.common.history.AlarmHistory;
import io.github.lunasaw.gbproxy.client.api.QueryListener;
import io.github.lunasaw.gbproxy.client.eventbus.internal.ClientListenerAdapter;
import io.github.lunasaw.gbproxy.client.transmit.request.message.handler.query.AlarmHistoryQueryMessageHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
class AlarmHistoryListenerTest {
    private static final String OWNER = "34020000001320000007";
    private static final String PLATFORM = "34020000002000000001";
    private static final Instant TIME = Instant.parse("2026-12-19T00:00:00Z");
    private static final AlarmHistory.Query QUERY = new AlarmHistory.Query("701", OWNER, TIME, TIME.plusSeconds(60), 1, 4, "0", 0);

    @Test
    void missingAndLegacyListenersCannotAdmitHistory() {
        ObjectProvider<QueryListener> provider = mock(ObjectProvider.class);
        var adapter = new ClientListenerAdapter(provider, null, null, null, null, null);
        assertThatThrownBy(() -> adapter.alarmHistory(PLATFORM, OWNER, QUERY)).isInstanceOf(UnsupportedOperationException.class);
        when(provider.getIfUnique()).thenReturn(new QueryListener() {});
        assertThatThrownBy(() -> adapter.alarmHistory(PLATFORM, OWNER, QUERY)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void explicitEmptyListDoesNotCallLegacyAlarm() {
        ObjectProvider<QueryListener> provider = mock(ObjectProvider.class);
        var listener = mock(QueryListener.class);
        when(provider.getIfUnique()).thenReturn(listener);
        when(listener.onAlarmHistoryQuery(PLATFORM, QUERY)).thenReturn(List.of());
        var adapter = new ClientListenerAdapter(provider, null, null, null, null, null);
        var handler = new AlarmHistoryQueryMessageHandler(adapter);
        assertThat(handler.getRootType()).isEqualTo("Query");
        assertThat(handler.getCmdType()).isEqualTo("AlarmHistory");
        assertThat(handler.needResponseAck()).isFalse();
        assertThat(adapter.alarmHistory(PLATFORM, OWNER, QUERY)).containsExactly(
                new AlarmHistory.Page("701", OWNER, 0, 1, List.of()));
        verify(listener).onAlarmHistoryQuery(PLATFORM, QUERY);
        verifyNoMoreInteractions(listener);
    }
}
