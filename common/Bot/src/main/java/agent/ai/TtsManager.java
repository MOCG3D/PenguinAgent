package agent.ai;

import agent.provider.BotShared;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** TTS 语音合成管理器（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class TtsManager {
    public static final String TOOL_SPEAK_TTS = "speak_tts";

    private static final List<String> PRESET_VOICES = Arrays.asList(
        "mimo_default（MiMo 默认女声）", "default_zh（中文女声）", "default_en（英文女声）");
    private static final Map<String, Integer> TURN_COUNTERS = new ConcurrentHashMap<>();
    /** 当前 speak 调用的会话（群 openid），供二进制直传定位目标群。 */
    private static final ThreadLocal<String> CURRENT_SESSION = new ThreadLocal<>();
    private static final Pattern PRIVATE_IP = Pattern.compile("://(10\\.|192\\.168\\.|172\\.(1[6-9]|2[0-9]|3[01])\\.)");

    private TtsManager() { }

    /** TTS 合成结果（原 KT data class）。 */
    public static final class TtsResult {
        public final boolean ok;
        public final String url;
        public final String message;

        public TtsResult(boolean ok, String url, String message) {
            this.ok = ok;
            this.url = url == null ? "" : url;
            this.message = message == null ? "" : message;
        }

        public boolean isOk() { return ok; }
        public String getUrl() { return url; }
        public String getMessage() { return message; }
    }

    public static void beginTurn(String sessionKey) {
        TURN_COUNTERS.put(sessionKey, 0);
        if (TURN_COUNTERS.size() > 128) {
            List<String> keys = new ArrayList<>(TURN_COUNTERS.keySet());
            for (int i = 0; i < keys.size() - 64; i++) TURN_COUNTERS.remove(keys.get(i));
        }
    }

    private static int remaining(String sessionKey, int max) {
        Integer count = TURN_COUNTERS.get(sessionKey);
        return max - (count != null ? count : 0);
    }

    public static boolean anyModelAvailable() {
        return !presetModel().trim().isEmpty() || !naturalModel().trim().isEmpty() || !cloneModel().trim().isEmpty();
    }

    private static agent.provider.ConfigProvider cfg() { return BotShared.getPluginOrNull(); }
    private static String presetModel() { agent.provider.ConfigProvider c = cfg(); return c != null && c.getTtsPresetModel() != null ? c.getTtsPresetModel().trim() : ""; }
    private static String naturalModel() { agent.provider.ConfigProvider c = cfg(); return c != null && c.getTtsNaturalModel() != null ? c.getTtsNaturalModel().trim() : ""; }
    private static String cloneModel() { agent.provider.ConfigProvider c = cfg(); return c != null && c.getTtsCloneModel() != null ? c.getTtsCloneModel().trim() : ""; }
    private static String baseUrl() { agent.provider.ConfigProvider c = cfg(); String s = c != null && c.getTtsBaseUrl() != null ? c.getTtsBaseUrl().trim() : ""; if (s.endsWith("/")) s = s.substring(0, s.length() - 1); return s.isEmpty() ? "https://api.xiaomimimo.com/v1" : s; }
    private static String apiKey() { agent.provider.ConfigProvider c = cfg(); return c != null && c.getTtsApiKey() != null ? c.getTtsApiKey().trim() : ""; }
    private static String audioFormat() { agent.provider.ConfigProvider c = cfg(); String s = c != null && c.getTtsFormat() != null ? c.getTtsFormat().trim() : ""; return s.isEmpty() ? "wav" : s; }
    private static int maxPerTurn() {
        agent.provider.ConfigProvider c = cfg();
        if (c == null) return 2;
        Integer v = c.getTtsMaxPerTurn();
        if (v == null) return 2;
        return Math.min(Math.max(v, 1), 10);
    }
    private static String presetDefaultVoice() { agent.provider.ConfigProvider c = cfg(); String s = c != null && c.getTtsPresetDefaultVoice() != null ? c.getTtsPresetDefaultVoice().trim() : ""; return s.isEmpty() ? "mimo_default" : s; }
    private static String naturalDefaultVoice() { agent.provider.ConfigProvider c = cfg(); String s = c != null && c.getTtsNaturalDefaultVoice() != null ? c.getTtsNaturalDefaultVoice().trim() : ""; return s.isEmpty() ? "温柔亲切的中文女声" : s; }
    private static String cloneDefaultVoice() { agent.provider.ConfigProvider c = cfg(); return c != null && c.getTtsCloneDefaultVoice() != null ? c.getTtsCloneDefaultVoice().trim() : ""; }
    private static File cloneVoicesDir() { agent.provider.ConfigProvider c = cfg(); String dirName = c != null && c.getTtsCloneVoicesDir() != null ? c.getTtsCloneVoicesDir().trim() : ""; if (dirName.isEmpty()) dirName = "tts-voices"; agent.HuHoBot plugin = BotShared.getPluginOrNull(); return plugin != null && plugin.getDataDirectory() != null ? new File(plugin.getDataDirectory(), dirName) : new File(dirName); }
    private static String uploadMode() { agent.provider.ConfigProvider c = cfg(); String s = c != null && c.getTtsUploadMode() != null ? c.getTtsUploadMode().trim().toLowerCase() : ""; return s.isEmpty() ? "url" : s; }
    private static String publicBase() { agent.provider.ConfigProvider c = cfg(); String s = c != null && c.getTtsPublicBaseUrl() != null ? c.getTtsPublicBaseUrl().trim() : ""; if (s.endsWith("/")) s = s.substring(0, s.length() - 1); return s; }

    /** 供工具描述使用的可用模式说明。 */
    public static String toolDescription() {
        List<String> lines = new ArrayList<>();
        if (!presetModel().trim().isEmpty()) {
            lines.add("- mode=preset：预制音色。可选 voice 参数（默认 " + presetDefaultVoice() + "）。可用音色：" + String.join("、", PRESET_VOICES));
        }
        if (!naturalModel().trim().isEmpty()) {
            lines.add("- mode=natural：自然语言生成音色。可选 description 参数描述音色（默认 " + naturalDefaultVoice() + "）");
        }
        if (!cloneModel().trim().isEmpty()) {
            File dir = cloneVoicesDir();
            File[] files = dir.listFiles();
            List<String> fileNames = new ArrayList<>();
            if (files != null) for (File f : files) if (f.isFile()) fileNames.add(f.getName());
            String listHint = fileNames.isEmpty() ? "目录为空（请把 mp3/wav 参考音频放到 " + dir.getPath() + "）"
                : "目录现有：" + String.join("、", fileNames);
            lines.add("- mode=clone：音色克隆。可选 voice_file 参数（参考音频文件名；默认 " + (cloneDefaultVoice().isEmpty() ? "未配置" : cloneDefaultVoice()) + "）。" + listHint);
        }
        if (lines.isEmpty()) return null;
        return "把指定文本合成语音并以 QQ 语音消息发送到当前会话。每一轮对话最多调用 " + maxPerTurn() + " 次。\n可用模式：\n" + String.join("\n", lines);
    }

    public static TtsResult speak(String sessionKey, String mode, String text,
                                  String voice, String description, String voiceFile, String style) {
        CURRENT_SESSION.set(sessionKey);
        try {
            return speak0(sessionKey, mode, text, voice, description, voiceFile, style);
        } finally {
            CURRENT_SESSION.remove();
        }
    }

    private static TtsResult speak0(String sessionKey, String mode, String text,
                                    String voice, String description, String voiceFile, String style) {
        if (text == null || text.trim().isEmpty()) return new TtsResult(false, "", "text 不能为空（要朗读的文本必填）");
        if (mode == null || mode.trim().isEmpty()) return new TtsResult(false, "", "mode 不能为空（preset/natural/clone）");
        if ("natural".equals(mode) && (description == null || description.trim().isEmpty()) && (style == null || style.trim().isEmpty())) {
            // natural 模式没有 description 时用默认音色，允许；但必须在工具描述中说明
        }
        if ("clone".equals(mode) && (voiceFile == null || voiceFile.trim().isEmpty()) && cloneDefaultVoice().trim().isEmpty()) {
            return new TtsResult(false, "", "clone 模式必须提供 voice_file（参考音频文件名，需预先放在 tts-voices 目录）");
        }
        int max = maxPerTurn();
        int left = remaining(sessionKey, max);
        if (left <= 0) return new TtsResult(false, "", "本轮语音次数已用完（每轮最多 " + max + " 条）");
        TtsResult audio;
        switch (mode) {
            case "preset": audio = synthesizePreset(text, voice, style); break;
            case "natural": audio = synthesizeNatural(text, description != null ? description : style, style); break;
            case "clone": audio = synthesizeClone(text, voiceFile, style); break;
            default: return new TtsResult(false, "", "未知 mode：" + mode + "（可用 preset/natural/clone）");
        }
        if (audio.isOk()) {
            Integer count = TURN_COUNTERS.get(sessionKey);
            TURN_COUNTERS.put(sessionKey, (count != null ? count : 0) + 1);
            return new TtsResult(true, audio.url, "");
        }
        return audio;
    }

    public static JSONObject speakTool(String description) {
        JSONObject modeEnum = new JSONObject();
        modeEnum.put("type", "string");
        modeEnum.put("enum", new JSONArray(Arrays.asList("preset", "natural", "clone")));
        modeEnum.put("description", "语音生成方式");
        JSONObject props = new JSONObject();
        props.put("mode", modeEnum);
        addProp(props, "text", "要朗读的文本", 200);
        addProp(props, "voice", "preset 模式的音色名，可选", 0);
        addProp(props, "description", "natural 模式的音色描述，可选", 0);
        addProp(props, "voice_file", "clone 模式的参考音频文件名，可选", 0);
        addProp(props, "style", "朗读风格指令，可选", 0);
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        parameters.put("required", new JSONArray(Arrays.asList("mode", "text")));
        JSONObject function = new JSONObject();
        function.put("name", TOOL_SPEAK_TTS);
        function.put("description", description);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    private static void addProp(JSONObject props, String name, String desc, int maxLength) {
        JSONObject prop = new JSONObject();
        prop.put("type", "string");
        prop.put("description", desc);
        if (maxLength > 0) prop.put("maxLength", maxLength);
        props.put(name, prop);
    }

    private static String base64Of(File file) {
        try {
            if (!file.isFile() || file.length() > 10L * 1024 * 1024) return null;
            return Base64.getEncoder().encodeToString(java.nio.file.Files.readAllBytes(file.toPath()));
        } catch (Exception e) { return null; }
    }

    private static String mimeOf(String name) {
        return name.toLowerCase().endsWith(".mp3") ? "audio/mpeg" : "audio/wav";
    }

    private static TtsResult synthesizePreset(String text, String voice, String style) {
        String model = presetModel();
        if (model.trim().isEmpty()) return new TtsResult(false, "", "预制音色模型未配置");
        JSONObject body = buildTtsBody(model, audioFormat(),
            voice != null && !voice.trim().isEmpty() ? voice : presetDefaultVoice(),
            style != null && !style.trim().isEmpty() ? style : "自然清晰地朗读", text);
        return callAndDeliver(body, "preset");
    }

    private static TtsResult synthesizeNatural(String text, String description, String style) {
        String model = naturalModel();
        if (model.trim().isEmpty()) return new TtsResult(false, "", "自然语言音色模型未配置");
        String desc = description != null && !description.trim().isEmpty() ? description : naturalDefaultVoice();
        JSONObject body = buildTtsBody(model, audioFormat(), null, desc, text);
        return callAndDeliver(body, "natural");
    }

    private static TtsResult synthesizeClone(String text, String voiceFile, String style) {
        String model = cloneModel();
        if (model.trim().isEmpty()) return new TtsResult(false, "", "音色克隆模型未配置");
        String name = voiceFile != null && !voiceFile.trim().isEmpty() ? voiceFile : cloneDefaultVoice();
        if (name.trim().isEmpty()) return new TtsResult(false, "", "未指定参考音频");
        String safe = name.replaceAll("[^A-Za-z0-9._ -]", "");
        File file = new File(cloneVoicesDir(), safe);
        if (!file.isFile()) return new TtsResult(false, "", "参考音频不存在：" + file.getPath());
        String b64 = base64Of(file);
        if (b64 == null) return new TtsResult(false, "", "参考音频读取失败或超过 10MB");
        String voiceData = "data:" + mimeOf(safe) + ";base64," + b64;
        JSONObject body = buildTtsBody(model, audioFormat(), voiceData,
            style != null && !style.trim().isEmpty() ? style : "自然清晰地朗读", text);
        return callAndDeliver(body, "clone");
    }

    private static JSONObject buildTtsBody(String model, String format, String voice, String userContent, String text) {
        JSONObject audio = new JSONObject();
        audio.put("format", format);
        if (voice != null) audio.put("voice", voice);
        JSONArray messages = new JSONArray();
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        userMsg.put("content", userContent);
        messages.add(userMsg);
        JSONObject assistantMsg = new JSONObject();
        assistantMsg.put("role", "assistant");
        assistantMsg.put("content", text);
        messages.add(assistantMsg);
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("modalities", new JSONArray(Arrays.asList("text", "audio")));
        body.put("audio", audio);
        body.put("messages", messages);
        return body;
    }

    private static TtsResult callAndDeliver(JSONObject body, String tag) {
        if (apiKey().trim().isEmpty()) return new TtsResult(false, "", "TTS API Key 未配置");
        String publicBase = publicBase();
        byte[] audioBytes = fetchAudioBytes(body);
        if (audioBytes == null) return new TtsResult(false, "", "TTS 响应中没有音频数据");
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        File cacheDir = plugin != null && plugin.getDataDirectory() != null
            ? new File(plugin.getDataDirectory(), "tts-cache") : new File("tts-cache");
        cacheDir.mkdirs();
        long cutoff = System.currentTimeMillis() - 3_600_000;
        File[] old = cacheDir.listFiles();
        if (old != null) for (File f : old) if (f.isFile() && f.lastModified() < cutoff) f.delete();
        File file = new File(cacheDir, "tts-" + System.currentTimeMillis() + "-" + tag + "." + audioFormat());
        try { java.nio.file.Files.write(file.toPath(), audioBytes); } catch (Exception e) {
            return new TtsResult(false, "", "音频写入失败：" + e.getMessage());
        }
        if ("url".equals(uploadMode()) && !publicBase.trim().isEmpty()) {
            if (publicBase.contains("127.0.0.1") || publicBase.contains("localhost") || PRIVATE_IP.matcher(publicBase).find()) {
                return new TtsResult(false, "", "tts.public-base-url 指向内网地址，请改成公网可访问地址");
            }
            return new TtsResult(true, publicBase + "/tts-cache/" + file.getName(), "");
        }
        if ("qq-upload".equals(uploadMode()) || (publicBase.trim().isEmpty() && !"url".equals(uploadMode()))) {
            return uploadAudioToQQ(CURRENT_SESSION.get(), file);
        }
        return new TtsResult(false, "", "未配置 tts.public-base-url，且 tts.upload-mode 不是 qq-upload");
    }

    private static byte[] fetchAudioBytes(JSONObject body) {
        if (apiKey().trim().isEmpty()) return null;
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection) new URL(baseUrl() + "/chat/completions")
                .openConnection(ProxySupport.currentProxy());
            http.setRequestMethod("POST");
            http.setConnectTimeout(10_000);
            http.setReadTimeout(120_000);
            http.setRequestProperty("api-key", apiKey());
            http.setRequestProperty("Authorization", "Bearer " + apiKey());
            http.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            http.setDoOutput(true);
            OutputStreamWriter w = new OutputStreamWriter(http.getOutputStream(), StandardCharsets.UTF_8);
            w.write(body.toJSONString());
            w.close();
            int status = http.getResponseCode();
            String text = "";
            java.io.InputStream stream = status >= 200 && status <= 299 ? http.getInputStream() : http.getErrorStream();
            if (stream != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
                stream.close();
                text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
            if (status < 200 || status > 299) return null;
            JSONObject root = JSON.parseObject(text);
            if (root == null) return null;
            JSONArray choices = root.getJSONArray("choices");
            if (choices == null || choices.isEmpty()) return null;
            JSONObject message = choices.getJSONObject(0).getJSONObject("message");
            if (message == null) return null;
            JSONObject audio = message.getJSONObject("audio");
            if (audio == null) return null;
            String b64 = audio.getString("data");
            if (b64 == null || b64.trim().isEmpty()) return null;
            return Base64.getDecoder().decode(b64);
        } catch (Exception e) {
            return null;
        } finally {
            if (http != null) try { http.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static TtsResult uploadAudioToQQ(String groupOpenId, File file) {
        try {
            byte[] audio = java.nio.file.Files.readAllBytes(file.toPath());
            // 官方二进制直传通道（≤5MB）：base64 进 JSON 的 file_data；语音 file_type=3
            String session = CURRENT_SESSION.get();
            boolean ok = agent.QClient.sendGroupMediaBinary(session != null ? session : "", 3, file.getName(), audio);
            if (ok) return new TtsResult(true, "", "");
            return new TtsResult(false, "", "QQ 二进制直传语音失败（见服务端日志）");
        } catch (Throwable error) {
            return new TtsResult(false, "", "读取语音文件失败: " + error.getMessage());
        }
    }
}
