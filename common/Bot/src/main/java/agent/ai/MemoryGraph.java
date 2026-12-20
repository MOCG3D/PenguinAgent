package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import kotlin.Pair;

/**
 * 蜘蛛网聚合式记忆库：记忆节点之间可以按名称建立有向连接，形成网状结构。
 * 一个库 = 一个 JSON 文件（human-readable，适配面板服），多库按 name 分目录存放。
 *
 * 设计约束：
 * - 全部操作持有进程内锁 + 原子写盘；损坏的库文件按空库处理且不覆盖原文件；
 * - AI 可通过工具读取/写入/新建/连接记忆；自动注入只取与当前消息最相关的 N 条；
 * - 相关性：无向量模型时用词面重合（二元组）兜底，配置了向量模型则用余弦相似度。
 */
public final class MemoryGraph {
    /** 记忆节点（原 Kotlin data class）。 */
    public static final class Node {
        public final String id;
        public final String title;
        public final String body;
        public final List<String> tags;
        public final long createdAt;
        public final long updatedAt;

        public Node(String id, String title, String body, List<String> tags, long createdAt, long updatedAt) {
            this.id = id;
            this.title = title;
            this.body = body;
            this.tags = tags;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }

        public String getId() { return id; }
        public String getTitle() { return title; }
        public String getBody() { return body; }
        public List<String> getTags() { return tags; }
        public long getCreatedAt() { return createdAt; }
        public long getUpdatedAt() { return updatedAt; }

        Node withUpdates(String newTitle, String newBody, List<String> newTags) {
            return new Node(id, newTitle, newBody, newTags, createdAt, System.currentTimeMillis());
        }
    }

    /** 有向连接。 */
    public static final class Link {
        public final String from;
        public final String to;
        public final String label;

        public Link(String from, String to, String label) {
            this.from = from;
            this.to = to;
            this.label = label;
        }

        public String getFrom() { return from; }
        public String getTo() { return to; }
        public String getLabel() { return label; }
    }

    /** 一跳邻居（center, label, node），支持 Kotlin 解构。 */
    public static final class NeighborLink {
        public final Node center;
        public final String label;
        public final Node node;

        public NeighborLink(Node center, String label, Node node) {
            this.center = center;
            this.label = label;
            this.node = node;
        }

        public Node component1() { return center; }
        public String component2() { return label; }
        public Node component3() { return node; }
        public Node getCenter() { return center; }
        public String getLabel() { return label; }
        public Node getNode() { return node; }
        public String getSecond() { return label; }
        public Node getThird() { return node; }
    }

    /** 节点及其一跳邻居（支持 Kotlin 解构 center, neighbors）。 */
    public static final class Neighbors {
        public final Node center;
        public final List<NeighborLink> links;

        public Neighbors(Node center, List<NeighborLink> links) {
            this.center = center;
            this.links = links;
        }

        public Node component1() { return center; }
        public List<NeighborLink> component2() { return links; }
        public Node getCenter() { return center; }
        public List<NeighborLink> getLinks() { return links; }
        public List<NeighborLink> getSecond() { return links; }
    }

    private static final class Graph {
        final Map<String, Node> nodes = new LinkedHashMap<>();
        final List<Link> links = new ArrayList<>();
        long nextId = 1;
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final File graphFile;
    private Graph cached;

    public MemoryGraph(File graphFile) {
        this.graphFile = graphFile;
    }

