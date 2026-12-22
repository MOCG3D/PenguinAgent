package kit.addonkit.script;

import kit.addonkit.AddonKitPlugin;
import kit.addonkit.detect.CapabilityReport;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模块 1：脚本宿主桥 —— 让不支持 Addon 扩展的 HuHoBot 版本获得 addons 目录能力。
 *
 * 行为分层（能力探测驱动，绝不重复接管）：
 * 1. 宿主已有 ScriptAddonLoader（PenguinAgent fork）→ 本模块待机，报告"由宿主提供"；
 * 2. 宿主没有 → 用 AddonKit 自带的 Rhino（已 shade 进 jar）自建 JS 宿主：
 *    扫描 addons/<名>/main.js，暴露与 PenguinAgent BirdScriptApi 同名的 Bird 接口子集，
 *    同一份 addon 脚本两边都能跑。
 *
 * QQ 桥：探测到宿主 QQ 发送能力时反射接通（sendBotText），否则降级为纯服务器侧。
 */
public final class ScriptBridgeModule implements AutoCloseable {

    private final AddonKitPlugin plugin;
    private final CapabilityReport report;
    private final List<Command> registered = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private final List<Runnable> disposables = new ArrayList<>();

    public ScriptBridgeModule(AddonKitPlugin plugin, CapabilityReport report) {
        this.plugin = plugin;
        this.report = report;
    }

    public void start() {
        if (report.has("addons")) {
            notes.add("宿主已原生提供 Addon 扩展（ScriptAddonLoader 存在），本模块按约定待机不接管。");
            plugin.getLogger().info("script-bridge: 宿主已提供 addons 能力，模块待机。");
            return;
        }
        File dir = new File(plugin.getDataFolder(), plugin.getConfig()
                .getString("script-bridge.addons-dir", "addons"));
        if (!dir.isDirectory() && !dir.mkdirs()) {
            notes.add("addons 目录创建失败: " + dir);
            return;
        }
        int loaded = 0;
        File[] entries = dir.listFiles(File::isDirectory);
        if (entries != null) {
            for (File addon : entries) {
                File mainJs = new File(addon, "main.js");
                if (mainJs.isFile()) {
                    try {
                        loadJsAddon(addon.getName(), mainJs);
                        loaded++;
                    } catch (Throwable t) {
                        plugin.getLogger().warning("[js:" + addon.getName() + "] 加载失败: " + t);
                    }
                }
            }
        }
        notes.add("JS 宿主已由 AddonKit 提供（内嵌 Rhino），加载扩展 " + loaded + " 个，目录: " + dir);
        plugin.getLogger().info("script-bridge: 已加载 " + loaded + " 个 JS 扩展。");
    }

    private void loadJsAddon(String name, File mainJs) throws Throwable {
        Context cx = Context.enter();
        try {
            cx.setLanguageVersion(Context.VERSION_ES6);
            Scriptable scope = cx.initStandardObjects();

            NativeObject bird = new NativeObject();
            bird.put("log", bird, fn(name + ".log", args -> {
                plugin.getLogger().info("[" + name + "] " + text(args));
                return null;
            }));
            bird.put("warn", bird, fn(name + ".warn", args -> {
                plugin.getLogger().warning("[" + name + "] " + text(args));
                return null;
            }));
            bird.put("broadcast", bird, fn(name + ".broadcast", args -> {
                Bukkit.broadcastMessage("§b[" + name + "]§f " + text(args));
                return null;
            }));
            bird.put("tell", bird, fn(name + ".tell", args -> {
                if (args.length >= 2 && args[0] instanceof Player p) {
                    p.sendMessage("§b[" + name + "]§f " + text(new Object[]{args[1]}));
                }
                return null;
            }));
            bird.put("getOnlineCount", bird, fn(name + ".count", args -> Bukkit.getOnlinePlayers().size()));
            bird.put("getPlayerNames", bird, fn(name + ".names", args -> {
                List<String> names = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
                return names;
            }));
            bird.put("runCommand", bird, fn(name + ".cmd", args -> {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), text(args));
                return null;
            }));
            bird.put("sendBotText", bird, fn(name + ".qq", args -> {
                qqSendText(text(args));
                return null;
            }));
            bird.put("onCommand", bird, fn(name + ".onCommand", args -> {
                if (args.length >= 2 && args[0] != null && args[1] instanceof Function f) {
                    registerAddonCommand(name, String.valueOf(args[0]), f, scope);
                }
                return null;
            }));
            bird.put("runTaskLater", bird, fn(name + ".later", args -> {
                if (args.length >= 2 && args[0] instanceof Function f) {
                    long delay = args[1] instanceof Number n ? n.longValue() : 1L;
                    Bukkit.getScheduler().runTaskLater(plugin,
                            () -> callJs(name, cx, scope, f, new Object[0]), Math.max(1, delay));
                }
                return 0;
            }));
            bird.put("getData", bird, fn(name + ".getData", args -> readStore(name, args)));
            bird.put("setData", bird, fn(name + ".setData", args -> {
                writeStore(name, args);
                return null;
            }));

