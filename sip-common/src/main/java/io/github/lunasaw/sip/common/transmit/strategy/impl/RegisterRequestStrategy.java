package io.github.lunasaw.sip.common.transmit.strategy.impl;

import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import io.github.lunasaw.sip.common.transmit.SipMessageTransmitter;
import io.github.lunasaw.sip.common.transmit.event.Event;
import io.github.lunasaw.sip.common.utils.SipRequestUtils;
import io.github.lunasaw.sip.common.transmit.request.SipRequestBuilderFactory;
import io.github.lunasaw.sip.common.transmit.strategy.AbstractSipRequestStrategy;
import org.apache.commons.lang3.StringUtils;

import javax.sip.message.Request;

/**
 * REGISTER请求策略实现
 *
 * @author lin
 */
public class RegisterRequestStrategy extends AbstractSipRequestStrategy {

    private final Integer expires;

    public RegisterRequestStrategy(Integer expires) {
        this.expires = expires;
    }

    @Override
    public String sendRequest(FromDevice fromDevice, ToDevice toDevice, String content, String callId,
                              Event errorEvent, Event okEvent) {
        if (StringUtils.isBlank(callId)) {
            callId = SipRequestUtils.getNewCallId();
        }
        Request request = buildRequest(fromDevice, toDevice, content, callId);
        SipMessageTransmitter.setupEventSubscriptions(request, errorEvent, okEvent);
        // The REGISTER challenge handler reads Expires from the original JAIN transaction.
        // A non-INVITE client transaction retains this context without creating a dialog.
        SipMessageTransmitter.transmitStateful(fromDevice.getIp(), request);
        return callId;
    }

    @Override
    protected Request buildRequest(FromDevice fromDevice, ToDevice toDevice, String content, String callId) {
        return SipRequestBuilderFactory.createRegisterRequest(fromDevice, toDevice, expires, callId);
    }
}