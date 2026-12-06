package agent.ai;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.List;

/** AI 接入点（原 KT data class）。 */
class AiEndpoint {
    final String baseUrl;
    final List<String> keys;
    final List<String> models;

    public AiEndpoint(String baseUrl, List<String> keys, List<String> models) {
        this.baseUrl = baseUrl;
        this.keys = keys;
        this.models = models;
    }
}

/**
 * AI 接入点与尝试顺序（密钥池 / 模型降级 / 备用 API）。
 *
 * 约定：同一接入点内模型优先降级（每个模型先轮完所有密钥），再切换密钥；
 * 所有备用 API 排在主接入点之后；全部尝试失败时抛最后一次的异常。
 */
public final class AiEndpointChain {
    public final List<AiEndpoint> endpoints;

    /** 单接入点单密钥单模型（兼容旧配置）。 */
    public static AiEndpointChain single(String baseUrl, String apiKey, String model) {
        List<String> keys = new ArrayList<>();
        if (apiKey != null && !apiKey.trim().isEmpty()) keys.add(apiKey);
        List<String> models = Collections.singletonList(model);
        return new AiEndpointChain(Collections.singletonList(new AiEndpoint(baseUrl, keys, models)));
    }

    public static AiEndpointChain of(AiEndpoint... endpoints) {
        List<AiEndpoint> list = new ArrayList<>();
        Collections.addAll(list, endpoints);
        return new AiEndpointChain(list);
    }

    public AiEndpointChain(List<AiEndpoint> endpoints) {
        this.endpoints = endpoints;
    }

    /** 全部尝试顺序 (baseUrl, apiKey, model)。 */
    public List<kotlin.Triple<String, String, String>> attempts() {
        List<kotlin.Triple<String, String, String>> out = new ArrayList<>();
        for (AiEndpoint endpoint : endpoints) {
            for (String model : endpoint.models) {
                for (String key : endpoint.keys) {
                    out.add(new kotlin.Triple<>(endpoint.baseUrl, key, model));
                }
            }
        }
        return out;
    }

    public int size() {
        return attempts().size();
    }
}

/** Agent / 聊天 AI 的访问门控：黑名单优先，白名单为空表示不限制。 */
final class AiAccess {
    private AiAccess() { }

    static boolean allow(java.util.Collection<String> whitelist,
                         java.util.Collection<String> blacklist, String... ids) {
        Set<String> denied = new java.util.LinkedHashSet<>();
        if (blacklist != null) {
            for (String v : blacklist) {
                String t = v.trim();
                if (!t.isEmpty()) denied.add(t);
            }
        }
        for (String id : ids) {
            if (denied.contains(id)) return false;
        }
        Set<String> allowed = new java.util.LinkedHashSet<>();
        if (whitelist != null) {
            for (String v : whitelist) {
                String t = v.trim();
                if (!t.isEmpty()) allowed.add(t);
            }
        }
        if (allowed.isEmpty()) return true;
        for (String id : ids) {
            if (allowed.contains(id)) return true;
        }
        return false;
    }
}
