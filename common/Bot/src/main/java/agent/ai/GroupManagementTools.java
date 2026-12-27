package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/** 群管理工具组（聊天AI 可选开放；Agent 默认全有）。定义复用 AgentTools 的工具 JSON。 */
public final class GroupManagementTools {
    public static final java.util.Set<String> NAMES = agent.ai.AgentTools.GROUP_MANAGEMENT_TOOL_NAMES;

    private GroupManagementTools() { }

    public static JSONArray definitions() {
        JSONArray all = AgentTools.buildTools();
        JSONArray out = new JSONArray();
        for (int i = 0; i < all.size(); i++) {
            JSONObject t = all.getJSONObject(i);
            JSONObject fn = t.getJSONObject("function");
            if (fn == null) continue;
            if (NAMES.contains(fn.getString("name"))) out.add(t);
        }
        return out;
    }
}
