package io.forgetdm.virtualization;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Threads for native Oracle worker calls. A restore can hold its SSH call for up to four hours, so these
 * calls must not share the provisioning pool (that would stall ordinary provisioning jobs). Deliberately
 * not exposed as an {@link ExecutorService} bean, so injection of the provisioning executor stays unambiguous.
 * <p>
 * {@code scenara.oracle-native.max-concurrent-operations} (default 2, 1-8) bounds parallel operations;
 * {@code scenara.oracle-native.max-queued-operations} (default 8, 0-64) bounds the waiting queue. A full
 * queue rejects the dispatch before anything is sent to a worker.
 */
@Component
public class OracleNativeExecutor implements DisposableBean {
    private final ThreadPoolExecutor pool;

    public OracleNativeExecutor(Environment env) {
        int threads = clamp(env.getProperty("scenara.oracle-native.max-concurrent-operations", Integer.class, 2), 1, 8);
        int queued = clamp(env.getProperty("scenara.oracle-native.max-queued-operations", Integer.class, 8), 0, 64);
        AtomicInteger n = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "oracle-native-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        pool = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.MILLISECONDS,
                queued == 0 ? new SynchronousQueue<>() : new ArrayBlockingQueue<>(queued), factory, new ThreadPoolExecutor.AbortPolicy());
    }

    public ExecutorService executor() { return pool; }

    /** Stop taking work. Running SSH calls end with the JVM; the worker journal and the reconcile sweep cover them. */
    @Override public void destroy() { pool.shutdown(); }

    private static int clamp(Integer value, int min, int max) {
        int v = value == null ? min : value;
        return Math.max(min, Math.min(max, v));
    }
}
