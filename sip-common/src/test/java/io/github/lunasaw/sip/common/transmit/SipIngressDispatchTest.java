package io.github.lunasaw.sip.common.transmit;

import io.github.lunasaw.sip.common.metrics.SipMetrics;
import io.github.lunasaw.sip.common.transmit.event.request.SipRequestProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import javax.sip.RequestEvent;
import javax.sip.ServerTransaction;
import javax.sip.message.Request;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

import static org.mockito.Mockito.*;

class SipIngressDispatchTest {
    private final Request request = mock(Request.class);
    private final ServerTransaction tx = mock(ServerTransaction.class);
    private final RequestEvent event = new RequestEvent(this, tx, null, request);

    @Test
    void failedCaptureFallsBackExactlyOnceWithoutRetryingTheProtocol() {
        var listener = CustomerSipListener.getInstance();
        var processor = mock(SipRequestProcessor.class);
        when(request.getMethod()).thenReturn("MESSAGE");
        when(processor.prepare(event)).thenThrow(new IllegalArgumentException("unavailable"));
        listener.addRequestProcessor("MESSAGE", processor);
        try {
            listener.processRequest(event);
            verify(processor).prepare(event);
            verify(processor).process(event, tx);
            verifyNoMoreInteractions(processor);
        } finally {
            listener.removeRequestProcessor("MESSAGE", processor);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void rejectedSubmissionDoesNotRunTheHandlerOrRecordSuccess() {
        var executor = mock(ThreadPoolTaskExecutor.class);
        var metrics = mock(SipMetrics.class);
        var processor = mock(SipRequestProcessor.class);
        Consumer<ServerTransaction> action = mock(Consumer.class);
        when(request.getMethod()).thenReturn("MESSAGE");
        when(processor.prepare(event)).thenReturn(action);
        doThrow(new RejectedExecutionException()).when(executor).execute(any(Runnable.class));
        var listener = new DefaultSipListener(executor, metrics);
        listener.addRequestProcessor("MESSAGE", processor);
        try {
            listener.processRequest(event);
            verify(processor).prepare(event);
            verifyNoMoreInteractions(processor);
            verifyNoInteractions(action);
            verify(metrics).recordMessageProcessed("MESSAGE", "ASYNC_DISPATCH_ERROR");
            verify(metrics, never()).recordMessageProcessed("MESSAGE", "ASYNC_SUCCESS");
        } finally {
            listener.removeRequestProcessor("MESSAGE", processor);
            listener.destroy();
        }
    }
}
