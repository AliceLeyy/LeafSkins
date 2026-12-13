package dev.leafskins;

final class Failure extends RuntimeException {
    enum Kind {
        MISSING,
        INVALID,
        LIMITED,
        UNAVAILABLE,
        TIMEOUT,
        TEXTURE,
        AUTH,
        INTERNAL,
        BUSY,
        STORAGE,
        DENIED,
        UNSAFE
    }

    final Kind kind;
    final long retryAfter;

    Failure(Kind kind) {
        this(kind, 0);
    }

    Failure(Kind kind, long retryAfter) {
        super(kind.name(), null, false, false);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    static void require(boolean condition) {
        if (!condition) throw new Failure(Kind.INVALID);
    }

    static Kind classify(Throwable error) {
        return error instanceof Failure f ? f.kind : Kind.INTERNAL;
    }
}
