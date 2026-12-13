package dev.leafskins;

import static dev.leafskins.Failure.require;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

record Source(String key, URI image, String model) {
    static String hash(String text) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static String name(String s) {
        require(s.matches("[a-zA-Z0-9_]{1,16}"));
        return s.toLowerCase(Locale.ROOT);
    }

    static String id(String s) {
        require(s.matches("(?i)[0-9a-f]{32}|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"));
        return s.replace("-", "").toLowerCase(Locale.ROOT);
    }

    static Source account(String s) {
        return new Source(s.length() > 16 ? "id:" + id(s) : "user:" + name(s), null, null);
    }

    static Source named(String s) {
        return new Source("named:" + name(s), null, null);
    }

    static Source url(String s, String model, Set<String> hosts) {
        require(Set.of("classic", "slim", "auto").contains(model));
        URI uri = UrlPolicy.parse(s, hosts);
        return new Source("url:" + hash(uri.toASCIIString() + "#" + model), uri, model);
    }

    static Source input(String s, Set<String> hosts) {
        if (s.startsWith("https://")) return url(s, "auto", hosts);
        if (s.startsWith("@")) return named(s.substring(1));
        return account(s);
    }

    static Source saved(String key) {
        require(
                key.matches(
                        "user:[a-z0-9_]{1,16}|id:[a-f0-9]{32}|named:[a-z0-9_]{1,16}|url:[a-f0-9]{64}"));
        return new Source(key, null, null);
    }

    String permission() {
        if (named()) return "leafskins.select";
        if (url()) return "leafskins.url";
        return key.startsWith("id:") ? "leafskins.uuid" : "leafskins.set";
    }

    boolean named() {
        return key.startsWith("named:");
    }

    boolean url() {
        return key.startsWith("url:");
    }

    String value() {
        return key.substring(key.indexOf(':') + 1);
    }

    @Override
    public String toString() {
        return key;
    }
}
