package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;
import static dev.leafskins.TextureValidator.*;

import com.google.gson.*;

import org.apache.hc.client5.http.*;
import org.apache.hc.client5.http.classic.methods.*;
import org.apache.hc.client5.http.config.*;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.client5.http.impl.classic.*;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.util.Timeout;

import java.io.*;
import java.net.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

final class NetworkProvider implements SkinProvider, AutoCloseable {
    private final ConfigurationService.Infrastructure cfg;
    private final TextureValidator validator;
    private final Map<String, RateLimiter> limits = new TreeMap<>();
    private final CloseableHttpClient client;
    private final CheckedDns dns;
    private final ConcurrentMap<String, CompletableFuture<Texture>> sessions =
            new ConcurrentHashMap<>();
    // At most one live cancellation per admitted provider call. Remove cancelled tasks immediately.
    private final ScheduledThreadPoolExecutor timer =
            new ScheduledThreadPoolExecutor(
                    1, Thread.ofPlatform().daemon().name("leafskins-timeout").factory());

    NetworkProvider(ConfigurationService.Infrastructure cfg, TextureValidator validator) {
        this.cfg = cfg;
        this.validator = validator;
        cfg.providers()
                .forEach((k, v) -> limits.put(k, new RateLimiter(v, System::currentTimeMillis)));
        timer.setRemoveOnCancelPolicy(true);
        dns = new CheckedDns(cfg.connect(), InetAddress::getAllByName);
        var manager =
                PoolingHttpClientConnectionManagerBuilder.create()
                        .setMaxConnTotal(Math.min(cfg.jobs(), 64))
                        .setMaxConnPerRoute(32)
                        .setDefaultConnectionConfig(
                                ConnectionConfig.custom()
                                        .setConnectTimeout(Timeout.ofMilliseconds(cfg.connect()))
                                        .setSocketTimeout(Timeout.ofMilliseconds(cfg.request()))
                                        .build())
                        .setDnsResolver(dns)
                        .build();
        client =
                HttpClients.custom()
                        .setConnectionManager(manager)
                        .disableRedirectHandling()
                        .disableAutomaticRetries()
                        .disableCookieManagement()
                        .disableContentCompression()
                        .disableAuthCaching()
                        .setUserAgent("LeafSkins/1.0")
                        .build();
    }

    String status() {
        var s = new StringJoiner(" | ");
        limits.forEach((k, v) -> s.add(k + " " + v.status()));
        return s.toString();
    }

    static long retryAfter(String value, long now) {
        try {
            if (value.matches("[0-9]{1,12}"))
                return Math.min(86400000L, Long.parseLong(value) * 1000L);
            return Math.clamp(
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                                    .toInstant()
                                    .toEpochMilli()
                            - now,
                    0L,
                    86400000L);
        } catch (RuntimeException e) {
            return 0;
        }
    }

    static Failure classify(int code, long wait) {
        return new Failure(
                switch (code) {
                    case 204, 404 -> MISSING;
                    case 401, 403 -> AUTH;
                    case 408, 504 -> TIMEOUT;
                    case 429 -> LIMITED;
                    default -> code >= 500 ? UNAVAILABLE : INVALID;
                },
                wait);
    }

    private byte[] request(HttpUriRequestBase req, Deadline deadline, int max) {
        long ms = Math.min(deadline.left(), cfg.request());
        req.setConfig(
                RequestConfig.custom()
                        .setConnectionRequestTimeout(Timeout.ofMilliseconds(ms))
                        .setResponseTimeout(Timeout.ofMilliseconds(ms))
                        .build());
        var abort = timer.schedule(() -> req.cancel(), ms, TimeUnit.MILLISECONDS);
        try {
            byte[] result =
                    client.execute(
                            req,
                            response -> {
                                if (response.getCode() != 200) {
                                    var header = response.getFirstHeader("Retry-After");
                                    Failure f =
                                            classify(
                                                    response.getCode(),
                                                    header == null
                                                            ? 0
                                                            : retryAfter(
                                                                    header.getValue(),
                                                                    System.currentTimeMillis()));
                                    req.cancel();
                                    throw f;
                                }
                                var entity = response.getEntity();
                                if (entity == null
                                        || entity.getContentLength() > max
                                        || entity.getContentEncoding() != null) {
                                    req.cancel();
                                    throw new Failure(INVALID);
                                }
                                byte[] bytes = entity.getContent().readNBytes(max + 1);
                                if (bytes.length > max) {
                                    req.cancel();
                                    throw new Failure(INVALID);
                                }
                                return bytes;
                            });
            deadline.left();
            if (req.isCancelled()) throw new Failure(TIMEOUT);
            return result;
        } catch (IOException e) {
            throw new Failure(
                    req.isCancelled() || e instanceof InterruptedIOException
                            ? TIMEOUT
                            : UNAVAILABLE);
        } finally {
            abort.cancel(false);
        }
    }

