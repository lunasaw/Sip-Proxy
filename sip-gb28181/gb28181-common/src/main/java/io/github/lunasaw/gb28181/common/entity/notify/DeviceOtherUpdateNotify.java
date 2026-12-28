package io.github.lunasaw.gb28181.common.entity.notify;

import java.util.List;

import jakarta.xml.bind.annotation.*;

import org.assertj.core.util.Lists;

import io.github.lunasaw.gb28181.common.entity.base.DeviceBase;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * <?xml version="1.0" encoding="UTF-8"?>
 * <Notify>
 * <CmdType>Catalog</CmdType>
 * <SN>422214</SN>
 * <DeviceID>device_001</DeviceID>
 * <SumNum>1</SumNum>
 * <DeviceList Num="1">
 * <Item>
 * <DeviceID>33010602011187000001</DeviceID>
 * <Event>Event</Event>
 * </Item>
 * </DeviceList>
 * </Notify>
 *
 * @author luna
 */
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@XmlRootElement(name = "Notify")
@XmlAccessorType(XmlAccessType.FIELD)
public class DeviceOtherUpdateNotify extends DeviceBase {

    @XmlElement(name = "SumNum")
    private int sumNum;

    @XmlTransient
    private List<OtherItem> deviceItemList;

    // SumNum 为本次查询总数，Num 始终按当前分包中的实际条目数生成。
    @XmlElement(name = "DeviceList")
    private Items getWireItems() {
        if (deviceItemList == null) return null;
        Items batch = new Items();
        batch.items = deviceItemList;
        batch.num = deviceItemList.size();
        return batch;
    }

    private void setWireItems(Items batch) {
        deviceItemList = batch == null ? null : batch.items;
    }

    @XmlType(name = "DeviceOtherUpdateNotifyItems")
    @XmlAccessorType(XmlAccessType.FIELD)
    private static final class Items {
        @XmlAttribute(name = "Num")
        private int num;
        @XmlElement(name = "Item")
        private List<OtherItem> items = new java.util.ArrayList<>();
    }

    @Getter
    @Setter
    @XmlRootElement(name = "Item")
    @XmlAccessorType(XmlAccessType.FIELD)
    public static class OtherItem {

        @XmlElement(name = "DeviceID")
        private String deviceId;

        @XmlElement(name = "Event")
        private String event;
    }

    public DeviceOtherUpdateNotify(String cmdType, String sn, String deviceId) {
        super(cmdType, sn, deviceId);
    }

    public static void main(String[] args) {
        DeviceOtherUpdateNotify deviceUpdateNotify = new DeviceOtherUpdateNotify();

        deviceUpdateNotify.setDeviceItemList(Lists.newArrayList());
        deviceUpdateNotify.setSumNum(1);
        System.out.println(deviceUpdateNotify);
    }

}
