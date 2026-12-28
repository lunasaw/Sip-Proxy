package io.github.lunasaw.gb28181.common.entity.notify;

import io.github.lunasaw.gb28181.common.entity.response.PTZPositionResponse;
import jakarta.xml.bind.annotation.XmlRootElement;

/** 订阅通知与精确位置应答具有相同的坐标字段，但 XML 根节点不同。 */
@XmlRootElement(name = "Notify")
public class PTZPositionNotify extends PTZPositionResponse {
    public PTZPositionNotify() {}

    public PTZPositionNotify(PTZPositionResponse actual) {
        super(actual.getSn(), actual.getDeviceId());
        setPan(actual.getPan());
        setTilt(actual.getTilt());
        setZoom(actual.getZoom());
        setHorizontalFieldAngle(actual.getHorizontalFieldAngle());
        setVerticalFieldAngle(actual.getVerticalFieldAngle());
        setMaxViewDistance(actual.getMaxViewDistance());
    }
}