            ScriptableObject.putProperty(scope, "Bird", bird);
            String source = Files.readString(mainJs.toPath(), StandardCharsets.UTF_8);
            cx.evaluateString(scope, source, name + "/main.js", 1, null);
        } finally {
            Context.exit();
        }
    }

    // ── 持久化（addons data 目录，重载不删，与 PenguinAgent 布局一致） ──

    private File storeDir(String addon) {
        File d = new File(plugin.getDataFolder(), "data/addons/data/" + addon);
        if (!d.isDirectory() && !d.mkdirs()) plugin.getLogger().warning("[" + addon + "] 数据目录创建失败");
        return d;
    }

    private Object readStore(String addon, Object[] args) {
        if (args.length < 2) return null;
        File f = new File(storeDir(addon), safe(String.valueOf(args[0])) + ".json");
        if (!f.isFile()) return null;
        try {
            return Files.readString(f.toPath(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private void writeStore(String addon, Object[] args) {
        if (args.length < 3) return;
        File f = new File(storeDir(addon), safe(String.valueOf(args[1])) + ".json");
        try {
            Files.writeString(f.toPath(), String.valueOf(args[2]), StandardCharsets.UTF_8);
        } catch (Exception e) {
            plugin.getLogger().warning("[" + addon + "] 写数据失败: " + e.getMessage());
        }
    }

    private static String safe(String key) {
        return key.replaceAll("[^A-Za-z0-9_.\\-\\u4e00-\\u9fa5]", "_");
    }

    // ── 命令注册与 JS 回调 ──

    private void registerAddonCommand(String addon, String name, Function jsFn, Scriptable scope) {
        try {
            Command cmd = new Command(name, "AddonKit 扩展命令 (" + addon + ")", "/" + name, List.of()) {
                @Override
                public boolean execute(CommandSender sender, String label, String[] args) {
                    Context cx = Context.enter();
                    try {
                        jsFn.call(cx, scope, scope, new Object[]{sender, label, args});
                    } catch (Throwable t) {
                        plugin.getLogger().warning("[" + addon + "] 命令 " + name + " 执行异常: " + t);
                    } finally {
                        Context.exit();
                    }
                    return true;
                }
            };
            commandMap().register("addonkit", cmd);
            registered.add(cmd);
            disposables.add(() -> {
                CommandMap m = commandMap();
                if (m != null) cmd.unregister(m);
            });
        } catch (Throwable t) {
            plugin.getLogger().warning("[" + addon + "] 注册命令 " + name + " 失败: " + t);
        }
    }

    private void callJs(String addon, Context cx, Scriptable scope, Function fn, Object[] args) {
        try {
            fn.call(cx, scope, scope, args);
        } catch (Throwable t) {
            plugin.getLogger().warning("[" + addon + "] 回调异常: " + t);
        }
    }

    /** Bird 方法构造辅助：Java lambda → Rhino Function。 */
    private Function fn(String debugName, java.util.function.Function<Object[], Object> impl) {
        return new org.mozilla.javascript.BaseFunction() {
            @Override
            public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
                try {
                    Object r = impl.apply(args);
                    return r == null ? Scriptable.NOT_FOUND : r;
                } catch (Throwable t) {
                    plugin.getLogger().warning("Bird." + debugName + " 异常: " + t);
                    return Scriptable.NOT_FOUND;
                }
            }
        };
    }

    /** QQ 桥：探测宿主 QQ 发送能力（QClient.sendTextToGroups），有则接通，无则降级。 */
    private void qqSendText(String text) {
        try {
            Class<?> q = Class.forName("agent.QClient");
            q.getMethod("sendTextToGroups", String.class, String.class)
                    .invoke(null, text, "AddonKit 扩展消息");
        } catch (Throwable t) {
            plugin.getLogger().info("QQ 桥未接通（宿主无 agent.QClient），消息仅记日志: " + text);
        }
    }

    private CommandMap commandMap() {
        try {
            Field f = Bukkit.getServer().getClass().getDeclaredField("commandMap");
            f.setAccessible(true);
            return (CommandMap) f.get(Bukkit.getServer());
        } catch (Throwable t) {
            return null;
        }
    }

    private static String text(Object[] a) {
        return a.length == 0 ? "" : String.valueOf(a[0]);
    }

    public List<String> notes() {
        return notes;
    }

    @Override
    public void close() {
        CommandMap map = commandMap();
        for (Command c : registered) {
            if (map != null) c.unregister(map);
        }
        registered.clear();
        disposables.forEach(Runnable::run);
        disposables.clear();
    }
}
