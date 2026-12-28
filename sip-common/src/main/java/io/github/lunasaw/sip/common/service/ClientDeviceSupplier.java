package io.github.lunasaw.sip.common.service;

import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.utils.SipUtils;

import javax.sip.RequestEvent;

/**
 * 客户端设备提供器接口
 * 扩展DeviceSupplier接口，提供客户端特定的设备获取能力
 *
 * @author luna
 * @date 2025/01/23
 */
public interface ClientDeviceSupplier extends DeviceSupplier {

    /**
     * 获取客户端发送方设备信息
     * 用于客户端发送SIP消息时标识发送方设备
     *
     * @return 客户端发送方设备信息，如果不存在则返回null
     */
    FromDevice getClientFromDevice();

    /**
     * 选择向指定 SIP 上级注册时使用的本端身份。单客户端沿用原来的身份。
     *
     * @param sipId 请求发起方的 SIP 编码
     * @return 本端设备，未获准处理时可返回 null
     */
    default FromDevice getClientFromDevice(String sipId) {
        return getClientFromDevice();
    }

    /**
     * 设置客户端发送方设备信息
     * 用于配置客户端的发送方设备标识
     *
     * @param fromDevice 客户端发送方设备信息
     */
    void setClientFromDevice(FromDevice fromDevice);

    /**
     * 独立客户端默认接管 BYE。客户端与服务端共用监听器时，通过此方法明确会话归属。
     * @param event 收到的 BYE
     * @return 此请求由客户端处理
     */
    default boolean acceptsBye(RequestEvent event) {
        return true;
    }

    /**
     * 判断收到的请求是否发往本端客户端身份。
     *
     * <p>用于同 JVM 同时启用 client/server（比如集成测试）时，
     * 让两侧处理器只认领与自己 To-Header userId 匹配的请求，避免重复处理。
     *
     * @param evt SIP 请求事件
     * @return true 收件人是本客户端
     */
    default boolean checkDevice(RequestEvent evt) {
        SIPRequest request = (SIPRequest) evt.getRequest();
        String userId = SipUtils.getUserIdFromToHeader(request);
        FromDevice fromDevice = getClientFromDevice();
        if (fromDevice == null) {
            return false;
        }
        return userId.equals(fromDevice.getUserId());
    }
}
