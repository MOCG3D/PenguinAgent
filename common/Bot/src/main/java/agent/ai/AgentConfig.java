package agent.ai;

import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** AI Agent 的强类型配置（Java 手写版，原 KT data class 1:1）。 */
public final class AgentConfig {
    public final boolean enabled;
    public final String baseUrl;
    public final String apiKey;
    public final String model;
    public final AgentCommandMode commandMode;
    public final boolean think;
    public final String thinkLevel;
    public final String thinkParam;
    public final AgentThinkVisibility thinkVisibility;
    public final boolean thinkGuide;
    public final String thinkGuidePrompt;
    public final AgentContextConfig context;
    public final Integer maxTokens;
    public final int timeoutSeconds;
    public final int maxSteps;
    public final int maxWaitSeconds;
    public final String systemPrompt;
    public final List<String> allowedTools;
    public final String searchProvider;
    public final String searchApiUrl;
    public final String searchApiKey;
    public final boolean searchFetchPages;
    public final String searchJsCode;
    public final Map<String, String> extraHeaders;
    public final List<String> extraApiKeys;
    public final List<String> fallbackModels;
    public final String backupBaseUrl;
    public final List<String> backupApiKeys;
    public final String backupModel;
    public final JSONObject requestParams;
    /** AI 接口协议路径："chat"（默认）/ "responses" → /chat/completions 或 /responses。 */
    public final String wireApi;
    public final boolean memoryGraphEnabled;
    public final String memoryGraphBank;
    public final int memoryGraphInject;

    @SuppressWarnings("unchecked")
    public AgentConfig(boolean enabled, String baseUrl, String apiKey, String model,
                       AgentCommandMode commandMode, boolean think, String thinkLevel, String thinkParam,
                       AgentThinkVisibility thinkVisibility, boolean thinkGuide, String thinkGuidePrompt,
                       AgentContextConfig context, Integer maxTokens, int timeoutSeconds, int maxSteps,
                       int maxWaitSeconds, String systemPrompt, List<String> allowedTools,
                       String searchProvider, String searchApiUrl, String searchApiKey, boolean searchFetchPages,
                       String searchJsCode, Map<String, String> extraHeaders, List<String> extraApiKeys,
                       List<String> fallbackModels, String backupBaseUrl, List<String> backupApiKeys,
                       String backupModel, JSONObject requestParams, String wireApi,
                       boolean memoryGraphEnabled, String memoryGraphBank, int memoryGraphInject) {
        this.enabled = enabled;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.model = model;
        this.commandMode = commandMode;
        this.think = think;
        this.thinkLevel = thinkLevel;
        this.thinkParam = thinkParam;
        this.thinkVisibility = thinkVisibility;
        this.thinkGuide = thinkGuide;
        this.thinkGuidePrompt = thinkGuidePrompt;
        this.context = context;
        this.maxTokens = maxTokens;
        this.timeoutSeconds = timeoutSeconds;
        this.maxSteps = maxSteps;
        this.maxWaitSeconds = maxWaitSeconds;
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
        this.allowedTools = allowedTools == null ? Collections.<String>emptyList() : allowedTools;
        this.searchProvider = searchProvider == null ? "" : searchProvider;
        this.searchApiUrl = searchApiUrl == null ? "" : searchApiUrl;
        this.searchApiKey = searchApiKey == null ? "" : searchApiKey;
        this.searchFetchPages = searchFetchPages;
        this.searchJsCode = searchJsCode == null ? "" : searchJsCode;
        this.extraHeaders = extraHeaders == null ? Collections.<String, String>emptyMap() : extraHeaders;
        this.extraApiKeys = extraApiKeys == null ? Collections.<String>emptyList() : extraApiKeys;
        this.fallbackModels = fallbackModels == null ? Collections.<String>emptyList() : fallbackModels;
        this.backupBaseUrl = backupBaseUrl;
        this.backupApiKeys = backupApiKeys == null ? Collections.<String>emptyList() : backupApiKeys;
        this.backupModel = backupModel;
        this.requestParams = requestParams;
        this.wireApi = wireApi == null || wireApi.trim().isEmpty() ? "chat" : wireApi.trim();
        this.memoryGraphEnabled = memoryGraphEnabled;
        this.memoryGraphBank = memoryGraphBank == null ? "default" : memoryGraphBank;
        this.memoryGraphInject = memoryGraphInject;
    }

