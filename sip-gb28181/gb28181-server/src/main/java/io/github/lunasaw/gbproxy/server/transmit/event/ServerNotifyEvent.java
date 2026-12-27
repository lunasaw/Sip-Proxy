package io.github.lunasaw.gbproxy.server.transmit.event;

import io.github.lunasaw.gbproxy.server.api.ingress.GbAlarmReceipt;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * Server 端 Layer 1 协议事件：设备主动通知（Alarm / Keepalive / MediaStatus / MobilePosition / UpgradeResult / SnapShotFinished）。
 *
 * <p>承载多态 typed payload，由 {@code ServerListenerAdapter} 按 payload 类型分发到
 * {@code DeviceNotifyListener} 的对应方法。
 *
 * @author luna
 */
@Getter
public class ServerNotifyEvent extends ApplicationEvent {

    private final String deviceId;
    /** typed payload：DeviceAlarmNotify/DeviceKeepLiveNotify/MediaStatusNotify/MobilePositionNotify/UpgradeResultNotify/UploadSnapShotFinishedNotify */
    private final Object payload;

    private final transient GbAlarmReceipt receipt;

    public ServerNotifyEvent(Object source, String deviceId, Object payload) {
        this(source, deviceId, payload, null);
    }

    public ServerNotifyEvent(Object source, String deviceId, Object payload, GbAlarmReceipt receipt) {
        super(source);
        this.receipt = receipt;
        this.deviceId = deviceId;
        this.payload = payload;
    }
}
