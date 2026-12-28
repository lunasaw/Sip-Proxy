package io.github.lunasaw.gb28181.common.entity.control;

import io.github.lunasaw.gb28181.common.entity.base.DeviceBase;
import lombok.Getter;
import lombok.Setter;

import jakarta.xml.bind.annotation.XmlTransient;

/**
 * @author luna
 */
@Getter
@Setter
public abstract class DeviceControlBase extends DeviceBase {

    // 仅供 Java 侧路由使用，国标报文以具体控制元素表示动作。
    @XmlTransient
    private String controlType;

    public DeviceControlBase() {
    }

    public DeviceControlBase(String cmdType, String sn, String deviceId) {
        super(cmdType, sn, deviceId);
    }

}