    public boolean isEnabled() { return enabled; }
    public String getBaseUrl() { return baseUrl; }
    public String getApiKey() { return apiKey; }
    public String getModel() { return model; }
    public AgentCommandMode getCommandMode() { return commandMode; }
    public boolean isThink() { return think; }
    public String getThinkLevel() { return thinkLevel; }
    public String getThinkParam() { return thinkParam; }
    public AgentThinkVisibility getThinkVisibility() { return thinkVisibility; }
    public boolean isThinkGuide() { return thinkGuide; }
    public String getThinkGuidePrompt() { return thinkGuidePrompt; }
    public AgentContextConfig getContext() { return context; }
    public Integer getMaxTokens() { return maxTokens; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public int getMaxSteps() { return maxSteps; }
    public int getMaxWaitSeconds() { return maxWaitSeconds; }
    public String getSystemPrompt() { return systemPrompt; }
    public List<String> getAllowedTools() { return allowedTools; }
    public String getSearchProvider() { return searchProvider; }
    public String getSearchApiUrl() { return searchApiUrl; }
    public String getSearchApiKey() { return searchApiKey; }
    public boolean isSearchFetchPages() { return searchFetchPages; }
    public String getSearchJsCode() { return searchJsCode; }
    public Map<String, String> getExtraHeaders() { return extraHeaders; }
    public List<String> getExtraApiKeys() { return extraApiKeys; }
    public List<String> getFallbackModels() { return fallbackModels; }
    public String getBackupBaseUrl() { return backupBaseUrl; }
    public List<String> getBackupApiKeys() { return backupApiKeys; }
    public String getBackupModel() { return backupModel; }
    public JSONObject getRequestParams() { return requestParams; }
    public String getWireApi() { return wireApi; }
    public boolean isMemoryGraphEnabled() { return memoryGraphEnabled; }
    public String getMemoryGraphBank() { return memoryGraphBank; }
    public int getMemoryGraphInject() { return memoryGraphInject; }

    /** 精简构造：跳过搜索/备用/记忆库等高级配置（测试与简单场景用）。 */
    public AgentConfig(boolean enabled, String baseUrl, String apiKey, String model,
                       AgentCommandMode commandMode, boolean think, String thinkLevel, String thinkParam,
                       AgentThinkVisibility thinkVisibility, boolean thinkGuide, String thinkGuidePrompt,
                       AgentContextConfig context, Integer maxTokens, int timeoutSeconds, int maxSteps,
                       int maxWaitSeconds) {
        this(enabled, baseUrl, apiKey, model, commandMode, think, thinkLevel, thinkParam,
            thinkVisibility, thinkGuide, thinkGuidePrompt, context, maxTokens, timeoutSeconds,
            maxSteps, maxWaitSeconds, "", null, "", null, null, false, "",
            java.util.Collections.<String, String>emptyMap(), null, null, null, null, null, null, "chat",
            false, "default", 0);
    }

    /** 是否具备调用 AI 的前提条件（已启用且配置了接口地址与密钥）。 */
    public boolean getUsable() {
        return enabled && !baseUrl.trim().isEmpty() && !apiKey.trim().isEmpty() && !model.trim().isEmpty();
    }

    /** 尝试链：主接入点（主模型+降级模型 × 密钥池）→ 备用 API。 */
    public AiEndpointChain endpointChain() {
        List<String> keys = new ArrayList<>();
        keys.add(apiKey);
        for (String k : extraApiKeys) {
            String t = k.trim();
            if (!t.isEmpty() && !t.equals(apiKey)) keys.add(t);
        }
        List<String> models = new ArrayList<>();
        models.add(model);
        for (String m : fallbackModels) {
            String t = m.trim();
            if (!t.isEmpty() && !t.equals(model)) models.add(t);
        }
        AiEndpoint primary = new AiEndpoint(baseUrl, keys, models);
        String backupBase = backupBaseUrl == null ? "" : backupBaseUrl.trim();
        AiEndpoint backup = null;
        if (!backupBase.isEmpty()) {
            List<String> backupKeys = new ArrayList<>();
            for (String k : backupApiKeys) {
                String t = k.trim();
                if (!t.isEmpty()) backupKeys.add(t);
            }
            if (backupKeys.isEmpty()) backupKeys = keys;
            List<String> backupModels = new ArrayList<>();
            if (backupModel != null && !backupModel.trim().isEmpty()) backupModels.add(backupModel.trim());
            if (backupModels.isEmpty()) backupModels = models;
            backup = new AiEndpoint(backupBase, backupKeys, backupModels);
        }
        List<AiEndpoint> chain = new ArrayList<>();
        chain.add(primary);
        if (backup != null) chain.add(backup);
        return new AiEndpointChain(chain);
    }

    /** 深度思考与思考引导互斥：开启思考引导后深度思考不生效。 */
    public boolean getEffectiveThink() {
        return think && !thinkGuide;
    }

    /** 实际使用的思考引导提示词。 */
    public String getEffectiveThinkGuidePrompt() {
        String t = thinkGuidePrompt.trim();
        return t.isEmpty() ? AgentPrompts.THINK_GUIDE : t;
    }

    /** 实际使用的压缩提示词；{target} 会被替换成目标 token 数。 */
    public String effectiveCompressPrompt() {
        String template = context.compressPrompt.trim();
        if (template.isEmpty()) template = AgentPrompts.CONTEXT_COMPRESS;
        return template.replace("{target}", String.valueOf(context.compressTarget));
    }
}
