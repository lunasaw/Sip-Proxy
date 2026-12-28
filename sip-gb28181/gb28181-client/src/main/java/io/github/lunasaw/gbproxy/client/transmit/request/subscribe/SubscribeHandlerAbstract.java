package io.github.lunasaw.gbproxy.client.transmit.request.subscribe;

import gov.nist.javax.sip.message.SIPRequest;
import io.github.lunasaw.gb28181.common.entity.xml.XmlBean;
import io.github.lunasaw.gbproxy.client.eventbus.event.ClientSubscribeEvent;
import io.github.lunasaw.sip.common.transmit.ResponseCmd;
import io.github.lunasaw.sip.common.subscribe.SubscribeInfo;
import org.springframework.context.ApplicationEventPublisher;
import io.github.lunasaw.sip.common.entity.Device;
import io.github.lunasaw.sip.common.entity.DeviceSession;
import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.service.ClientDeviceSupplier;
import io.github.lunasaw.sip.common.transmit.event.message.MessageHandlerAbstract;
import io.github.lunasaw.sip.common.utils.SipUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.sip.RequestEvent;

/**
 * 客户端 SUBSCRIBE 处理器抽象基类。
 *
 * <p>v1.5.0 改造：删除 {@code SubscribeRequestHandler} 字段与构造器入参，handler 直接维护内部
 * SubscribeRegistry（在调用 send 200 OK 的同时把 SubscribeInfo 写入注册表），并发布
 * {@link io.github.lunasaw.gbproxy.client.eventbus.event.ClientSubscribeEvent}。
 * 业务接入由 {@code SubscribeListener} 取代旧 {@code SubscribeRequestHandler} 接口。
 *
 * @author luna
 */
@Component
public abstract class SubscribeHandlerAbstract extends MessageHandlerAbstract {

    @Autowired
    protected ClientDeviceSupplier clientDeviceSupplier;

    @Autowired(required = false)
    private SubscriptionDialogs.Storage subscriptionStorage;

    protected void accept(RequestEvent event, String deviceId, String sn, XmlBean query, ApplicationEventPublisher publisher) {
        if (deviceId == null || deviceId.isBlank() || query == null) {
            ResponseCmd.sendResponse(javax.sip.message.Response.BAD_REQUEST, event);
            return;
        }
        DeviceSession session = getDeviceSession(event);
        if (!SubscriptionDialogs.accept(event, session, getCmdType(), sn, subscriptionStorage)) return;
        var request = (SIPRequest) event.getRequest();
        int expires = request.getExpires().getExpires();
        // 保留旧版按设备查询最近订阅的 API，实际 NOTIFY 使用完整的订阅会话键。
        if (expires > 0) {
            var info = new SubscribeInfo(request, session.getSipId());
            info.setSn(sn);
            SubscribeRegistry.put(deviceId, info);
        } else {
            SubscribeRegistry.remove(deviceId, session.getSipId(), request.getCallId().getCallId());
        }
        publisher.publishEvent(new ClientSubscribeEvent(this, session.getUserId(), session.getSipId(), expires, query));
    }

    @Override
    public String getRootType() {
        return SubscribeRequestProcessor.METHOD + "Root";
    }

    /**
     * 从 SUBSCRIBE 请求事件中构造设备会话信息。
     *
     * @param event SUBSCRIBE 请求事件
     * @return 包含本端和目标设备信息的会话对象
     */
    public DeviceSession getDeviceSession(RequestEvent event) {
        SIPRequest sipRequest = (SIPRequest) event.getRequest();

        // 特别注意：客户端收到消息，fromHeader是服务端，toHeader是客户端
        String userId = SipUtils.getUserIdFromToHeader(sipRequest);
        String sipId = SipUtils.getUserIdFromFromHeader(sipRequest);

        DeviceSession deviceSession = new DeviceSession(userId, sipId);
        FromDevice clientFromDevice = clientDeviceSupplier.getClientFromDevice(sipId);
        if (clientFromDevice != null) {
            deviceSession.setUserId(clientFromDevice.getUserId());
            deviceSession.setFromDevice(clientFromDevice);
        }
        Device device = clientDeviceSupplier.getDevice(sipId);
        if (device != null) {
            ToDevice toDevice = clientDeviceSupplier.getToDevice(device);
            deviceSession.setToDevice(toDevice);
        }
        return deviceSession;
    }

}
