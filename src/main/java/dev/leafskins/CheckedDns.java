package dev.leafskins;

import org.apache.hc.client5.http.DnsResolver;

import java.net.*;
import java.util.concurrent.*;

/**
 * No second hostname lookup between address validation and opening the socket. Native name service
 * calls can outlive cancellation. Bound them separately.
 */
final class CheckedDns implements DnsResolver, AutoCloseable {
    interface Lookup {
        InetAddress[] lookup(String host) throws UnknownHostException;
    }

    private final Lookup lookup;
    private final int timeout;
    private final ThreadPoolExecutor threads =
            new ThreadPoolExecutor(
                    0,
                    4,
                    15,
                    TimeUnit.SECONDS,
                    new SynchronousQueue<>(),
                    Thread.ofPlatform().daemon().name("leafskins-dns-", 0).factory(),
                    new ThreadPoolExecutor.AbortPolicy());

    CheckedDns(int timeout, Lookup lookup) {
        this.lookup = lookup;
        this.timeout = timeout;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        Future<InetAddress[]> pending;
        try {
            pending = threads.submit(() -> lookup.lookup(host));
        } catch (RejectedExecutionException e) {
            throw new Failure(Failure.Kind.BUSY);
        }
        try {
            return UrlPolicy.checked(pending.get(timeout, TimeUnit.MILLISECONDS));
        } catch (ExecutionException e) {
            throw new UnknownHostException();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Failure(Failure.Kind.TIMEOUT);
        } catch (TimeoutException e) {
            throw new Failure(Failure.Kind.TIMEOUT);
        } finally {
            pending.cancel(true);
        }
    }

    @Override
    public String resolveCanonicalHostname(String host) {
        return host;
    }

    @Override
    public void close() {
        threads.shutdownNow();
    }
}
