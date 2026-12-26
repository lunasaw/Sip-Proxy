package io.github.lunasaw.sip.common.transmit.event.request;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import java.util.function.Consumer;

/**
 * 对SIP事件进行处理，包括request， response， timeout， ioException, transactionTerminated,dialogTerminated
 * 
 * @author luna
 */
public interface SipRequestProcessor {

    /**
     * 对SIP事件进行处理
     * 
     * @param event SIP事件
     */
    void process(RequestEvent event);

    /**
     * Capture request-local facts on the listener thread, before any SDK executor queue.
     * Return an action to run with the eventual server transaction. Null retains legacy processing.
     * Implementations must be non-blocking and must not start handling the transaction here.
     */
    default Consumer<ServerTransaction> prepare(RequestEvent event) {
        return null;
    }

    /**
     * 对SIP事件进行处理（带预创建的服务器事务）
     *
     * @param event             SIP事件
     * @param serverTransaction 预创建的服务器事务（可为null）
     */
    default void process(RequestEvent event, ServerTransaction serverTransaction) {
        // 默认实现调用原有方法，向后兼容
        process(event);
    }

}
