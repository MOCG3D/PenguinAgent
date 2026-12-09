package agent.spigot.onlinelist;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** 当前服务端材质优先：URL、Bukkit/Paper profile、Authlib record 和 SR 属性均可读取（原 KT object）。 */
public final class SkinResolver {
    private SkinResolver() { }

    @SuppressWarnings("unchecked")
    public static Object call(Object target, String name, Object... args) {
        if (target == null) return null;
        for (Method candidate : target.getClass().getMethods()) {
            if (!candidate.getName().equals(name)) continue;
            if (candidate.getParameterCount() != args.length) continue;
            boolean assignable = true;
            for (int i = 0; i < candidate.getParameterTypes().length; i++) {
                if (args[i] != null && !candidate.getParameterTypes()[i].isAssignableFrom(args[i].getClass())) {
                    assignable = false;
                    break;
                }
            }
            if (!assignable) continue;
            try {
                return candidate.invoke(target, args);
            } catch (IllegalAccessException ignored) {
                try {
                    candidate.setAccessible(true);
                    return candidate.invoke(target, args);
                } catch (Throwable ignored2) {
                    return null;
                }
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    public static String resolve(org.bukkit.entity.Player player) {
        Object profile = call(player, "getPlayerProfile");
        if (profile == null) profile = call(player, "getProfile");
        String fromTextures = textureUrl(call(call(profile, "getTextures"), "getSkin"));
        if (fromTextures != null) return fromTextures;
        String fromProps = properties(profile);
        if (fromProps != null) return fromProps;
        // ChangeSkin/皮肤插件若更新 Authlib profile，此通道可直接读取，不依赖额外插件。
        String fromGetProfile = properties(call(player, "getProfile"));
        if (fromGetProfile != null) return fromGetProfile;
        String fromPapi = papi(player);
        return fromPapi;
    }

    /** SR 存储可能做 IO，只从皮肤工作线程调用。 */
    public static String pluginTexture(java.util.UUID uuid, String name) {
        try {
            Class<?> cls = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
            Object api = cls.getMethod("get").invoke(null);
            Object store = call(api, "getPlayerStorage");
            Object property = call(store, "getSkinOfPlayer", uuid);
            String direct = textureUrl(property);
            if (direct != null) return direct;
            Object id = call(store, "getSkinIdOfPlayer", uuid);
            Object unwrapped = id instanceof Optional ? ((Optional<?>) id).orElse(null) : id;
            Object skins = call(api, "getSkinStorage");
            Object data = null;
            if (unwrapped != null) {
                data = call(skins, "findSkinData", unwrapped);
                if (data == null) data = call(skins, "getSkinDataByIdentifier", unwrapped);
            }
            return textureUrl(data);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String properties(Object profile) {
        Object props = call(profile, "getProperties");
        if (props == null) return null;
        Object entries;
        if (props instanceof Collection) entries = props;
        else entries = call(props, "get", "textures");
        if (!(entries instanceof Collection)) return null;
        for (Object p : (Collection<?>) entries) {
            if (p == null) continue;
            Object name = call(p, "getName");
            if (name == null) name = call(p, "name");
            if (name != null && !"textures".equals(name)) continue;
            String url = textureUrl(firstNonNull(call(p, "getValue"), call(p, "value")));
            if (url != null) return url;
        }
        return null;
    }

    private static String papi(org.bukkit.entity.Player player) {
        try {
            Class<?> cls = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
            for (Method method : cls.getMethods()) {
                if (method.getName().equals("setPlaceholders") && method.getParameterCount() == 2
                    && method.getParameterTypes()[0].isAssignableFrom(player.getClass())) {
                    return textureUrl(method.invoke(null, player, "%skinsrestorer_texture_url_or_empty%"));
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 可独立回归测试的材质转换，绝不把 CAPE url 当作皮肤。 */
    public static String textureUrl(Object value) { return textureUrl(value, 0); }

    public static String textureUrl(Object value, int depth) {
        if (value == null || depth > 5) return null;
        if (value instanceof Optional) return textureUrl(((Optional<?>) value).orElse(null), depth + 1);
        if (value instanceof URL || value instanceof URI) return valid(value.toString());
        if (value instanceof String) {
            String text = (String) value;
            String direct = valid(text);
            if (direct != null) return direct;
            String raw = text.startsWith("{")
                ? text
                : new String(Base64.getDecoder().decode(text), java.nio.charset.StandardCharsets.UTF_8);
            try {
                JSONObject j = JSON.parseObject(raw);
                if (j == null) return null;
                JSONObject textures = j.getJSONObject("textures");
                String url = null;
                if (textures != null && textures.getJSONObject("SKIN") != null) {
                    url = textures.getJSONObject("SKIN").getString("url");
                }
                if (url == null && j.getJSONObject("SKIN") != null) {
                    url = j.getJSONObject("SKIN").getString("url");
                }
                return textureUrl(url, depth + 1);
            } catch (Throwable ignored) {
                return null;
            }
        }
        for (String n : Arrays.asList("getSkinTextureUrl", "getTextureUrl", "getURL", "getUrl", "getValue", "value", "getProperty")) {
            Object v = call(value, n);
            if (v != value) {
                String url = textureUrl(v, depth + 1);
                if (url != null) return url;
            }
        }
        return null;
    }

    private static String valid(String text) {
        try {
            URI uri = URI.create(text.trim());
            List<String> allowed = Arrays.asList("http", "https");
            if (!allowed.contains(uri.getScheme()) || uri.getHost() == null || uri.getHost().isBlank()) {
                return null;
            }
            return text.trim().replace("http://textures.minecraft.net/", "https://textures.minecraft.net/");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object firstNonNull(Object... values) {
        for (Object value : values) {
            if (value != null) return value;
        }
        return null;
    }
}
