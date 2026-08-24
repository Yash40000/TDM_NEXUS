package io.forgetdm.ai.requirement.connector;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Injectable so SSRF and DNS-rebinding behavior is deterministic in contract tests. */
public interface RequirementConnectorDnsResolver {
    InetAddress[] resolve(String host) throws UnknownHostException;

    @Component
    class SystemResolver implements RequirementConnectorDnsResolver {
        private static final ThreadPoolExecutor LOOKUPS = new ThreadPoolExecutor(8, 8,
                30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), runnable -> {
                    Thread thread = new Thread(runnable, "requirement-connector-dns");
                    thread.setDaemon(true); return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        private final RequirementConnectorProperties properties;
        private final ExecutorService executor;
        private final Lookup lookup;

        @Autowired
        public SystemResolver(RequirementConnectorProperties properties) {
            this(properties, LOOKUPS, InetAddress::getAllByName);
        }

        SystemResolver(RequirementConnectorProperties properties, ExecutorService executor, Lookup lookup) {
            this.properties = properties; this.executor = executor; this.lookup = lookup;
        }

        @Override public InetAddress[] resolve(String host) throws UnknownHostException {
            Future<InetAddress[]> future;
            try { future = executor.submit(() -> lookup.resolve(host)); }
            catch (RuntimeException exception) { throw failure("DNS lookup capacity is exhausted", exception); }
            try {
                return future.get(Math.max(1, Math.min(10, properties.getDnsTimeoutSeconds())), TimeUnit.SECONDS);
            } catch (TimeoutException exception) {
                future.cancel(true); throw failure("DNS lookup timed out", exception);
            } catch (InterruptedException exception) {
                future.cancel(true); Thread.currentThread().interrupt();
                throw failure("DNS lookup was interrupted", exception);
            } catch (ExecutionException exception) {
                Throwable cause = exception.getCause();
                if (cause instanceof UnknownHostException unknown) throw unknown;
                throw failure("DNS lookup failed", cause);
            }
        }

        private static UnknownHostException failure(String message, Throwable cause) {
            UnknownHostException failure = new UnknownHostException(message);
            failure.initCause(cause); return failure;
        }

        @FunctionalInterface interface Lookup {
            InetAddress[] resolve(String host) throws UnknownHostException;
        }
    }
}
