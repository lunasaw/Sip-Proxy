package io.github.lunasaw.gbproxy.client;

import static org.junit.jupiter.api.Assertions.*;
import io.github.lunasaw.gb28181.common.entity.notify.DeviceOtherUpdateNotify;
import io.github.lunasaw.gb28181.common.entity.response.DeviceItem;
import io.github.lunasaw.gb28181.common.entity.response.DeviceInfo;
import io.github.lunasaw.gb28181.common.entity.response.DeviceStatus;
import io.github.lunasaw.gb28181.common.entity.response.PTZPositionResponse;
import io.github.lunasaw.gb28181.common.entity.notify.PTZPositionNotify;
import io.github.lunasaw.gb28181.common.entity.response.DeviceRecord;
import io.github.lunasaw.gb28181.common.entity.response.DeviceResponse;
import io.github.lunasaw.gb28181.common.entity.xml.XmlBean;
import java.util.List;
import org.junit.jupiter.api.Test;

class CatalogWireCountTest {
    @Test
    void presetListsDeclareTotalAndPageCountEvenWhenEmpty() {
        var empty = new io.github.lunasaw.gb28181.common.entity.response.PresetQueryResponse("1", "channel",
            new io.github.lunasaw.gb28181.common.entity.response.PresetQueryResponse.PresetList(0, List.of()));
        assertTrue(empty.toString().contains("<SumNum>0</SumNum>"));
        assertTrue(empty.toString().contains("PresetList Num=\"0\""));
        assertTrue(empty.toString().indexOf("<SumNum>") < empty.toString().indexOf("<PresetList"));
    }

    @Test
    void controlMetadataDoesNotLeakOrChangeTheRequestedAction() {
        var control = new io.github.lunasaw.gb28181.common.entity.control.DeviceControlPtz("DeviceControl", "3", "channel");
        control.setPtzCmd("A50F0100000000B5");
        assertEquals("PTZCmd", control.getControlType());
        assertTrue(control.toString().contains("<PTZCmd>"));
        assertFalse(control.toString().contains("GuardCmd"));
        assertFalse(control.toString().contains("ControlType"));
        for (var tag : List.of("IFrameCmd", "IFameCmd")) {
            var frame = (io.github.lunasaw.gb28181.common.entity.control.DeviceControlIFame) XmlBean.parseObj(
                "<Control><" + tag + ">Send</" + tag + "></Control>",
                io.github.lunasaw.gb28181.common.entity.control.DeviceControlIFame.class);
            assertEquals("Send", frame.getIFameCmd());
            assertTrue(frame.toString().contains("<IFrameCmd>Send</IFrameCmd>"));
        }
    }

    @Test
    void singleCommandBeforeSerialAndSeparatePositionNotifyRoot() {
        for (var response : List.of(new DeviceStatus("DeviceStatus", "3", "local"),
            new DeviceInfo("DeviceInfo", "3", "local"), new DeviceRecord("RecordInfo", "3", "local"))) {
            var xml = response.toString();
            assertTrue(xml.contains("<CmdType>" + response.getCmdType() + "</CmdType>"));
            assertEquals(xml.indexOf("<CmdType>"), xml.lastIndexOf("<CmdType>"));
            assertTrue(xml.indexOf("<CmdType>") < xml.indexOf("<SN>"));
        }
        var pose = new PTZPositionResponse("7", "shared");
        pose.setPan(6D);
        var xml = new PTZPositionNotify(pose).toString();
        assertTrue(xml.contains("<Notify>") && xml.contains("<CmdType>PTZPosition</CmdType>"));
        assertTrue(xml.contains("<Pan>6.0</Pan>"));
        assertTrue(pose.toString().contains("<Response>"));
    }

    @Test
    void catalogReportsActualPacketCountAndAcceptsOlderPeers() {
        var response = new DeviceResponse("Catalog", "1", "local");
        response.setSumNum(6);
        var item = new DeviceItem();
        item.setDeviceId("camera");
        response.setDeviceList(List.of(item));
        var xml = response.toString();
        assertTrue(xml.contains("<SumNum>6</SumNum>"));
        assertTrue(xml.contains("<DeviceList Num=\"1\">"), xml);
        for (var input : List.of(xml, xml.replace(" Num=\"1\"", ""))) {
            var copy = (DeviceResponse) XmlBean.parseObj(input, DeviceResponse.class);
            assertEquals("camera", copy.getDeviceItemList().get(0).getDeviceId());
        }
        response.setDeviceItemList(List.of());
        assertTrue(response.toString().contains("DeviceList Num=\"0\""));
    }

    @Test
    void recordsAndChangesAreCountedAndCanBeParsed() {
        var response = new DeviceRecord("RecordInfo", "2", "local");
        response.setSumNum(6);
        response.setRecordList(List.of(new DeviceRecord.RecordItem(), new DeviceRecord.RecordItem()));
        var xml = response.toString();
        assertTrue(xml.contains("<RecordList Num=\"2\">"), xml);
        assertEquals(2, ((DeviceRecord) XmlBean.parseObj(xml, DeviceRecord.class)).getRecordList().size());
        var change = new DeviceOtherUpdateNotify("Catalog", "3", "local");
        change.setDeviceItemList(List.of(new DeviceOtherUpdateNotify.OtherItem()));
        xml = change.toString();
        assertTrue(xml.contains("<DeviceList Num=\"1\">"), xml);
        assertEquals(1, ((DeviceOtherUpdateNotify) XmlBean.parseObj(xml, DeviceOtherUpdateNotify.class))
            .getDeviceItemList().size());
    }
}
