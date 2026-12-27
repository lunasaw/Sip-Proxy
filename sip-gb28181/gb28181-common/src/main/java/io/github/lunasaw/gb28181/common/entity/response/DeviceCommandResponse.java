package io.github.lunasaw.gb28181.common.entity.response;

import io.github.lunasaw.gb28181.common.entity.xml.XmlBean;
import jakarta.xml.bind.annotation.*;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/** MESSAGE query/control receipts, separate from live alarm and position notifications. */
@Getter
@Setter
@XmlRootElement(name = "Response")
@XmlAccessorType(XmlAccessType.FIELD)
public class DeviceCommandResponse extends XmlBean {
    @XmlElement(name = "CmdType")
    private String cmdType;
    @XmlElement(name = "SN")
    private String sn;
    @XmlElement(name = "DeviceID")
    private String deviceId;
    @XmlElement(name = "Result")
    private String result;
    @XmlElement(name = "ControlType")
    private String controlType;
    @XmlElement(name = "SumNum")
    private Integer sumNum;
    @XmlElementWrapper(name = "AlarmList")
    @XmlElement(name = "Item")
    private List<AlarmItem> alarmList;
    @XmlElement(name = "Time")
    private String time;
    @XmlElement(name = "Longitude")
    private Double longitude;
    @XmlElement(name = "Latitude")
    private Double latitude;
    @XmlElement(name = "Altitude")
    private Double altitude;
    @XmlElement(name = "Direction")
    private Double direction;
    @XmlElement(name = "Speed")
    private Double speed;

    @Getter
    @Setter
    @XmlAccessorType(XmlAccessType.FIELD)
    public static class AlarmItem {
        @XmlElement(name = "DeviceID")
        private String deviceId;
        @XmlElement(name = "AlarmTime")
        private String alarmTime;
        @XmlElement(name = "AlarmPriority")
        private String alarmPriority;
        @XmlElement(name = "AlarmMethod")
        private String alarmMethod;
        @XmlElement(name = "AlarmType")
        private String alarmType;
        @XmlElement(name = "AlarmDescription")
        private String alarmDescription;
        @XmlElement(name = "AlarmStatus")
        private String alarmStatus;
    }
}
