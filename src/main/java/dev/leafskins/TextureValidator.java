package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import com.github.benmanes.caffeine.cache.*;
import com.google.gson.*;
import com.google.gson.stream.*;

import java.io.*;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

final class TextureValidator {
    private final List<PublicKey> keys;

    private record Signed(String value, String signature) {}

    private final Cache<Signed, Texture> verified =
            Caffeine.newBuilder()
                    .executor(Runnable::run)
                    .maximumSize(512)
                    .expireAfterAccess(java.time.Duration.ofMinutes(10))
                    .build();

    TextureValidator(List<PublicKey> keys) {
        this.keys = List.copyOf(keys);
    }

    static TextureValidator production() throws Exception {
        var list = new ArrayList<PublicKey>();
        try (var in =
                new BufferedReader(
                        new InputStreamReader(
                                TextureValidator.class.getResourceAsStream("/profile.keys"),
                                StandardCharsets.US_ASCII))) {
            for (String line : in.lines().toList()) {
                list.add(
                        KeyFactory.getInstance("RSA")
                                .generatePublic(
                                        new X509EncodedKeySpec(Base64.getDecoder().decode(line))));
            }
        }
        if (list.isEmpty()) throw new IllegalStateException();
        return new TextureValidator(list);
    }

    static JsonObject json(byte[] data) {
        try {
            if (data.length > 65536) throw new Failure(TEXTURE);
            String text =
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
            try (JsonReader reader = new JsonReader(new StringReader(text))) {
                reader.setStrictness(Strictness.STRICT);
                var object = read(reader, 0).getAsJsonObject();
                if (reader.peek() != JsonToken.END_DOCUMENT) throw new Failure(TEXTURE);
                return object;
            }
        } catch (IOException | RuntimeException e) {
            throw new Failure(TEXTURE);
        }
    }

    private static JsonElement read(JsonReader r, int depth) throws IOException {
        if (depth > 10) throw new Failure(TEXTURE);
        return switch (r.peek()) {
            case BEGIN_OBJECT -> {
                var obj = new JsonObject();
                r.beginObject();
                while (r.hasNext()) {
                    String name = r.nextName();
                    if (obj.size() >= 64 || name.length() > 80 || obj.has(name))
                        throw new Failure(TEXTURE);
                    obj.add(name, read(r, depth + 1));
                }
                r.endObject();
                yield obj;
            }
            case BEGIN_ARRAY -> {
                var a = new JsonArray();
                r.beginArray();
                while (r.hasNext()) {
                    if (a.size() >= 64) throw new Failure(TEXTURE);
                    a.add(read(r, depth + 1));
                }
                r.endArray();
                yield a;
            }
            case STRING -> {
                String s = r.nextString();
                if (s.length() > 16384) throw new Failure(TEXTURE);
                yield new JsonPrimitive(s);
            }
            case NUMBER -> {
                String n = r.nextString();
                if (n.length() > 32) throw new Failure(TEXTURE);
                yield new JsonPrimitive(new java.math.BigDecimal(n));
            }
            case BOOLEAN -> new JsonPrimitive(r.nextBoolean());
            case NULL -> {
                r.nextNull();
                yield JsonNull.INSTANCE;
            }
            default -> throw new Failure(TEXTURE);
        };
    }

    static String string(JsonObject obj, String key) {
        if (obj == null || !(obj.get(key) instanceof JsonPrimitive p) || !p.isString())
            throw new Failure(TEXTURE);
        return p.getAsString();
    }

    Texture verify(String value, String sig) {
        if (value == null || value.length() > 16384 || sig == null || sig.length() > 1024)
            throw new Failure(TEXTURE);
        return verified.get(new Signed(value, sig), key -> decode(key.value(), key.signature()));
    }

    private Texture decode(String value, String sig) {
        try {
            byte[] signature = Base64.getDecoder().decode(sig);
            boolean trusted = false;
            for (var key : keys) {
                Signature verifier = Signature.getInstance("SHA1withRSA");
                verifier.initVerify(key);
                verifier.update(value.getBytes(StandardCharsets.UTF_8));
                if (verifier.verify(signature)) {
                    trusted = true;
                    break;
                }
            }
            if (!trusted) throw new Failure(TEXTURE);
            var root = json(Base64.getDecoder().decode(value));
            String id = Source.id(string(root, "profileId"));
            String name = Source.name(string(root, "profileName"));
            if (!root.getAsJsonPrimitive("timestamp").isNumber()
                    || root.get("timestamp").getAsLong() < 1) throw new Failure(TEXTURE);
            JsonObject textures = root.getAsJsonObject("textures");
            for (var entry : textures.entrySet()) {
                if (!Set.of("SKIN", "CAPE", "ELYTRA").contains(entry.getKey()))
                    throw new Failure(TEXTURE);
                String url = string(entry.getValue().getAsJsonObject(), "url");
                if (!url.matches("https?://textures[.]minecraft[.]net/texture/[a-f0-9]{40,64}"))
                    throw new Failure(TEXTURE);
            }
            if (!textures.has("SKIN")) throw new Failure(MISSING);
            var skin = textures.getAsJsonObject("SKIN");
            var meta = skin.getAsJsonObject("metadata");
            String model = meta != null && meta.has("model") ? string(meta, "model") : "classic";
            if (!Set.of("classic", "slim").contains(model)) throw new Failure(TEXTURE);
            String hash = URI.create(string(skin, "url")).getPath().substring(9);
            return new Texture(value, sig, id, name, hash, model, Source.hash(value));
        } catch (Failure e) {
            if (e.kind == MISSING) throw e;
            throw new Failure(TEXTURE);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new Failure(TEXTURE);
        }
    }
}
