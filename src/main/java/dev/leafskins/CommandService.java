package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;
import static dev.leafskins.Failure.require;
import static dev.leafskins.SkinApplicationService.Action.*;

import io.papermc.paper.command.brigadier.*;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.*;

final class CommandService implements BasicCommand {
    private static final List<String> USER =
            List.of(
                    "set", "uuid", "url", "select", "reset", "refresh", "random", "list", "info",
                    "help", "gui");
    private static final List<String> ADMIN =
            List.of(
                    "set",
                    "reset",
                    "create",
                    "delete",
                    "inspect",
                    "cache",
                    "provider",
                    "reload",
                    "debug",
                    "help");
    private final LeafSkins plugin;
    private final boolean admin;

    CommandService(LeafSkins plugin, boolean admin) {
        this.plugin = plugin;
        this.admin = admin;
    }

    private String permission(String verb) {
        return "leafskins." + (admin ? "admin." : "") + verb;
    }

    private List<String> commands() {
        return admin ? ADMIN : USER;
    }

    @Override
    public boolean canUse(CommandSender sender) {
        return commands().stream().anyMatch(v -> sender.hasPermission(permission(v)));
    }

    private static boolean visible(CommandSender sender, Player target) {
        return target != null
                && target.isConnected()
                && (!(sender instanceof Player p) || p.canSee(target));
    }

    static String label(Source source) {
        return (source.named() ? "@" : "") + source.value();
    }

    @Override
    public Collection<String> suggest(CommandSourceStack stack, String[] args) {
        if (!Bukkit.isPrimaryThread()) return List.of();
        var sender = stack.getSender();
        var choices = new ArrayList<String>();
        if (args.length <= 1) {
            for (String cmd : commands())
                if (sender.hasPermission(permission(cmd))) choices.add(cmd);
        } else if (plugin.config != null
                && commands().contains(args[0])
                && sender.hasPermission(permission(args[0]))) {
            if (args.length == 2) {
                if (admin && Set.of("set", "reset", "inspect").contains(args[0])
                        || !admin && args[0].equals("set")) {
                    for (var p : Bukkit.getOnlinePlayers())
                        if (visible(sender, p)) choices.add(p.getName());
                }
                if (args[0].equals(admin ? "delete" : "select")) choices.addAll(plugin.names);
                if (admin && args[0].equals("cache"))
                    choices.addAll(List.of("stats", "invalidate"));
                if (admin && args[0].equals("provider")) choices.add("status");
            } else if (args.length == 3) {
                if (admin && Set.of("set", "create").contains(args[0]))
                    plugin.names.forEach(n -> choices.add("@" + n));
                if (!admin && args[0].equals("url"))
                    choices.addAll(List.of("classic", "slim", "auto"));
            }
        }
        String prefix = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        return choices.stream()
                .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix))
                .limit(60)
                .toList();
    }

    @Override
    public void execute(CommandSourceStack stack, String[] args) {
        LeafSkinAdapter.primary();
        var sender = stack.getSender();
        String cmd = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        try {
            if (!commands().contains(cmd)) {
                plugin.tell(sender, "usage", "");
                return;
            }
            if (!sender.hasPermission(permission(cmd))) throw new Failure(DENIED);
            if (admin && cmd.equals("reload")) {
                require(args.length == 1);
                plugin.reload(sender);
                return;
            }
            if (plugin.config == null) {
                plugin.tell(sender, "ready", "");
                return;
            }
            if (cmd.equals("help")) {
                plugin.tell(sender, admin ? "admin" : "help", "");
                return;
            }
            if (admin) manage(sender, cmd, args);
            else if (sender instanceof Player p) player(p, cmd, args);
            else plugin.tell(sender, "player", "");
        } catch (RuntimeException e) {
            plugin.error(sender, e);
        }
    }

    private void player(Player p, String cmd, String[] args) {
        var c = plugin.config;
        require(
                switch (cmd) {
                    case "set", "uuid", "select" -> args.length == 2;
                    case "url" -> args.length == 2 || args.length == 3;
                    default -> args.length == 1;
                });
        switch (cmd) {
            case "random" -> plugin.players.request(p, p, RANDOM, null);
            case "reset" -> plugin.players.request(p, p, RESET, null);
            case "refresh" -> plugin.players.request(p, p, REFRESH, null);
            case "info" -> plugin.tell(p, "info", plugin.players.info(p));
            case "list" -> {
                var choices = new ArrayList<>(plugin.names);
                c.defaults().forEach(d -> choices.add(label(d)));
                plugin.tell(p, choices.isEmpty() ? "empty" : "list", String.join(", ", choices));
            }
            case "gui" -> {
                if (!c.gui()) throw new Failure(DENIED);
                plugin.menus.open(p);
            }
            default -> {
                Source src =
                        switch (cmd) {
                            case "set" -> Source.account(Source.name(args[1]));
                            case "uuid" -> Source.account(Source.id(args[1]));
                            case "url" ->
                                    Source.url(
                                            args[1],
                                            args.length == 3 ? args[2] : "auto",
                                            c.infra().hosts());
                            case "select" -> Source.named(args[1]);
                            default -> throw new Failure(INVALID);
                        };
                plugin.players.request(p, p, SELECT, src);
            }
        }
    }

    private void manage(CommandSender sender, String cmd, String[] args) {
        var hosts = plugin.config.infra().hosts();
        switch (cmd) {
            case "set", "reset", "inspect" -> {
                require(args.length == (cmd.equals("set") ? 3 : 2));
                var target = Bukkit.getPlayerExact(args[1]);
                if (!visible(sender, target)) throw new Failure(MISSING);
                if (cmd.equals("inspect")) plugin.tell(sender, "info", plugin.players.info(target));
                else if (cmd.equals("reset"))
                    plugin.players.request(target, sender, ADMIN_RESET, null);
                else
                    plugin.players.request(target, sender, ADMIN_SET, Source.input(args[2], hosts));
            }
            case "create", "delete" -> {
                require(args.length == (cmd.equals("create") ? 3 : 2));
                plugin.edit(
                        sender,
                        Source.name(args[1]),
                        args.length == 3 ? Source.input(args[2], hosts) : null);
            }
            case "cache" -> {
                if (args.length == 2 && args[1].equals("stats"))
                    plugin.tell(sender, "info", plugin.stats());
                else {
                    require(args.length == 3 && args[1].equals("invalidate"));
                    if (!sender.hasPermission("leafskins.admin.invalidate"))
                        throw new Failure(DENIED);
                    var src = Source.input(args[2], hosts);
                    require(!src.named());
                    plugin.invalidate(sender, src);
                }
            }
            case "provider" -> {
                require(args.length == 2 && args[1].equals("status"));
                plugin.tell(sender, "info", plugin.runtime.network().status());
            }
            case "debug" -> {
                require(args.length == 1);
                plugin.tell(
                        sender,
                        "info",
                        "debug="
                                + plugin.config.debug()
                                + " "
                                + plugin.stats()
                                + " "
                                + plugin.runtime.network().status());
            }
            default -> throw new Failure(INVALID);
        }
    }
}
