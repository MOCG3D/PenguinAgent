package agent.spigot.inventory;

import java.net.URI;
import java.net.URL;

/** 玩家皮肤快照（原 KT data class；capture/fromProfile/fromUrl 伴生方法 → Java static）。 */
public final class ServerSkinProfile {
    public final String textureUrl;
    public final boolean slim;

    public ServerSkinProfile(String textureUrl, boolean slim) {
        this.textureUrl = textureUrl;
        this.slim = slim;
    }

    public String getTextureUrl() { return textureUrl; }
    public boolean getSlim() { return slim; }
    public boolean isSlim() { return slim; }

    /** 从在线玩家抓取皮肤（反射兼容多版本 profile API）。 */
    public static ServerSkinProfile capture(org.bukkit.entity.Player player) {
        Object profile = null;
        try {
            profile = org.bukkit.OfflinePlayer.class.getMethod("getPlayerProfile").invoke(player);
        } catch (Throwable ignored) { }
        if (profile == null) {
            try {
                profile = player.getClass().getMethod("getPlayerProfile").invoke(player);
            } catch (Throwable ignored) { }
        }
        ServerSkinProfile fromProfile = fromProfile(profile);
        if (fromProfile != null) return fromProfile;
        return fromUrl(agent.spigot.onlinelist.SkinResolver.INSTANCE.resolve(player), false);
    }

    public static ServerSkinProfile fromProfile(Object profile) {
        try {
            if (profile == null) return null;
            Object textures = profile.getClass().getMethod("getTextures").invoke(profile);
            if (textures == null) return null;
            Object skinObject = textures.getClass().getMethod("getSkin").invoke(textures);
            if (!(skinObject instanceof URL)) return null;
            Object model = textures.getClass().getMethod("getSkinModel").invoke(textures);
            boolean slim = model != null && "SLIM".equalsIgnoreCase(model.toString());
            return fromUrl(skinObject.toString(), slim);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static ServerSkinProfile fromUrl(String raw, boolean slim) {
        try {
            if (raw == null || raw.trim().isEmpty() || raw.length() > 2048) return null;
            URI uri = URI.create(raw);
            // DNS and every redirect are validated by SkinSources on the worker, never on the tick thread.
            if (uri.getHost() == null || uri.getHost().isEmpty()
                || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getPort() < -1 || uri.getPort() > 65535
                || (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))) {
                return null;
            }
            return new ServerSkinProfile(
                raw.replace("http://textures.minecraft.net/", "https://textures.minecraft.net/"), slim);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
