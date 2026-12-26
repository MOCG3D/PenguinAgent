package agent.events;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Iterator;

/**
 * 群媒体消息缓存：msgId → 媒体描述（语音转写/图片 URL 等）。
 * 供引用消息（message_reference）回查：用户引用一条语音/图片时，
 * 从这里取被引用消息的媒体内容，识别后注入 AI 上下文。
 * 内存 LRU，容量与 TTL 双限。
 */
public final class MediaMessageCache {
    private static final int MAX_ENTRIES = 512;
    private static final long TTL_MS = 60 * 60_000L; // 1 小时（与被动窗口一致）
    private static final Map<String, Entry> CACHE = new LinkedHashMap<>();

    public static final class Entry {
        public final String senderName;
        public final String text;      // 文本部分（可为空）
        public final String mediaDesc; // 媒体描述（[语音 url=… 转写:…]/[图片 url=…] 拼接）
        public final long at;

        Entry(String senderName, String text, String mediaDesc, long at) {
            this.senderName = senderName;
            this.text = text;
            this.mediaDesc = mediaDesc;
            this.at = at;
        }
    }

    private MediaMessageCache() { }

    public static void put(String messageId, String senderName, String text, String mediaDesc) {
        if (messageId == null || messageId.trim().isEmpty()) return;
        long now = System.currentTimeMillis();
        synchronized (CACHE) {
            prune(now);
            CACHE.put(messageId, new Entry(senderName, text == null ? "" : text,
                mediaDesc == null ? "" : mediaDesc, now));
        }
    }

    /** 取被引用消息的完整描述（含媒体），找不到返回 null。 */
    public static String describe(String messageId) {
        if (messageId == null || messageId.trim().isEmpty()) return null;
        long now = System.currentTimeMillis();
        synchronized (CACHE) {
            prune(now);
            Entry e = CACHE.get(messageId);
            if (e == null) return null;
            StringBuilder sb = new StringBuilder("被引用的消息（").append(e.senderName).append("）：");
            if (!e.text.isEmpty()) sb.append(e.text);
            if (!e.mediaDesc.isEmpty()) sb.append(' ').append(e.mediaDesc);
            return sb.toString();
        }
    }

    /** 取最近一条媒体消息的描述（索引型引用的兜底回查）。 */
    public static String describeRecent() {
        synchronized (CACHE) {
            prune(System.currentTimeMillis());
            Entry last = null;
            for (Entry e : CACHE.values()) last = e;
            if (last == null) return null;
            StringBuilder sb = new StringBuilder("被引用的消息（").append(last.senderName).append("）：");
            if (!last.text.isEmpty()) sb.append(last.text);
            if (!last.mediaDesc.isEmpty()) sb.append(' ').append(last.mediaDesc);
            return sb.toString();
        }
    }

    private static void prune(long now) {
        Iterator<Map.Entry<String, Entry>> it = CACHE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> e = it.next();
            if (now - e.getValue().at > TTL_MS) it.remove();
        }
        while (CACHE.size() > MAX_ENTRIES) {
            Iterator<Map.Entry<String, Entry>> it2 = CACHE.entrySet().iterator();
            if (it2.hasNext()) { it2.next(); it2.remove(); } else break;
        }
    }
}
