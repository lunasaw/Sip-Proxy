package io.github.lunasaw.gbproxy.server;

import io.github.lunasaw.gb28181.common.entity.notify.DeviceBroadcastNotify;
import io.github.lunasaw.gb28181.common.entity.query.DeviceAlarmQuery;
import io.github.lunasaw.gb28181.common.entity.query.DeviceRecordQuery;
import io.github.lunasaw.gb28181.common.entity.response.DeviceCommandResponse;
import io.github.lunasaw.gb28181.common.entity.response.DeviceConfigDownloadResponse;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerQueryResponseEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.message.response.DeviceCommandResponseHandler;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import org.springframework.context.ApplicationEventPublisher;
import javax.sip.RequestEvent;
import java.time.Instant;
import java.util.Date;
import io.github.lunasaw.gb28181.common.transmit.cmd.CommandContext;
import io.github.lunasaw.gb28181.common.transmit.cmd.CommandStrategy;
import io.github.lunasaw.gb28181.common.transmit.cmd.CommandStrategyFactory;
import io.github.lunasaw.gbproxy.server.transmit.cmd.DeviceSessionCache;
import io.github.lunasaw.gbproxy.server.transmit.cmd.ServerCommandSender;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.service.ServerDeviceSupplier;
import io.github.lunasaw.sip.common.utils.XmlUtils;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DeviceDetailMessageTest {
    @Test
    void timeWindowsPreserveTheInstantAcrossPlatformAndDeviceZones() {
        String owner = "34020000001320000007";
        var strategy = mock(CommandStrategy.class);
        when(strategy.getRole()).thenReturn("server");
        when(strategy.getCommandType()).thenReturn("MESSAGE");
        var server = mock(ServerDeviceSupplier.class);
        when(server.getServerFromDevice()).thenReturn(FromDevice.getInstance("34020000002000000001", "127.0.0.1", 19060, "TCP"));
        var cache = mock(DeviceSessionCache.class);
        when(cache.getToDevice(owner)).thenReturn(new ToDevice());
        var sender = new ServerCommandSender(new CommandStrategyFactory(List.of(strategy)), server, cache);
        var start = Instant.parse("2026-12-27T15:59:59.120Z");
        var end = start.plusMillis(1210);
        sender.deviceRecordInfoQuery(owner, start.toEpochMilli(), end.toEpochMilli());
        sender.deviceAlarmQuery(owner, Date.from(start), Date.from(end), null, null, null, null);
        var ctx = ArgumentCaptor.forClass(CommandContext.class);
        verify(strategy, times(2)).execute(ctx.capture());
        var record = (DeviceRecordQuery) ctx.getAllValues().get(0).getBody();
        var alarm = (DeviceAlarmQuery) ctx.getAllValues().get(1).getBody();
        assertThat(record.getStartTime()).isEqualTo(start.toString());
        assertThat(record.getEndTime()).isEqualTo(end.toString());
        assertThat(alarm.getStartTime()).isEqualTo(record.getStartTime());
        assertThat(alarm.getEndTime()).isEqualTo(record.getEndTime());
    }

    @Test
    void ptzReceiptIsAssociatedWithRegisteredParentAndRetainsTheChannelTarget() {
        String id = "34020000001320000007";
        var events = mock(ApplicationEventPublisher.class);
        var handler = spy(new DeviceCommandResponseHandler.Control(events, mock(ServerDeviceSupplier.class)));
        var request = mock(RequestEvent.class);
        doReturn(true).when(handler).preCheck(request);
        doReturn(new DeviceSession(id, id)).when(handler).getDeviceSession(request);
        var response = (DeviceCommandResponse) XmlUtils.parseObj("<Response><CmdType>DeviceControl</CmdType>"
                + "<SN>5</SN><DeviceID>34020000001310000002</DeviceID><ControlType>PTZCmd</ControlType>"
                + "<Result>OK</Result></Response>", DeviceCommandResponse.class);
        doReturn(response).when(handler).parseXml(DeviceCommandResponse.class);
        handler.handForEvt(request);
        var event = ArgumentCaptor.forClass(ServerQueryResponseEvent.class);
        verify(events).publishEvent(event.capture());
        assertThat(event.getValue().getDeviceId()).isEqualTo(id);
        assertThat(event.getValue().getPayload()).isSameAs(response);
        response.setControlType("TeleBoot");
        handler.handForEvt(request);
        verifyNoMoreInteractions(events);
    }

    @Test
    void broadcastHasANonEmptySerialAndMatchingTarget() {
        String owner = "34020000001320000007";
        String source = "34020000002000000001";
        var strategy = mock(CommandStrategy.class);
        when(strategy.getRole()).thenReturn("server");
        when(strategy.getCommandType()).thenReturn("MESSAGE");
        var server = mock(ServerDeviceSupplier.class);
        when(server.getServerFromDevice()).thenReturn(FromDevice.getInstance(source, "127.0.0.1", 19060, "TCP"));
        var cache = mock(DeviceSessionCache.class);
        when(cache.getToDevice(owner)).thenReturn(new ToDevice());
        var sender = new ServerCommandSender(new CommandStrategyFactory(List.of(strategy)), server, cache);
        sender.deviceBroadcast(owner);
        var argument = ArgumentCaptor.forClass(CommandContext.class);
        verify(strategy).execute(argument.capture());
        var broadcast = (DeviceBroadcastNotify) argument.getValue().getBody();
        assertThat(broadcast.getSn()).isNotBlank();
        assertThat(broadcast.getDeviceId()).isEqualTo(owner);
        assertThat(broadcast.getTargetId()).isEqualTo(owner);
        assertThat(broadcast.getSourceId()).isEqualTo(source);
    }

    @Test
    void firstTalkInviteDoesNotInheritRemoteTag() {
        String id = "34020000001320000001";
        var strategy = mock(CommandStrategy.class);
        when(strategy.getRole()).thenReturn("server");
        when(strategy.getCommandType()).thenReturn("INVITE");
        var server = mock(ServerDeviceSupplier.class);
        when(server.getServerFromDevice()).thenReturn(new FromDevice());
        var cache = mock(DeviceSessionCache.class);
        var destination = ToDevice.getInstance(id, "127.0.0.1", 20100, "TCP");
        destination.setToTag("unrelated-dialog");
        when(cache.getToDevice(id)).thenReturn(destination);
        new ServerCommandSender(new CommandStrategyFactory(List.of(strategy)), server, cache).deviceInviteTalk(
                id, "34020000001310000003", "127.0.0.1", 33200,
                io.github.lunasaw.gb28181.common.entity.enums.StreamModeEnum.UDP, "200000001", true);
        var ctx = ArgumentCaptor.forClass(CommandContext.class);
        verify(strategy).execute(ctx.capture());
        assertThat(ctx.getValue().getToDevice().getToTag()).isNull();
        assertThat(ctx.getValue().getContent()).contains("s=Talk", "a=sendrecv");
    }

    @Test
    void configVideoUsesOneVideoParamAttributeElement() {
        var config = (DeviceConfigDownloadResponse) XmlUtils.parseObj(
                "<Response><CmdType>ConfigDownload</CmdType><SN>17</SN><Result>OK</Result>"
                        + "<VideoParamAttribute><Resolution>1280x720</Resolution><FrameRate>25</FrameRate>"
                        + "</VideoParamAttribute></Response>", DeviceConfigDownloadResponse.class);
        assertThat(config.getVideoParamAttribute()).isNotNull();
        var video = config.getVideoParamAttribute().getVideoParamAttribute();
        assertThat(video).isNotNull();
        assertThat(video.getResolution()).isEqualTo("1280x720");
        assertThat(video.getFrameRate()).isEqualTo(25);
    }
}
