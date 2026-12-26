package io.github.lunasaw.sip.common.conf;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/** Preserve caller backpressure at saturation, but let the listener count stopped-pool rejections. */
public final class SipRejectionPolicy implements RejectedExecutionHandler {
    @Override
    public void rejectedExecution(Runnable task, ThreadPoolExecutor pool) {
        if (pool.isShutdown()) {
            throw new RejectedExecutionException("SIP executor stopped");
        }
        task.run();
    }
}
