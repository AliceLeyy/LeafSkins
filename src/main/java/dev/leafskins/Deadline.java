package dev.leafskins;

import static dev.leafskins.Failure.Kind.TIMEOUT;

import java.util.concurrent.TimeUnit;

record Deadline(long end) {
    static Deadline after(int millis) {
        return new Deadline(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis));
    }

    long left() {
        long nanos = end - System.nanoTime();
        if (nanos <= 0 || Thread.currentThread().isInterrupted()) throw new Failure(TIMEOUT);
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
    }
}
