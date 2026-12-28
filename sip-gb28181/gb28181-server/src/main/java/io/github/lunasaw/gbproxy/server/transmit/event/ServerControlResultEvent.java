package io.github.lunasaw.gbproxy.server.transmit.event;

/**
 * 下级 DeviceControl 业务应答。应答中的资源可能是设备下的某一路，不能用它替代注册者。
 * 仅保留实际传输端点，由命令发送方结合待确认序号、设备及通道进行关联。
 */
public record ServerControlResultEvent(String deviceId, String targetId, String sn, String result,
                                       String transport, String sourceAddress, int sourcePort) {
}
