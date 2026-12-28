package io.github.lunasaw.sip.common.transmit.request;

import javax.sip.header.ContactHeader;
import javax.sip.header.UserAgentHeader;
import javax.sip.message.Request;

import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.SipMessage;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.subscribe.SubscribeInfo;
import io.github.lunasaw.sip.common.utils.SipRequestUtils;

/**
 * NOTIFY请求构建器
 *
 * @author luna
 */
public class NotifyRequestBuilder extends AbstractSipRequestBuilder {

    /**
     * 创建NOTIFY请求
     *
     * @param fromDevice 发送设备
     * @param toDevice 接收设备
     * @param content 消息内容
     * @param subscribeInfo 订阅信息
     * @param callId 呼叫ID
     * @return NOTIFY请求
     */
    public Request buildNotifyRequest(FromDevice fromDevice, ToDevice toDevice, String content, SubscribeInfo subscribeInfo, String callId) {
        SipMessage sipMessage = SipMessage.getNotifyBody();
        sipMessage.setMethod(Request.NOTIFY);
        sipMessage.setCallId(callId);
        sipMessage.setContent(content);

        return build(fromDevice, toDevice, sipMessage, subscribeInfo);
    }

    @Override
    protected void customizeRequest(Request request, FromDevice fromDevice, ToDevice toDevice, SipMessage sipMessage) {
        requestSymmetricResponse(request);
        // 添加User-Agent头部
        UserAgentHeader userAgentHeader = SipRequestUtils.createUserAgentHeader(fromDevice.getAgent());
        request.addHeader(userAgentHeader);

        // 添加Contact头部
        ContactHeader contactHeader = SipRequestUtils.createContactHeader(fromDevice.getUserId(), fromDevice.getHostAddress());
        request.addHeader(contactHeader);
    }
}