    private <T> T attempt(String provider, Deadline deadline, Supplier<T> job) {
        for (int i = 0; ; i++) {
            deadline.left();
            try {
                return limits.get(provider).call(job);
            } catch (Failure f) {
                if (provider.equals("mineskin")
                        || i >= cfg.retries()
                        || f.kind != TIMEOUT
                                && f.kind != UNAVAILABLE
                                && (f.kind != LIMITED || f.retryAfter == 0)) throw f;
                long delay =
                        Math.max(
                                f.retryAfter,
                                (200L << i) + ThreadLocalRandom.current().nextLong(150));
                if (delay >= deadline.left()) throw f;
                try {
                    TimeUnit.MILLISECONDS.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Failure(TIMEOUT);
                }
            }
        }
    }

    private JsonObject get(String url, Deadline deadline) {
        return json(request(new HttpGet(url), deadline, 65536));
    }

    private Texture property(JsonObject data) {
        return validator.verify(string(data, "value"), string(data, "signature"));
    }

    @Override
    public Texture fetch(Source src, Deadline deadline) {
        try {
            if (src.url()) return image(src, deadline);
            String id =
                    src.key().startsWith("id:")
                            ? src.value()
                            : attempt(
                                    "mojang",
                                    deadline,
                                    () -> {
                                        var profile =
                                                get(
                                                        "https://api.mojang.com/users/profiles/minecraft/"
                                                                + src.value(),
                                                        deadline);
                                        if (!src.value().equalsIgnoreCase(string(profile, "name")))
                                            throw new Failure(TEXTURE);
                                        return Source.id(string(profile, "id"));
                                    });
            Texture texture = session(id, deadline);
            if (src.key().startsWith("user:") && !texture.name().equals(src.value()))
                throw new Failure(TEXTURE);
            return texture;
        } catch (Failure f) {
            throw f;
        } catch (RuntimeException e) {
            throw new Failure(TEXTURE);
        }
    }

    // Username and UUID requests may converge on the same session-service call.
    private Texture session(String id, Deadline deadline) {
        var mine = new CompletableFuture<Texture>();
        var existing = sessions.putIfAbsent(id, mine);
        if (existing != null) return SkinResolver.await(existing, deadline);
        try {
            var result =
                    attempt(
                            "session",
                            deadline,
                            () -> {
                                var profile =
                                        get(
                                                "https://sessionserver.mojang.com/session/minecraft/profile/"
                                                        + id
                                                        + "?unsigned=false",
                                                deadline);
                                if (!id.equals(Source.id(string(profile, "id"))))
                                    throw new Failure(TEXTURE);
                                var props = profile.getAsJsonArray("properties");
                                if (props == null || props.isEmpty()) throw new Failure(MISSING);
                                if (props.size() != 1) throw new Failure(TEXTURE);
                                var p = props.get(0).getAsJsonObject();
                                if (!"textures".equals(string(p, "name")))
                                    throw new Failure(TEXTURE);
                                var texture = property(p);
                                if (!texture.owner().equals(id)) throw new Failure(TEXTURE);
                                return texture;
                            });
            mine.complete(result);
            return result;
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            sessions.remove(id, mine);
        }
    }

    private Texture image(Source src, Deadline deadline) {
        if (src.image() == null) throw new Failure(INVALID);
        var uri = UrlPolicy.parse(src.image().toASCIIString(), cfg.hosts());
        byte[] png =
                attempt(
                        "image",
                        deadline,
                        () -> SkinPng.clean(request(new HttpGet(uri), deadline, SkinPng.LIMIT)));
        return attempt(
                "mineskin",
                deadline,
                () -> {
                    var body =
                            MultipartEntityBuilder.create()
                                    .addBinaryBody("file", png, ContentType.IMAGE_PNG, "skin.png")
                                    .addTextBody("visibility", "unlisted");
                    if (!src.model().equals("auto")) body.addTextBody("variant", src.model());
                    var post = new HttpPost("https://api.mineskin.org/v2/generate");
                    post.setHeader("Authorization", "Bearer " + System.getenv(cfg.keyEnv()));
                    post.setEntity(body.build());
                    var result = json(request(post, deadline, 65536));
                    var texture =
                            property(
                                    result.getAsJsonObject("skin")
                                            .getAsJsonObject("texture")
                                            .getAsJsonObject("data"));
                    if (!src.model().equals("auto") && !texture.model().equals(src.model()))
                        throw new Failure(TEXTURE);
                    return texture;
                });
    }

    @Override
    public void close() throws IOException {
        timer.shutdownNow();
        dns.close();
        client.close();
    }
}
