package io.github.lunasaw.gbproxy.server;

import io.github.lunasaw.gb28181.common.history.AlarmHistory;
import io.github.lunasaw.gb28181.common.history.AlarmHistoryXml;
import io.github.lunasaw.gb28181.common.transmit.cmd.CommandContext;
import io.github.lunasaw.gb28181.common.transmit.cmd.CommandStrategy;
import io.github.lunasaw.gb28181.common.transmit.cmd.CommandStrategyFactory;
import io.github.lunasaw.gbproxy.server.api.DeviceNotifyListener;
import io.github.lunasaw.gbproxy.server.api.DeviceResponseListener;
import io.github.lunasaw.gbproxy.server.transmit.cmd.DeviceSessionCache;
import io.github.lunasaw.gbproxy.server.transmit.cmd.ServerCommandSender;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerQueryResponseEvent;
import io.github.lunasaw.gbproxy.server.transmit.event.internal.ServerListenerAdapter;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SuppressWarnings("unchecked")
class AlarmHistoryListenerTest {
    @Test
    void explicitQueryUsesMessageAndOnlyDeliversTheResultToResponseListeners() {
        String owner = "34020000001320000007";
        Instant start = Instant.parse("2026-12-19T00:00:00Z");
        var query = new AlarmHistory.Query("701", owner, start, start.plusSeconds(60), 1, 4, "0", 0);
        var strategy = mock(CommandStrategy.class);
        when(strategy.getRole()).thenReturn("server");
        when(strategy.getCommandType()).thenReturn("MESSAGE");
        when(strategy.execute(any())).thenReturn("call");
        var devices = mock(ServerDeviceSupplier.class);
        when(devices.getServerFromDevice()).thenReturn(new FromDevice());
        var sessions = mock(DeviceSessionCache.class);
        when(sessions.getToDevice(owner)).thenReturn(new ToDevice());
        var sender = new ServerCommandSender(new CommandStrategyFactory(List.of(strategy)), devices, sessions);
        var ticket = sender.deviceAlarmHistoryQuery(owner, query);
        var request = ArgumentCaptor.forClass(CommandContext.class);
        verify(strategy).execute(request.capture());
        assertThat(AlarmHistoryXml.readQuery(request.getValue().getContent())).isEqualTo(query);
        assertThat(ticket.result().toCompletableFuture()).isNotDone();
        var result = sender.acceptAlarmHistoryPage(owner, query.pages(owner, List.of()).get(0));
        assertThat(ticket.result().toCompletableFuture()).isCompletedWithValue(result);
        ObjectProvider<List<DeviceResponseListener>> responses = mock(ObjectProvider.class);
        ObjectProvider<List<DeviceNotifyListener>> notifications = mock(ObjectProvider.class);
        var listener = mock(DeviceResponseListener.class);
        when(responses.getIfAvailable()).thenReturn(List.of(listener));
        var adapter = new ServerListenerAdapter(responses, notifications, null, null);
        adapter.on(new ServerQueryResponseEvent(this, owner, query.sn(), result));
        verify(listener).onAlarmHistoryResponse(owner, result);
        verifyNoMoreInteractions(listener);
        verifyNoInteractions(notifications);
    }
}
