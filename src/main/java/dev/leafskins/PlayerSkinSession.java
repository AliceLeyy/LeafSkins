package dev.leafskins;

import java.util.UUID;

// Primary-thread state. Tokens are immutable and never carry a live Bukkit player.
final class PlayerSkinSession {
    record Token(UUID player, UUID session, long revision) {}

    final UUID player;
    final UUID session = UUID.randomUUID();
    final String name;
    final String originalValue, originalSignature;
    long revision, nextChange;
    String selection = "original";
    boolean connected = true;
    boolean cancellable;
    boolean guiPending;
    int pendingAttempt = -1;

    PlayerSkinSession(UUID player, String name, String value, String signature) {
        this.player = player;
        this.name = name;
        this.originalValue = value;
        this.originalSignature = signature;
    }

    Token next() {
        pendingAttempt = -1;
        guiPending = false;
        revision++;
        return token();
    }

    Token token() {
        return new Token(player, session, revision);
    }

    boolean current(Token token) {
        return connected
                && session.equals(token.session())
                && player.equals(token.player())
                && revision == token.revision();
    }

    void disconnect() {
        connected = false;
        revision++;
    }
}
