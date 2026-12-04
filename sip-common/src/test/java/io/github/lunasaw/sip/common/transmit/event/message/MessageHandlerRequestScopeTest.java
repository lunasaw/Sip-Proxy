package io.github.lunasaw.sip.common.transmit.event.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sip.RequestEvent;
import org.junit.jupiter.api.Test;

class MessageHandlerRequestScopeTest {
    @Test
    void isolatesOverlappingMessagesAndClearsExceptionalRequest() throws Exception {
        CyclicBarrier entered = new CyclicBarrier(2);
        MessageHandlerAbstract handler = new MessageHandlerAbstract() {
            @Override
            public void handForEvt(RequestEvent event) {
                String before = getXmlStr();
                try {
                    entered.await(4, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                assertEquals(before, getXmlStr());
                if ("request-B".equals(before)) {
                    throw new IllegalArgumentException("fixture error");
                }
            }
        };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> {
                handler.handleWithXml(null, "request-A");
                assertNull(handler.getXmlStr());
            });
            var second = executor.submit(() -> {
                assertThrows(IllegalArgumentException.class, () -> handler.handleWithXml(null, "request-B"));
                assertNull(handler.getXmlStr());
            });
            first.get(6, TimeUnit.SECONDS);
            second.get(6, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }
}
