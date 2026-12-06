package agent.remote;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Filter before serialisation: an untrusted receiving service must never see denied fields. */
public final class RemoteSync {
    private RemoteSync() { }

    public static JSONObject select(JSONObject raw, Set<String> permissions) {
        JSONObject out = new JSONObject();
        if (permissions.contains("status.sync")) {
            for (String key : new String[]{"online", "max", "uptime"}) putNumber(out, raw, key);
        }
        if (permissions.contains("performance.sync")) {
            for (String key : new String[]{"tps", "mspt", "memoryUsed", "memoryMax"}) putNumber(out, raw, key);
        }
        if (permissions.contains("players.sync")) {
            JSONArray players = toJSON(raw.get("players"));
            List<String> names = new ArrayList<>();
            if (players != null) {
                for (int i = 0; i < Math.min(players.size(), 200); i++) {
                    names.add(take(players.getString(i), 80));
                }
            }
            out.put("players", names);
        }
        if (permissions.contains("chat.sync")) {
            JSONArray messages = toJSON(raw.get("chat"));
            List<String> entries = new ArrayList<>();
            if (messages != null) {
                for (int i = 0; i < Math.min(messages.size(), 50); i++) {
                    Object entry = messages.get(i);
                    String text;
                    if (entry instanceof JSONObject) {
                        JSONObject obj = (JSONObject) entry;
                        String name = obj.getString("name");
                        String message = obj.getString("message");
                        text = (name == null ? "" : name) + ": " + (message == null ? "" : message);
                    } else {
                        text = String.valueOf(entry);
                    }
                    entries.add(take(text, 500));
                }
            }
            out.put("chat", entries);
        }
        return out;
    }

    private static void putNumber(JSONObject out, JSONObject raw, String key) {
        Object v = raw.get(key);
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d)) out.put(key, v);
        }
    }

    private static JSONArray toJSON(Object value) {
        try {
            Object o = JSON.toJSON(value);
            return o instanceof JSONArray ? (JSONArray) o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String take(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }
}
