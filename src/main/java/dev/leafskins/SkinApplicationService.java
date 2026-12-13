package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import dev.leafskins.ConfigurationService.Config;
import dev.leafskins.PlayerSkinSession.Token;
import dev.leafskins.SkinRepository.Preference;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.*;

final class SkinApplicationService {
    enum Action {
        JOIN,
        SELECT,
        REFRESH,
        RESET
    }

    private final LeafSkins plugin;
    private final LeafSkinAdapter adapter = new LeafSkinAdapter();
    private final Map<UUID, PlayerSkinSession> sessions = new HashMap<>();
    private final Set<UUID> applying = new HashSet<>();

    SkinApplicationService(LeafSkins plugin) {
        this.plugin = plugin;
    }

    void join(Player p) {
        var session = adapter.capture(p);
        var old = sessions.put(session.player, session);
        if (old != null) old.disconnect();
        if (plugin.config != null) request(p, null, Action.JOIN, null);
    }

    void quit(Player player) {
        var session = sessions.remove(player.getUniqueId());
        if (session != null) session.disconnect();
    }

    void clear() {
        sessions.values().forEach(PlayerSkinSession::disconnect);
        sessions.clear();
    }

    void invalidate() {
        sessions.values()
                .forEach(
                        s -> {
                            s.next();
                            s.cancellable = false;
                        });
    }

    String info(Player p) {
        var session = sessions.get(p.getUniqueId());
        return session == null ? "-" : session.selection;
    }

    private boolean valid(Config config, Token token) {
        var session = sessions.get(token.player());
        if (plugin.running && plugin.config == config && session != null && session.current(token))
            return true;
        plugin.metrics.discarded.increment();
        return false;
    }

    void request(Player player, CommandSender sender, Action action, Source source) {
        LeafSkinAdapter.primary();
        var c = plugin.config;
        var s = sessions.get(player.getUniqueId());
        if (s == null || applying.contains(s.player) || plugin.overloaded()) {
            plugin.metrics.rejected.increment();
            if (sender != null) plugin.tell(sender, "BUSY", "");
            return;
        }
        boolean admin = sender != null && sender != player;
        boolean access =
                player.hasPermission("leafskins.protected")
                        || admin && sender.hasPermission("leafskins.protected");
        if (source != null) c.allow(source, null, access);
        long now = System.nanoTime();
        if (!admin && sender != null && !player.hasPermission("leafskins.bypass.cooldown")) {
            if (s.nextChange != 0
                    && s.nextChange - now > 0
                    && !(action == Action.RESET && s.cancellable)) {
                plugin.tell(
                        sender, "cooldown", Long.toString((s.nextChange - now) / 1000000000L + 1));
                return;
            }
            s.nextChange = now + c.cooldown() * 1000000000L;
        }
        var token = s.next();
        s.cancellable = action == Action.SELECT || action == Action.REFRESH;
        boolean online = Bukkit.getOnlineMode();
        Deadline deadline = Deadline.after(c.infra().deadline());
        var rt = plugin.runtime;
        Runnable start =
                () -> {
                    try {
                        Preference pref =
                                action == Action.JOIN || action == Action.REFRESH
                                        ? rt.db().read(s.player)
                                        : null;
                        if (!plugin.jobs.submit(
                                () -> {
                                    try {
                                        SkinService.Choice choice =
                                                action == Action.SELECT
                                                        ? new SkinService.Choice(
                                                                source,
                                                                rt.skins()
                                                                        .resolve(
                                                                                c, source, false,
                                                                                access, deadline))
                                                        : rt.skins()
                                                                .restore(
                                                                        c,
                                                                        s,
                                                                        pref,
                                                                        online,
                                                                        action == Action.REFRESH,
                                                                        access,
                                                                        deadline);
                                        deadline.left();
                                        plugin.main(
                                                () -> finish(c, token, sender, action, choice, 0));
                                    } catch (RuntimeException e) {
                                        fail(c, token, sender, e);
                                    }
                                })) throw new Failure(BUSY);
                    } catch (RuntimeException e) {
                        fail(c, token, sender, e);
                    }
                };
        if (action == Action.JOIN || action == Action.REFRESH) {
            if (!plugin.jobs.serial(start)) {
                s.cancellable = false;
                plugin.error(sender, new Failure(BUSY));
            }
        } else start.run();
    }

    private void fail(Config c, Token token, CommandSender sender, RuntimeException e) {
        plugin.main(
                () -> {
                    if (valid(c, token)) {
                        sessions.get(token.player()).cancellable = false;
                        plugin.error(sender, e);
                    }
                });
    }

    private void finish(
            Config c,
            Token token,
            CommandSender sender,
            Action action,
            SkinService.Choice choice,
            int attempt) {
        LeafSkinAdapter.primary();
        if (!valid(c, token)) return;
        var player = Bukkit.getPlayer(token.player());
        if (player == null || !player.isConnected()) return;
        long start = System.nanoTime();
        boolean deferred = false;
        applying.add(token.player());
        try {
            if (choice.source() != null) {
                boolean access =
                        player.hasPermission("leafskins.protected")
                                || sender != null
                                        && sender != player
                                        && sender.hasPermission("leafskins.protected");
                c.allow(choice.source(), choice.texture(), access);
            }
            if (adapter.apply(player, choice.texture()) == ClientRefreshService.Plan.DEFER) {
                if (attempt >= 12) throw new Failure(UNSAFE);
                deferred =
                        plugin.later(
                                () -> finish(c, token, sender, action, choice, attempt + 1), 20L);
                if (!deferred) throw new Failure(BUSY);
                return;
            }
            if (!valid(c, token) || !player.isConnected()) return;
            var session = sessions.get(token.player());
            session.selection =
                    (choice.source() == null
                                    ? "original/default"
                                    : choice.source().url() ? "url" : choice.source().key())
                            + (choice.texture() == null
                                    ? ""
                                    : " (" + choice.texture().model() + ")");
            if (action == Action.JOIN) return;
            var pref =
                    choice.source() == null
                            ? null
                            : new Preference(choice.source(), choice.texture());
            var db = plugin.runtime.db();
            if (!plugin.jobs.serial(
                    () -> {
                        try {
                            db.save(token.player(), pref);
                            plugin.main(
                                    () -> {
                                        if (valid(c, token)) plugin.tell(sender, "applied", "");
                                    });
                        } catch (RuntimeException e) {
                            plugin.metrics.failures.increment();
                            plugin.main(
                                    () -> {
                                        if (valid(c, token)) plugin.tell(sender, "unsaved", "");
                                    });
                        }
                    })) plugin.tell(sender, "unsaved", "");
        } catch (RuntimeException e) {
            plugin.error(sender, e);
        } finally {
            var session = sessions.get(token.player());
            if (!deferred && session != null && session.current(token)) session.cancellable = false;
            applying.remove(token.player());
            plugin.metrics.apply.record(start);
        }
    }
}
