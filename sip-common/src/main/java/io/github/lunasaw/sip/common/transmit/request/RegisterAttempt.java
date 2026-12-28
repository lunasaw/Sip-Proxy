package io.github.lunasaw.sip.common.transmit.request;

import java.util.concurrent.atomic.AtomicBoolean;

import javax.sip.header.WWWAuthenticateHeader;
import javax.sip.message.Request;

import io.github.lunasaw.sip.common.entity.FromDevice;
import io.github.lunasaw.sip.common.entity.ToDevice;
import org.apache.commons.lang3.StringUtils;

/** 单次 REGISTER 的本地认证上下文。生命周期随 JAIN 事务结束，无跨平台共享状态。 */
public final class RegisterAttempt {
    private final String username;
    private final String password;
    private final AtomicBoolean challenged = new AtomicBoolean();

    /**
     * 在首包发出前固定注册身份。
     * @param from 本端设备
     * @param to 上级平台
     */
    public RegisterAttempt(FromDevice from, ToDevice to) {
        username = StringUtils.defaultIfBlank(from.getAuthenticationUsername(), from.getUserId());
        password = to.getPassword();
    }

    /**
     * 每个初始事务只接受一次挑战，包括重复或并发投递。
     * @param original 原始 REGISTER
     * @param challenge 上级的认证挑战
     * @return 新事务的请求，已处理过时返回 null
     */
    public Request respond(Request original, WWWAuthenticateHeader challenge) {
        if (!challenged.compareAndSet(false, true)) return null;
        return SipRequestBuilderFactory.getRegisterBuilder().buildRetry(original, username, password, challenge);
    }
}
