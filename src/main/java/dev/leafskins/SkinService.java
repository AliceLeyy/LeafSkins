package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import dev.leafskins.ConfigurationService.Config;
import dev.leafskins.SkinRepository.Preference;

import java.util.concurrent.ThreadLocalRandom;

final class SkinService {
    // Reset/fallback clears the preference but still has a policy source to recheck.
    record Choice(
            Source source, Texture texture, Source policySource, boolean authenticatedOriginal) {
        Choice(Source source, Texture texture) {
            this(source, texture, source, false);
        }
    }

    private final TextureValidator validator;
    private final SkinResolver resolver;

    SkinService(TextureValidator validator, SkinResolver resolver) {
        this.validator = validator;
        this.resolver = resolver;
    }

    static Source pick(Config c, boolean random) {
        var list = c.defaults();
        if (list.isEmpty()) throw new Failure(MISSING);
        return list.get(random ? ThreadLocalRandom.current().nextInt(list.size()) : 0);
    }

    Texture resolve(Config c, Source src, boolean force, boolean access, Deadline deadline) {
        c.allow(src, null, access);
        var t = resolver.resolve(src, force, deadline);
        c.allow(src, t, access);
        return t;
    }

    Choice restore(
            Config c,
            PlayerSkinSession session,
            Preference pref,
            boolean online,
            boolean refresh,
            boolean access,
            Deadline deadline) {
        if (pref != null) {
            try {
                var src = pref.source();
                c.allow(src, pref.texture(), access);
                if (!refresh || src.url()) return new Choice(src, pref.texture());
                return new Choice(src, resolve(c, src, true, access, deadline));
            } catch (Failure e) {
                if (refresh || e.kind != DENIED) throw e;
            }
        }
        Texture original = null;
        if (session.originalSignature != null) {
            try {
                original = validator.verify(session.originalValue, session.originalSignature);
            } catch (Failure ignored) {
                /* Untrusted or absent join texture. */
            }
        }
        // The signed owner can differ from the wearer. Only direct online authentication
        // of the same UUID qualifies for the original-owner policy exception.
        boolean ownSigned =
                original != null && original.owner().equals(Source.id(session.player.toString()));
        try {
            if (original != null && !refresh && (ownSigned || !online)) {
                c.allow(null, original, access || online && ownSigned);
                return new Choice(null, original, null, online && ownSigned);
            }
            Source own =
                    online || ownSigned
                            ? Source.account(session.player.toString())
                            : Source.account(Source.name(session.name));
            return new Choice(
                    null, resolve(c, own, refresh, online || access, deadline), own, online);
        } catch (Failure e) {
            boolean absent = e.kind == MISSING || e.kind == INVALID || e.kind == DENIED;
            if (!absent && (refresh || c.defaults().isEmpty())) throw e;
            if (c.defaults().isEmpty()) return new Choice(null, null);
            var fallback = pick(c, c.random());
            return new Choice(null, resolve(c, fallback, false, access, deadline), fallback, false);
        }
    }
}
