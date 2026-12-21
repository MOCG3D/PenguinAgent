package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** 媒体生成/识别的 Agent 工具面：generate_image、ocr_image、upload_image。 */
public final class MediaTools {
    public static final String TOOL_GENERATE_IMAGE = "generate_image";
    public static final String TOOL_OCR_IMAGE = "ocr_image";
    public static final String TOOL_UPLOAD_IMAGE = "upload_image";
    public static final java.util.Set<String> NAMES = new java.util.LinkedHashSet<>(
        java.util.Arrays.asList(TOOL_GENERATE_IMAGE, TOOL_OCR_IMAGE, TOOL_UPLOAD_IMAGE));

    private MediaTools() { }

    public static JSONArray definitions() {
        JSONArray out = new JSONArray();
        out.add(tool(TOOL_GENERATE_IMAGE,
            "按文字描述生成一张图片，并返回可直接发送的图片链接。生成后你可以用视觉/OCR 自查，再决定是否展示。",
            new String[]{"prompt"}, new String[]{"string"}, new int[]{1000},
            new String[]{"prompt"}));
        out.add(tool(TOOL_OCR_IMAGE,
            "读取一个公开 HTTPS 图片：转录其中的文字；没有文字时描述内容。",
            new String[]{"url"}, new String[]{"string"}, new int[]{2000},
            new String[]{"url"}));
        out.add(tool(TOOL_UPLOAD_IMAGE,
            "把一张公网可访问的图片上传到 QQ 平台素材管理，返回可在 Markdown 消息中直接引用的 qqbot-media:// 片段（不占用公网图床，转存更稳）。上传到群或单聊后只能在对应场景使用。",
            new String[]{"url", "group_openid", "user_openid"}, new String[]{"string", "string", "string"},
            new int[]{2000, 100, 100}, new String[]{"url"}));
        return out;
    }

    private static JSONObject tool(String name, String desc, String[] propNames,
                                   String[] types, int[] maxLengths, String[] required) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < propNames.length; i++) {
            JSONObject prop = new JSONObject();
            prop.put("type", types[i]);
            if (maxLengths[i] > 0) prop.put("maxLength", maxLengths[i]);
            props.put(propNames[i], prop);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        parameters.put("required", new JSONArray(java.util.Arrays.asList(required)));
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", desc);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    public static AgentTools.ToolResult execute(agent.HuHoBot plugin, String name, JSONObject args) {
        switch (name) {
            case TOOL_GENERATE_IMAGE: {
                MediaPipeline.Config config = MediaPipeline.fromProvider(plugin);
                if (!config.getImageReady()) return new AgentTools.ToolResult("图像生成未配置（ai.yml media.image-gen）。", "", "");
                String prompt = args.getString("prompt");
                String url = MediaPipeline.generateImage(config, prompt == null ? "" : prompt);
                if (url == null) return new AgentTools.ToolResult("图像生成失败，请稍后重试或调整描述。", "", "");
                return new AgentTools.ToolResult("图片已生成，发送该链接即可展示：" + url, "图片已生成", "生成完成，请通过链接查看。");
            }
            case TOOL_OCR_IMAGE: {
                MediaPipeline.Config config = MediaPipeline.fromProvider(plugin);
                String url = args.getString("url");
                String text = MediaPipeline.ocr(config, url == null ? "" : url);
                if (text == null) return new AgentTools.ToolResult("图片读取失败：未配置 OCR 或地址不可用。", "", "");
                return new AgentTools.ToolResult(text, "", "");
            }
            case TOOL_UPLOAD_IMAGE: {
                return uploadImage(args);
            }
            default:
                return new AgentTools.ToolResult("未知媒体工具。", "", "");
        }
    }

    /**
     * 素材管理（官方 20261021 新增）：上传公网图片 → file_info，
     * Markdown 中以 ![文本 #宽px #高px](qqbot-media://{file_info}) 引用。
     * srv_send_msg=false 表示只上传不发消息；群/单聊的 file_info 不互通。
     */
    private static AgentTools.ToolResult uploadImage(JSONObject args) {
        String url = args.getString("url");
        if (url == null || url.trim().isEmpty()) return new AgentTools.ToolResult("缺少图片 url。", "", "");
        String groupOpenId = args.getString("group_openid");
        String userOpenId = args.getString("user_openid");
        if ((groupOpenId == null || groupOpenId.trim().isEmpty()) && (userOpenId == null || userOpenId.trim().isEmpty())) {
            return new AgentTools.ToolResult("必须提供 group_openid 或 user_openid 之一（素材不互通）。", "", "");
        }
        io.github.kloping.qqbot.Starter starter = agent.QClient.getStarter();
        if (starter == null) return new AgentTools.ToolResult("QQ Bot 未启动，无法上传素材。", "", "");
        try {
            JSONObject body = new JSONObject();
            body.put("file_type", 1);
            body.put("url", url.trim());
            body.put("srv_send_msg", false);
            String scene;
            String target;
            String path;
            if (groupOpenId != null && !groupOpenId.trim().isEmpty()) {
                scene = "群聊";
                target = groupOpenId.trim();
                path = "/v2/groups/" + target + "/files";
            } else {
                scene = "单聊";
                target = userOpenId.trim();
                path = "/v2/users/" + target + "/files";
            }
            JSONObject resp = GroupManagementApi.request(starter, "POST", path, body);
            String fileInfo = resp != null ? resp.getString("file_info") : null;
            if (fileInfo == null || fileInfo.isEmpty()) {
                return new AgentTools.ToolResult("素材上传失败：未返回 file_info。", "", "");
            }
            String snippet = "![图片](qqbot-media://" + fileInfo + ")";
            String text = "素材已上传（" + scene + "）。在 Markdown 中这样引用（仅本" + (scene.equals("群聊") ? "群" : "用户") + "有效）：\n" + snippet;
            return new AgentTools.ToolResult(text, "素材上传", snippet);
        } catch (Exception e) {
            return new AgentTools.ToolResult("素材上传失败: " + e.getMessage(), "", "");
        }
    }
}
