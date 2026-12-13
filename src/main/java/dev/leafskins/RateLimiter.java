package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

final class RateLimiter {
    private final int limit, burst;
    private final Semaphore parallel;
    private final LongSupplier now;
    private long last, resume, open;
    private int consecutive;
    private boolean probe;
    private double tokens;
    private final MetricsService.Timing time = new MetricsService.Timing();
    private final LongAdder errors = new LongAdder(), limited = new LongAdder();

    RateLimiter(ConfigurationService.Limits limits, LongSupplier now) {
        this.now = now;
        limit = limits.perMinute();
        burst = Math.min(limits.parallel(), limit);
        tokens = burst;
        parallel = new Semaphore(limits.parallel());
        last = now.getAsLong();
    }

    // Short state transitions scoped to a single provider. No lock held over I/O.
    private synchronized void begin() {
        long t = now.getAsLong();
        if (t < open || probe) throw new Failure(UNAVAILABLE);
        tokens = Math.min(burst, tokens + Math.max(0, t - last) * limit / 60000.0);
        last = t;
        if (t < resume || tokens < 1) throw new Failure(LIMITED);
        if (!parallel.tryAcquire()) throw new Failure(BUSY);
        tokens--;
        probe = open != 0;
    }

    private synchronized void finish(Failure error) {
        parallel.release();
        long t = now.getAsLong();
        if (error != null && error.kind == LIMITED) {
            limited.increment();
            resume = Math.max(resume, t + Math.max(1000, error.retryAfter));
        }
        if (error != null
                && (error.kind == TIMEOUT
                        || error.kind == UNAVAILABLE
                        || error.kind == TEXTURE
                        || error.kind == AUTH)) {
            if (++consecutive >= 4 || probe || error.kind == AUTH) open = t + 30000;
        } else if (probe || open == 0) {
            consecutive = 0;
            open = 0;
        }
        probe = false;
    }

    <T> T call(java.util.function.Supplier<T> job) {
        begin();
        long start = System.nanoTime();
        Failure error = null;
        try {
            return job.get();
        } catch (Failure e) {
            error = e;
            if (e.kind != MISSING) errors.increment();
            throw e;
        } finally {
            time.record(start);
            finish(error);
        }
    }

    synchronized String status() {
        String state = open == 0 ? "closed" : now.getAsLong() < open ? "open" : "half-open";
        return state
                + " mean="
                + time
                + " error="
                + MetricsService.rate(errors.sum(), time.count.sum())
                + " 429="
                + limited;
    }
}
