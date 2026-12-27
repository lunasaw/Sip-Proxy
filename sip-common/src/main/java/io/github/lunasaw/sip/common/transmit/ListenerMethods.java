package io.github.lunasaw.sip.common.transmit;

import org.springframework.aop.framework.AopProxyUtils;

/** Keep the external call on the original proxy when a contextual overload is only an interface default. */
public final class ListenerMethods {
    private ListenerMethods() {}

    public static boolean overrides(Object listener, String name, Class<?>... parameters) {
        try {
            Class<?> owner = AopProxyUtils.ultimateTargetClass(listener);
            return !owner.getMethod(name, parameters).getDeclaringClass().isInterface();
        } catch (NoSuchMethodException | SecurityException unavailable) {
            return false;
        }
    }
}
