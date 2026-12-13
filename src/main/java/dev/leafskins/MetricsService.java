package dev.leafskins;

import java.util.concurrent.atomic.LongAdder;

final class MetricsService {
    final LongAdder memory = new LongAdder(),
            disk = new LongAdder(),
            misses = new LongAdder(),
            combined = new LongAdder(),
            rejected = new LongAdder(),
            discarded = new LongAdder(),
            failures = new LongAdder(),
            negative = new LongAdder();
    final Timing database = new Timing(), apply = new Timing();

    static final class Timing {
        final LongAdder count = new LongAdder(), nanos = new LongAdder();

        void record(long start) {
            nanos.add(System.nanoTime() - start);
            count.increment();
        }

        @Override
        public String toString() {
            return (nanos.sum() / Math.max(1, count.sum()) / 1000) + "us";
        }
    }

    static String rate(long n, long total) {
        return (100 * n / Math.max(1, total)) + "%";
    }

    String summary() {
        long l1 = memory.sum() + negative.sum(), l2 = disk.sum(), miss = misses.sum();
        return "L1="
                + rate(l1, l1 + l2 + miss)
                + " L2="
                + rate(l2, l2 + miss)
                + " negative="
                + negative
                + " misses="
                + miss
                + " coalesced="
                + combined
                + " rejected="
                + rejected
                + " discarded="
                + discarded
                + " errors="
                + failures
                + " dbMean="
                + database
                + " applyMean="
                + apply;
    }
}
