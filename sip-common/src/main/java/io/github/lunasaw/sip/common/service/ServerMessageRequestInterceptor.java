package io.github.lunasaw.sip.common.service;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;

/**
 * Optional, application-owned interception point for authenticated server MESSAGE requests.
 *
 * <p>The interceptor is called before the generic device lookup. Implementations must perform
 * their own narrow authorization and return {@code true} only when they have consumed the
 * request and sent the SIP response. Returning {@code false} leaves the legacy handler path
 * untouched.</p>
 */
@FunctionalInterface
public interface ServerMessageRequestInterceptor {

    boolean intercept(RequestEvent event, ServerTransaction serverTransaction, byte[] body);
}
