package agent.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;

/** 桥指令回执的近期记录（WebUI 状态展示用），最多保留 20 条。 */
public final class BridgeEvents {
    private BridgeEvents() { }

    public static final class CmdResult {
        public final String id;
        public final boolean ok;
        public final String output;
        public final String server;
        public final long at;

        public CmdResult(String id, boolean ok, String output, String server) {
            this(id, ok, output, server, System.currentTimeMillis());
        }

        public CmdResult(String id, boolean ok, String output, String server, long at) {
            this.id = id;
            this.ok = ok;
            this.output = output;
            this.server = server;
            this.at = at;
        }

        public String getId() { return id; }
        public boolean isOk() { return ok; }
        public String getOutput() { return output; }
        public String getServer() { return server; }
        public long getAt() { return at; }
    }

    private static final ConcurrentLinkedDeque<CmdResult> RECENT = new ConcurrentLinkedDeque<>();

    public static void onCmdResult(String id, boolean ok, String output, String server) {
        while (RECENT.size() >= 20) RECENT.pollFirst();
        RECENT.addLast(new CmdResult(id, ok, output, server));
    }

    public static List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CmdResult r : RECENT) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id);
            m.put("ok", r.ok);
            m.put("output", r.output);
            m.put("server", r.server);
            m.put("at", r.at);
            out.add(m);
        }
        return out;
    }
}
