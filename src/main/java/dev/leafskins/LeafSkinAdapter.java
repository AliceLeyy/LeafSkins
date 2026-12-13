package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import com.destroystokyo.paper.profile.ProfileProperty;

import io.papermc.paper.ServerBuildInfo;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * The sole 26.3 profile boundary. Leaf itself owns viewer visibility, listing and entity tracking.
 */
final class LeafSkinAdapter {
    static boolean supported() {
        var build = ServerBuildInfo.buildInfo();
        return build.brandId().equals(ServerBuildInfo.BRAND_LEAF_ID)
                && build.minecraftVersionId().equals("26.3");
    }

    static void primary() {
        if (!Bukkit.isPrimaryThread()) throw new IllegalStateException();
    }

    PlayerSkinSession capture(Player p) {
        primary();
        var properties =
                p.getPlayerProfile().getProperties().stream()
                        .filter(v -> v.getName().equals("textures"))
                        .toList();
        var prop = properties.size() == 1 ? properties.getFirst() : null;
        return new PlayerSkinSession(
                p.getUniqueId(),
                p.getName(),
                prop == null ? null : prop.getValue(),
                prop == null ? null : prop.getSignature());
    }

    ClientRefreshService.Plan apply(Player p, Texture texture) {
        primary();
        var profile = p.getPlayerProfile();
        if (!p.isConnected()
                || !p.getUniqueId().equals(profile.getId())
                || !p.getName().equals(profile.getName())) throw new Failure(UNSAFE);
        var property =
                texture == null
                        ? null
                        : new ProfileProperty("textures", texture.value(), texture.signature());
        var current =
                profile.getProperties().stream()
                        .filter(v -> v.getName().equals("textures"))
                        .toList();
        boolean same =
                property == null
                        ? current.isEmpty()
                        : current.size() == 1 && property.equals(current.getFirst());
        var plan = ClientRefreshService.plan(same, ClientRefreshService.unsafe(p));
        if (plan == ClientRefreshService.Plan.LEAF_VISIBLE_VIEWERS) {
            if (property == null) profile.removeProperty("textures");
            else profile.setProperty(property);
            p.setPlayerProfile(profile);
        }
        return plan;
    }
}
