package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** 媒体生成/识别的 Agent 工具面：generate_image、ocr_image。 */
public final class MediaTools {
    public static final String TOOL_GENERATE_IMAGE = "generate_image";
    public static final String TOOL_OCR_IMAGE = "ocr_image";
    public static final java.util.Set<String> NAMES = new java.util.LinkedHashSet<>(
        java.util.Arrays.asList(TOOL_GENERATE_IMAGE, TOOL_OCR_IMAGE));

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
        MediaPipeline.Config config = MediaPipeline.fromProvider(plugin);
        switch (name) {
            case TOOL_GENERATE_IMAGE: {
                if (!config.getImageReady()) return new AgentTools.ToolResult("图像生成未配置（ai.yml media.image-gen）。", "", "");
                String prompt = args.getString("prompt");
                String url = MediaPipeline.generateImage(config, prompt == null ? "" : prompt);
                if (url == null) return new AgentTools.ToolResult("图像生成失败，请稍后重试或调整描述。", "", "");
                return new AgentTools.ToolResult("图片已生成，发送该链接即可展示：" + url, "图片已生成", "生成完成，请通过链接查看。");
            }
            case TOOL_OCR_IMAGE: {
                String url = args.getString("url");
                String text = MediaPipeline.ocr(config, url == null ? "" : url);
                if (text == null) return new AgentTools.ToolResult("图片读取失败：未配置 OCR 或地址不可用。", "", "");
                return new AgentTools.ToolResult(text, "", "");
            }
            default:
                return new AgentTools.ToolResult("未知媒体工具。", "", "");
        }
    }
}
