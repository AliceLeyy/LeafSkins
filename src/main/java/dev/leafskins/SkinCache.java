package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import com.github.benmanes.caffeine.cache.*;

import dev.leafskins.SkinRepository.Cached;

import java.util.concurrent.TimeUnit;

final class SkinCache {
    private final Cache<String, Cached> positive;
    private final Cache<String, Long> negative, refreshBackoff;
    private final SkinRepository repository;
    private final MetricsService metrics;
    private final ConfigurationService.Infrastructure cfg;

    SkinCache(
            ConfigurationService.Infrastructure cfg,
            SkinRepository repository,
            MetricsService metrics) {
        this.cfg = cfg;
        this.repository = repository;
        this.metrics = metrics;
        positive =
                Caffeine.newBuilder()
                        .executor(Runnable::run)
                        .maximumSize(cfg.capacity())
                        .expireAfterWrite(cfg.ttl() + cfg.stale(), TimeUnit.SECONDS)
                        .build();
        refreshBackoff =
                Caffeine.newBuilder()
                        .executor(Runnable::run)
                        .maximumSize(cfg.capacity())
                        .expireAfterWrite(cfg.negative(), TimeUnit.SECONDS)
                        .build();
        negative =
                Caffeine.newBuilder()
                        .executor(Runnable::run)
                        .maximumSize(Math.max(16, cfg.capacity() / 8))
                        .expireAfterWrite(cfg.negative(), TimeUnit.SECONDS)
                        .build();
    }

    Cached memory(String key, long now) {
        var hit = positive.getIfPresent(key);
        if (hit != null && hit.expires() > now) {
            metrics.memory.increment();
            return hit;
        }
        Long until = negative.getIfPresent(key);
        if (until != null && until > now) {
            metrics.negative.increment();
            throw new Failure(MISSING);
        }
        return null;
    }

    Cached disk(String key, long now) {
        try {
            var hit = repository.lookup(key);
            if (hit != null && hit.expires() > now) {
                var source = Source.saved(key);
                if (key.startsWith("id:") && !source.value().equals(hit.texture().owner())
                        || key.startsWith("user:")
                                && !source.value().equals(hit.texture().name())) {
                    throw new Failure(TEXTURE);
                }
                metrics.disk.increment();
                positive.put(key, hit);
                return hit;
            }
        } catch (Failure e) {
            metrics.failures.increment();
        }
        metrics.misses.increment();
        return null;
    }

    void remember(String key, Texture t, long now) {
        long fresh = now + cfg.ttl() * 1000L;
        var data = new Cached(t, fresh, fresh + cfg.stale() * 1000L);
        negative.invalidate(key);
        refreshBackoff.invalidate(key);
        positive.put(key, data);
        try {
            repository.cache(key, data);
        } catch (Failure e) {
            metrics.failures.increment();
        }
    }

    void defer(String key, long now) {
        refreshBackoff.put(key, now + cfg.negative() * 1000L);
    }

    boolean retryAllowed(String key, long now) {
        Long until = refreshBackoff.getIfPresent(key);
        return until == null || until <= now;
    }

    void absent(String key, long now) {
        negative.put(key, now + cfg.negative() * 1000L);
    }

    void invalidate(String key) {
        repository.invalidate(key);
        positive.invalidate(key);
        negative.invalidate(key);
        refreshBackoff.invalidate(key);
    }
}
