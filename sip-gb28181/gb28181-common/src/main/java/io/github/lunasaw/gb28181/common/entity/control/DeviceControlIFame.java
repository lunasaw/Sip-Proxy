package io.github.lunasaw.gb28181.common.entity.control;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlElement;
import jakarta.xml.bind.annotation.XmlRootElement;

import lombok.*;

/**
 * @author luna
 */
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@XmlRootElement(name = "Control")
@XmlAccessorType(XmlAccessType.FIELD)
public class DeviceControlIFame extends DeviceControlBase {


    @XmlElement(name = "IFrameCmd")
    public String iFameCmd;

    @XmlElement(name = "IFameCmd")
    private void setLegacyFrame(String value) {
        if (iFameCmd == null) iFameCmd = value;
    }

    private String getLegacyFrame() {
        return null;
    }

    public DeviceControlIFame(String cmdType, String sn, String deviceId) {
        super(cmdType, sn, deviceId);
        this.setControlType("IFrameCmd");
    }


}