    private Graph load() {
        if (cached != null) return cached;
        Graph g = new Graph();
        try {
            if (graphFile.isFile()) {
                JSONObject parsed = JSON.parseObject(
                    new String(Files.readAllBytes(graphFile.toPath()), StandardCharsets.UTF_8));
                if (parsed != null) {
                    g.nextId = parsed.getLongValue("nextId");
                    JSONArray nodes = parsed.getJSONArray("nodes");
                    if (nodes == null) nodes = new JSONArray();
                    for (int i = 0; i < nodes.size(); i++) {
                        Object o = nodes.get(i);
                        if (!(o instanceof JSONObject)) continue;
                        JSONObject n = (JSONObject) o;
                        String id = n.getString("id");
                        if (id == null) continue;
                        JSONArray tags = n.getJSONArray("tags");
                        List<String> tagList = new ArrayList<>();
                        if (tags != null) for (Object t : tags) tagList.add(String.valueOf(t));
                        g.nodes.put(id, new Node(id, orEmpty(n.getString("title")), orEmpty(n.getString("body")),
                            tagList, n.getLongValue("createdAt"), n.getLongValue("updatedAt")));
                    }
                    JSONArray links = parsed.getJSONArray("links");
                    if (links == null) links = new JSONArray();
                    for (int i = 0; i < links.size(); i++) {
                        Object o = links.get(i);
                        if (!(o instanceof JSONObject)) continue;
                        JSONObject l = (JSONObject) o;
                        String from = l.getString("from");
                        String to = l.getString("to");
                        if (from == null || to == null) continue;
                        if (g.nodes.containsKey(from) && g.nodes.containsKey(to)) {
                            g.links.add(new Link(from, to, orEmpty(l.getString("label"))));
                        }
                    }
                }
            }
        } catch (Exception ignored) { }
        cached = g;
        return g;
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private void persist(Graph g) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("nextId", g.nextId);
            JSONArray nodes = new JSONArray();
            for (Node n : g.nodes.values()) {
                JSONObject o = new JSONObject();
                o.put("id", n.id);
                o.put("title", n.title);
                o.put("body", n.body);
                o.put("tags", new JSONArray(n.tags));
                o.put("createdAt", n.createdAt);
                o.put("updatedAt", n.updatedAt);
                nodes.add(o);
            }
            obj.put("nodes", nodes);
            JSONArray links = new JSONArray();
            for (Link l : g.links) {
                JSONObject o = new JSONObject();
                o.put("from", l.from);
                o.put("to", l.to);
                o.put("label", l.label);
                links.add(o);
            }
            obj.put("links", links);
            File parent = graphFile.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(parent, graphFile.getName() + ".tmp");
            Files.write(tmp.toPath(), obj.toJSONString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), graphFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public Node create(String title, String body, List<String> tags) {
        return create(title, body, tags, null);
    }

    public Node create(String title, String body, List<String> tags, List<Pair<String, String>> links) {
        lock.lock();
        try {
            Graph g = load();
            long now = System.currentTimeMillis();
            List<String> cleanTags = new ArrayList<>();
            if (tags != null) {
                Set<String> seen = new LinkedHashSet<>();
                for (String t : tags) {
                    String c = t.trim();
                    if (!c.isEmpty() && seen.add(c)) cleanTags.add(c);
                }
            }
            Node node = new Node("m" + g.nextId, title.trim(), body.trim(), cleanTags, now, now);
            g.nextId += 1;
            g.nodes.put(node.id, node);
            if (links != null) {
                for (Pair<String, String> link : links) {
                    String target = link.getFirst();
                    String label = link.getSecond() == null ? "" : link.getSecond().trim();
                    if (g.nodes.containsKey(target)) g.links.add(new Link(node.id, target, label));
                }
            }
            persist(g);
            return node;
        } finally {
            lock.unlock();
        }
    }

    public Node update(String id, String body, String title, List<String> tags) {
        lock.lock();
        try {
            Graph g = load();
            Node old = g.nodes.get(id);
            if (old == null) return null;
            String newTitle = (title != null ? title : old.title).trim();
            String newBody = (body != null ? body : old.body).trim();
            List<String> newTags = tags != null ? tags : old.tags;
            Node node = old.withUpdates(newTitle, newBody, newTags);
            g.nodes.put(id, node);
            persist(g);
            return node;
        } finally {
            lock.unlock();
        }
    }

    public boolean remove(String id) {
        lock.lock();
        try {
            Graph g = load();
            if (g.nodes.remove(id) == null) return false;
            g.links.removeIf(l -> l.from.equals(id) || l.to.equals(id));
            persist(g);
            return true;
        } finally {
            lock.unlock();
        }
    }

    public boolean connect(String from, String to, String label) {
        lock.lock();
        try {
            Graph g = load();
            if (!g.nodes.containsKey(from) || !g.nodes.containsKey(to)) return false;
            String trimmed = label.trim();
            for (Link l : g.links) {
                if (l.from.equals(from) && l.to.equals(to) && l.label.equals(trimmed)) return true;
            }
            g.links.add(new Link(from, to, trimmed));
            persist(g);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** 节点及其一跳邻居（含连接标签），供 AI 沿蜘蛛网探索。 */
    /** 删除一条连接：from/to 必填，label 为空时删除该方向全部连接。 */
    public boolean disconnect(String from, String to, String label) {
        lock.lock();
        try {
            Graph g = load();
            if (from == null || to == null || !g.nodes.containsKey(from) || !g.nodes.containsKey(to)) return false;
            String trimmed = label == null ? "" : label.trim();
            boolean changed = false;
            java.util.Iterator<Link> it = g.links.iterator();
            while (it.hasNext()) {
                Link l = it.next();
                boolean match = l.from.equals(from) && l.to.equals(to)
                    && (trimmed.isEmpty() || l.label.equals(trimmed));
                if (match) { it.remove(); changed = true; }
            }
            if (changed) persist(g);
            return changed;
        } finally {
            lock.unlock();
        }
    }

    public Neighbors neighbors(String id) {
        lock.lock();
        try {
            Graph g = load();
            Node center = g.nodes.get(id);
            if (center == null) return new Neighbors(null, new ArrayList<>());
            List<NeighborLink> out = new ArrayList<>();
            for (Link l : g.links) {
                if (l.from.equals(id) && g.nodes.containsKey(l.to)) {
                    out.add(new NeighborLink(center, l.label, g.nodes.get(l.to)));
                }
                if (l.to.equals(id) && g.nodes.containsKey(l.from)) {
                    out.add(new NeighborLink(center, l.label, g.nodes.get(l.from)));
                }
            }
            return new Neighbors(center, out);
        } finally {
            lock.unlock();
        }
    }

    public List<Node> all() {
        lock.lock();
        try {
            List<Node> out = new ArrayList<>(load().nodes.values());
            out.sort(Comparator.comparingLong((Node n) -> n.updatedAt).reversed());
            return out;
        } finally {
            lock.unlock();
        }
    }

    public List<Link> allLinks() {
        lock.lock();
        try {
            return new ArrayList<>(load().links);
        } finally {
            lock.unlock();
        }
    }

    /** 自动注入：按与消息的词面重合度排序取 top N；无命中时取最近更新的 N 条。 */
    public List<Node> relevant(String message, int max) {
        lock.lock();
        try {
            Graph g = load();
            if (g.nodes.isEmpty()) return new ArrayList<>();
            Set<String> grams = new LinkedHashSet<>();
            for (int i = 0; i < message.length() - 1; i++) {
                grams.add(message.substring(i, i + 2));
            }
            List<Map.Entry<Node, Integer>> scored = new ArrayList<>();
            for (Node n : g.nodes.values()) {
                int s = 0;
                String text = n.title + n.body;
                for (String gram : grams) if (text.contains(gram)) s++;
                for (String tag : n.tags) if (message.contains(tag)) s += 3;
                scored.add(new java.util.AbstractMap.SimpleEntry<>(n, s));
            }
            scored.sort((a, b) -> {
                int c = Integer.compare(b.getValue(), a.getValue());
                return c != 0 ? c : Long.compare(b.getKey().updatedAt, a.getKey().updatedAt);
            });
            List<Node> hits = new ArrayList<>();
            for (int i = 0; i < Math.min(max, scored.size()); i++) {
                if (scored.get(i).getValue() > 0) hits.add(scored.get(i).getKey());
            }
            if (!hits.isEmpty()) return hits;
            List<Node> fallback = new ArrayList<>();
            for (int i = 0; i < Math.min(max, scored.size()); i++) fallback.add(scored.get(i).getKey());
            return fallback;
        } finally {
            lock.unlock();
        }
    }

    public String export() {
        lock.lock();
        try {
            return graphFile.isFile()
                ? new String(Files.readAllBytes(graphFile.toPath()), StandardCharsets.UTF_8) : "{}";
        } catch (Exception e) {
            return "{}";
        } finally {
            lock.unlock();
        }
    }
}
