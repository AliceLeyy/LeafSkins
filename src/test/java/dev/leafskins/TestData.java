package dev.leafskins;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

final class TestData {
    // Ephemeral unit test trust root only. Production always reads the Mojang public keys.
    static final KeyPair pair;
    static final TextureValidator validator;
    static final String OWNER = "1".repeat(32);
    static final String HASH = "b".repeat(64);

    static {
        try {
            pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
            validator = new TextureValidator(List.of(pair.getPublic()));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    static String payload(String name) {
        return """
        {"profileId":"%s","profileName":"%s","timestamp":123,
         "textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/%s","metadata":{"model":"slim"}}}}
        """
                .formatted(OWNER, name, HASH);
    }

    static Texture verify(String json) {
        try {
            String value =
                    Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
            Signature signature = Signature.getInstance("SHA1withRSA");
            signature.initSign(pair.getPrivate());
            signature.update(value.getBytes(StandardCharsets.UTF_8));
            return validator.verify(value, Base64.getEncoder().encodeToString(signature.sign()));
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }

    static Texture skin(String name) {
        return verify(payload(name));
    }

    static void fails(Failure.Kind kind, org.junit.jupiter.api.function.Executable call) {
        assertEquals(kind, assertThrows(Failure.class, call).kind);
    }
}
