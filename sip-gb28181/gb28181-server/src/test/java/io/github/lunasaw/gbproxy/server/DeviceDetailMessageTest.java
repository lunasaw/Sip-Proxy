package io.github.lunasaw.gbproxy.server;

import io.github.lunasaw.gb28181.common.entity.notify.DeviceBroadcastNotify;
import io.github.lunasaw.gb28181.common.entity.query.DeviceAlarmQuery;
import io.github.lunasaw.gb28181.common.entity.query.DeviceRecordQuery;
import io.github.lunasaw.gb28181.common.entity.response.DeviceCommandResponse;
import io.github.lunasaw.gb28181.common.entity.response.DeviceConfigDownloadResponse;
import io.github.lunasaw.gbproxy.server.transmit.event.ServerQueryResponseEvent;
import io.github.lunasaw.gbproxy.server.transmit.request.message.response.HomePositionMessageHandler;
import io.github.lunasaw.gbproxy.server.transmit.request.message.response.CruiseTrackListMessageHandler;
import io.github.lunasaw.gbproxy.server.transmit.request.message.response.CruiseTrackMessageHandler;
import io.github.lunasaw.gbproxy.server.transmit.request.message.response.SdCardStatusMessageHandler;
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
    void channelDetailResponsesRetainParentAndSerialNumber() {
        var events = mock(ApplicationEventPublisher.class);
        var supplier = mock(ServerDeviceSupplier.class);
        var event = mock(RequestEvent.class);
        for (var handler : List.of(spy(new HomePositionMessageHandler(events, supplier)),
            spy(new CruiseTrackListMessageHandler(events, supplier)), spy(new CruiseTrackMessageHandler(events, supplier)),
            spy(new SdCardStatusMessageHandler(events, supplier)))) {
            doReturn(true).when(handler).preCheck(event);
            doReturn(new DeviceSession("parent", "local")).when(handler).getDeviceSession(event);
            handler.handleWithXml(event, "<Response><CmdType>" + handler.getCmdType()
                + "</CmdType><SN>543</SN><DeviceID>34020000001310000002</DeviceID></Response>");
        }
        var replies = ArgumentCaptor.forClass(ServerQueryResponseEvent.class);
        verify(events, times(4)).publishEvent(replies.capture());
        assertThat(replies.getAllValues()).allSatisfy(reply -> {
            assertThat(reply.getDeviceId()).isEqualTo("parent");
            assertThat(reply.getSn()).isEqualTo("543");
        });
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
    void controlBusinessReplyCarriesTheAuthenticatedParentAndActualDatagramSource() throws Exception {
        String device = "34020000001320000007";
        String channel = "34020000001310000002";
        var events = mock(ApplicationEventPublisher.class);
        var handler = spy(new DeviceCommandResponseHandler.Control(events, mock(ServerDeviceSupplier.class)));
        var event = mock(RequestEvent.class);
        var request = mock(gov.nist.javax.sip.message.SIPRequest.class);
        var transport = mock(gov.nist.javax.sip.stack.MessageChannel.class);
        doReturn(false, true).when(handler).preCheck(event);
        doReturn(new DeviceSession(device, device)).when(handler).getDeviceSession(event);
        when(event.getRequest()).thenReturn(request);
        when(request.getMessageChannel()).thenReturn(transport);
        when(transport.getTransport()).thenReturn("UDP");
        when(request.getPeerPacketSourceAddress()).thenReturn(java.net.InetAddress.getByName("127.0.0.1"));
        when(request.getPeerPacketSourcePort()).thenReturn(20100);
        doReturn(XmlUtils.parseObj("<Response><CmdType>DeviceControl</CmdType><SN>23</SN><DeviceID>" + channel
            + "</DeviceID><Result>OK</Result></Response>", DeviceCommandResponse.class))
            .when(handler).parseXml(DeviceCommandResponse.class);
        handler.handForEvt(event);
        verifyNoInteractions(events);
        handler.handForEvt(event);
        verify(events).publishEvent(new io.github.lunasaw.gbproxy.server.transmit.event.ServerControlResultEvent(
            device, channel, "23", "OK", "UDP", "127.0.0.1", 20100));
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
    void videoOffersUseDomainSsrcSubjectAndUnixSeconds() {
        String source = "34020000002000000001";
        String target = "37010000001310000002";
        var strategy = mock(CommandStrategy.class);
        when(strategy.getRole()).thenReturn("server");
        when(strategy.getCommandType()).thenReturn("INVITE");
        var server = mock(ServerDeviceSupplier.class);
        when(server.getServerFromDevice()).thenReturn(FromDevice.getInstance(source, "127.0.0.1", 19060, "TCP"));
        var cache = mock(DeviceSessionCache.class);
        when(cache.getToDevice(target)).thenAnswer(i -> ToDevice.getInstance(target, "127.0.0.1", 20100, "TCP"));
        var sender = new ServerCommandSender(new CommandStrategyFactory(List.of(strategy)), server, cache);
        var mode = io.github.lunasaw.gb28181.common.entity.enums.StreamModeEnum.UDP;
        String start = "2026-12-23T08:00:00+08:00";
        String end = "2026-12-23T00:05";
        sender.deviceInvitePlay(target, "127.0.0.1", 26000, mode);
        sender.deviceInvitePlayBack(target, "127.0.0.1", 26000, mode, start, end);
        sender.deviceInviteDownload(target, "127.0.0.1", 26000, mode, start, end, 2);
        var captor = ArgumentCaptor.forClass(CommandContext.class);
        verify(strategy, times(3)).execute(captor.capture());
        var requests = captor.getAllValues();
        assertThat(requests.get(0).getContent()).contains("s=Play\r\n", "t=0 0\r\n", "a=streamnumber:0\r\n")
            .doesNotContain("a=streamprofile:", "a=streamMode:", "\r\nu=");
        assertThat(requests.get(1).getContent()).contains("s=Playback\r\n").doesNotContain("a=downloadspeed:");
        assertThat(requests.get(2).getContent()).contains("s=Download\r\n", "a=downloadspeed:2\r\n");
        var unique = new java.util.HashSet<String>();
        for (int i = 0; i < requests.size(); i++) {
            var ctx = requests.get(i);
            String ssrc = ctx.getContent().lines().filter(line -> line.startsWith("y=")).findFirst().orElseThrow().substring(2);
            assertThat(ssrc).matches((i == 0 ? "0" : "1") + "20000[0-9]{4}");
            assertThat(unique.add(ssrc)).isTrue();
            assertThat(ctx.getToDevice().getSubject()).isEqualTo(target + ":" + ssrc + "," + source + ":0");
            if (i != 0) assertThat(ctx.getContent()).contains("u=" + target + ":0\r\n", "t=1797984000 1797984300\r\n");
        }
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
