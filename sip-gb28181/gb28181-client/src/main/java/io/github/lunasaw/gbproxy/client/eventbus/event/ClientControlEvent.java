package io.github.lunasaw.gbproxy.client.eventbus.event;

import io.github.lunasaw.gb28181.common.entity.control.DeviceControlBase;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * Layer 1 协议事件：平台控制（rootType=Control，cmdType=DeviceControl）。
 *
 * <p>承载 13 个 control 类的多态 payload，全部直接 extends {@code DeviceControlBase}：
 * DeviceControlPtz / DeviceControlTeleBoot / DeviceControlRecordCmd / DeviceControlGuard /
 * DeviceControlAlarm / DeviceControlIFame / DeviceControlDragIn / DeviceControlDragOut /
 * DeviceControlPosition / DeviceUpgradeControl / DeviceControlPTZPrecise /
 * DeviceControlSDCardFormat / DeviceControlTargetTrack。
 *
 * <p>{@code KeepaliveControl} 虽然也间接继承 {@code DeviceControlBase}（KeepaliveControl→ControlBase→
 * DeviceControlBase），但走独立的 {@link ClientKeepaliveEvent} —— L0 的
 * {@code KeepaliveMessageClientHandler}（cmdType=Keepalive）发布独立事件，所以本事件不会
 * 收到 KeepaliveControl 实例。
 */
@Getter
public class ClientControlEvent extends ApplicationEvent {

    /** 本端设备编码（deviceId）。 */
    private final String userId;
    /** 发起控制的上级平台 SIP 编码。 */
    private final String sipId;
    /** 控制命令体，具体类型由 cmdType 决定。 */
    private final DeviceControlBase command;

    /**
     * 构造平台控制事件。
     *
     * @param source  事件来源对象
     * @param userId  本端设备编码
     * @param command 控制命令体
     */
    public ClientControlEvent(Object source, String userId, DeviceControlBase command) {
        this(source, userId, userId, command);
    }

    /**
     * 保留原始收发双方，控制监听器按上级路由。
     * @param source 事件来源
     * @param userId 本端设备编码
     * @param sipId 发起控制的上级编码
     * @param command 控制命令
     */
    public ClientControlEvent(Object source, String userId, String sipId, DeviceControlBase command) {
        super(source);
        this.sipId = sipId;
        this.userId = userId;
        this.command = command;
    }
}
