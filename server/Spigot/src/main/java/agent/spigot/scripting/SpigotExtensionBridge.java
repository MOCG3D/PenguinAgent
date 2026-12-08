package agent.spigot.scripting;

import agent.ai.AgentProTools;
import agent.ai.ExtensionBridge;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Spigot/Paper 平台的 Agent Pro 扩展桥：桥接 ScriptAddonLoader（JS/Lua 热加载引擎）。
 *
 * 崩溃应对：
 * - write 前把旧入口复制为 .bak；
 * - reload 失败自动还原 .bak 并再次加载（回滚到上一可用版本）；
 * - 单个扩展的任何失败都不影响其他扩展与主进程（引擎内部已隔离）。
 */
public class SpigotExtensionBridge implements ExtensionBridge {
    private final ScriptAddonLoader loader;
    private final File scriptsFolder;

    public SpigotExtensionBridge(ScriptAddonLoader loader) {
        this.loader = loader;
        this.scriptsFolder = loader.getScriptsFolder();
    }

    @Override
    public Map<String, String> listExtensions() {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> names = loader.listScriptFileNames();
        for (String name : names) {
            out.put(name, disabled(name) ? "unloaded（manifest 禁用）" : "loaded");
        }
        return out;
    }

    @Override
    public String readExtension(String name) {
        if (!safeDir(name)) return null;
        File entry = entryOf(name);
        if (entry == null || !entry.isFile()) return null;
        try {
            return new String(Files.readAllBytes(entry.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public String writeExtension(String name, String language, String code) {
        if (!safeDir(name)) return "扩展名非法（只允许字母数字-_)";
        File dir = new File(scriptsFolder, name);
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return "创建扩展目录失败: " + dir.getPath();
            String fileName = "js".equals(language) ? "main.js" : "main.lua";
            File entry = new File(dir, fileName);
            // 崩溃应对：写前备份旧版
            if (entry.isFile()) {
                Files.copy(entry.toPath(), new File(dir, fileName + ".bak").toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            }
            // 删除另一语言的旧入口，避免双入口歧义
            File other = new File(dir, "js".equals(language) ? "main.lua" : "main.js");
            if (other.isFile()) other.delete();
            Files.write(entry.toPath(), code.getBytes(StandardCharsets.UTF_8));
            ensureMetadata(dir, name);
            String verb = entry.isFile() && new File(dir, fileName + ".bak").isFile() ? "覆盖" : "创建";
            return "已" + verb + "扩展 " + name + "（" + fileName + "，" + code.length()
                + " 字符）。现在调用 pro_reload_extension 热加载即可生效；失败会自动回滚旧版。";
        } catch (IOException e) {
            return "写入失败：" + e.getMessage();
        }
    }

    @Override
    public String reloadExtension(String name) {
        if (!safeDir(name)) return "扩展名非法";
        ScriptLoadResult result = await(loader.reloadOneAsync(name));
        if (result == null) return "热加载超时（30 秒），扩展可能存在阻塞调用；已保持原状";
        if (result.success()) {
            return "✔ 扩展 " + name + " 热加载成功，立即生效。";
        }
        if (result.skipped()) {
            return "⏭ 扩展 " + name + " 处于禁用状态：" + result.message();
        }
        // 崩溃应对：加载失败 → 自动回滚 .bak 重新加载
        String rollback = rollback(name);
        if (rollback != null) {
            ScriptLoadResult retry = await(loader.reloadOneAsync(name));
            if (retry != null && retry.success()) {
                return "✘ 加载失败：" + result.message() + "\n↩ 已自动回滚到上一版本并重新加载成功。";
            }
            return "✘ 加载失败：" + result.message() + "；回滚" + (rollback) + "但重新加载仍失败，"
                + "扩展已卸载（其他扩展不受影响）。可用 pro_write_extension 修正代码后重试。";
        }
        return "✘ 加载失败：" + result.message() + "（无旧版可回滚；其他扩展不受影响）。";
    }

    @Override
    public String unloadExtension(String name) {
        if (!safeDir(name)) return "扩展名非法";
        // 优雅卸载 = manifest 写入 _enabled: false 再重载（引擎按 skipped 处理 = 已卸载）
        File metadata = new File(new File(scriptsFolder, name), "metadata.yaml");
        try {
            String text = metadata.isFile()
                ? new String(Files.readAllBytes(metadata.toPath()), StandardCharsets.UTF_8)
                : defaultMetadata(name);
            if (!text.contains("_enabled:")) {
                text = text + "\n_enabled: false\n";
            } else {
                text = text.replaceAll("(?m)^_enabled:.*$", "_enabled: false");
            }
            if (!metadata.isFile()) Files.write(metadata.toPath(), text.getBytes(StandardCharsets.UTF_8));
            else Files.write(metadata.toPath(), text.getBytes(StandardCharsets.UTF_8));
            ScriptLoadResult result = await(loader.reloadOneAsync(name));
            if (result != null && result.skipped()) {
                return "✔ 扩展 " + name + " 已热卸载（命令与事件回调已全部注销）。"
                    + "用 pro_reload_extension 可重新启用。";
            }
            return "卸载结果：" + (result != null ? result.formatted() : "超时");
        } catch (IOException e) {
            return "卸载失败：" + e.getMessage();
        }
    }

    @Override
    public String deleteExtension(String name) {
        if (!safeDir(name)) return "扩展名非法";
        File dir = new File(scriptsFolder, name);
        if (!dir.isDirectory()) return "扩展不存在：" + name;
        String unload = unloadExtension(name);
        if (!unload.startsWith("✔") && !unload.startsWith("⏭")) return "删除前卸载失败：" + unload;
        if (deleteRecursively(dir)) return "✔ 扩展 " + name + " 已删除（不可恢复）。";
        return "卸载成功但目录删除失败（可能有文件被占用）：" + dir.getPath();
    }

    @Override
    public List<String> statusLines() {
        List<String> out = new ArrayList<>();
        out.add("引擎：ScriptAddonLoader（JS via Rhino / Lua via LuaJ / Java 目录扩展）");
        out.add("已加载扩展数：" + loader.getLoadedCount());
        out.add("扩展目录：" + scriptsFolder.getPath());
        out.add("扩展总数：" + loader.listScriptFileNames().size());
        return out;
    }

    @Override
    public String apiSummary() {
        return "扩展入口注册命令（动态指令面板同步）、事件监听、定时任务、HTTP 请求、KV 存储、"
            + "配置读写、游戏命令执行、QQ 消息发送；详见插件文档 BirdScript API 章。";
    }

    // ---------------------------------------------------------------- internals

    /** Agent Pro 提示词注入（供 AgentManager 组装）。 */
    public static String promptSuffix() {
        return AgentProTools.promptLine();
    }

    private String defaultMetadata(String name) {
        return "name: " + name + "\n"
            + "version: 1.0.0\n"
            + "author: AI-Agent-Pro\n"
            + "description: 由 AI Agent Pro 实时生成的扩展\n";
    }

    private void ensureMetadata(File dir, String name) throws IOException {
        File metadata = new File(dir, "metadata.yaml");
        if (metadata.isFile()) {
            String text = new String(Files.readAllBytes(metadata.toPath()), StandardCharsets.UTF_8);
            if (!text.contains("name:")) {
                Files.write(metadata.toPath(), defaultMetadata(name).getBytes(StandardCharsets.UTF_8));
            }
            // 移除禁用标记：写入新代码意味着要启用
            if (text.contains("_enabled: false")) {
                text = text.replaceAll("(?m)^_enabled:.*$", "_enabled: true");
                Files.write(metadata.toPath(), text.getBytes(StandardCharsets.UTF_8));
            }
            return;
        }
        Files.write(metadata.toPath(), defaultMetadata(name).getBytes(StandardCharsets.UTF_8));
    }

    /** 失败回滚：把 .bak 还原为入口文件。返回描述，无备份返回 null。 */
    private String rollback(String name) {
        File dir = new File(scriptsFolder, name);
        for (String fileName : new String[]{"main.js", "main.lua"}) {
            File bak = new File(dir, fileName + ".bak");
            if (!bak.isFile()) continue;
            try {
                Files.copy(bak.toPath(), new File(dir, fileName).toPath(), StandardCopyOption.REPLACE_EXISTING);
                return "已还原 " + fileName + ".bak";
            } catch (IOException ignored) { }
        }
        return null;
    }

    private boolean disabled(String name) {
        File metadata = new File(new File(scriptsFolder, name), "metadata.yaml");
        if (!metadata.isFile()) return false;
        try {
            return new String(Files.readAllBytes(metadata.toPath()), StandardCharsets.UTF_8)
                .contains("_enabled: false");
        } catch (IOException e) {
            return false;
        }
    }

    private File entryOf(String name) {
        File dir = new File(scriptsFolder, name);
        for (String candidate : new String[]{"main.js", "main.lua", "Main.java", "main.py"}) {
            File file = new File(dir, candidate);
            if (file.isFile()) return file;
        }
        return null;
    }

    private boolean safeDir(String name) {
        return name != null && name.matches("[A-Za-z0-9_\\-]+");
    }

    private boolean deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        return file.delete();
    }

    private ScriptLoadResult await(java.util.concurrent.Future<ScriptLoadResult> future) {
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return ScriptLoadResult.error("timeout", "热加载超时或被中断: " + e.getMessage());
        }
    }
}
