package dev.leafskins;

import java.util.concurrent.*;

final class RequestCoordinator implements AutoCloseable {
    private final Semaphore admission;
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    // One ordered lane for preference reads/writes and named mutations. Never runs a provider.
    private final ThreadPoolExecutor ordered;
    private final MetricsService metrics;
    private final int capacity;
    private volatile boolean closed;

    RequestCoordinator(int capacity, MetricsService metrics) {
        this.metrics = metrics;
        this.capacity = capacity;
        admission = new Semaphore(capacity);
        ordered =
                new ThreadPoolExecutor(
                        1,
                        1,
                        0,
                        TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<>(capacity),
                        Thread.ofVirtual().name("leafskins-storage-", 0).factory(),
                        new ThreadPoolExecutor.AbortPolicy());
    }

    boolean submit(Runnable job) {
        if (!closed && admission.tryAcquire()) {
            try {
                workers.execute(
                        () -> {
                            try {
                                if (!closed) job.run();
                            } finally {
                                admission.release();
                            }
                        });
                return true;
            } catch (RejectedExecutionException e) {
                admission.release();
            }
        }
        metrics.rejected.increment();
        return false;
    }

    boolean serial(Runnable job) {
        try {
            if (!closed) {
                ordered.execute(job);
                return true;
            }
        } catch (RejectedExecutionException ignored) {
        }
        metrics.rejected.increment();
        return false;
    }

    String status() {
        return " active="
                + (capacity - admission.availablePermits())
                + " queue="
                + ordered.getQueue().size();
    }

    @Override
    public void close() {
        closed = true;
        workers.shutdownNow();
        ordered.shutdown();
    }

    void drain() {
        try {
            if (!ordered.awaitTermination(2, TimeUnit.SECONDS)) ordered.shutdownNow();
        } catch (InterruptedException e) {
            ordered.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
