package agent.spigot.manager;

import agent.spigot.HuHoBotTask;
import agent.tools.Cancelable;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.lang.reflect.Method;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * Owns scheduling and cancellation; a failed native dispatch must never fall through
 * to another scheduler（原 KT object 语义 1:1，Java 手写版）。
 */
public final class FoliaScheduler {
    private static final ThreadLocal<Boolean> CONTEXT = new ThreadLocal<>();
    private static volatile Boolean nativeFlag;
    private static volatile ServerMode detected;
    private static volatile ServerMode configured;
    private static final Cancelable NOOP = new Cancelable() {
        @Override
        public void cancel() { }
    };

    private FoliaScheduler() { }

    /** auto keeps the runtime answer; explicit values let a hybrid owner choose scheduling. */
    public static void configure(ServerMode mode) { configured = mode; }

    public static ServerMode mode() {
        ServerMode result = configured;
        if (result != null) return result;
        result = detected;
        if (result != null) return result;
        result = detectMode();
        detected = result;
        return result;
    }

    private static ServerMode detectMode() {
        // Probe existence, not the name constant: comparing strings would report FOLIA everywhere.
        boolean present;
        try {
            Class.forName(ServerMode.ServerModeDetector.REGION_CLASS);
            present = true;
        } catch (Throwable ignored) {
            present = false;
        }
        boolean finalPresent = present;
        return ServerMode.ServerModeDetector.detect(ignored -> finalPresent);
    }

    public static boolean detectRuntime() {
        return nativeApi();
    }

    public static boolean isFolia() { return mode() != ServerMode.PAPER; }

    private static boolean nativeApi() {
        Boolean flag = nativeFlag;
        if (flag != null) return flag;
        boolean value = false;
        try {
            Class.forName(ServerMode.ServerModeDetector.REGION_CLASS);
            value = true;
        } catch (Throwable ignored) { }
        nativeFlag = value;
        return value;
    }

    /** Regionised call with a hybrid-only fallback; a strict Folia failure is never silently downgraded. */
    private static <T> T scheduling(Supplier<T> regionised, Supplier<T> legacy) {
        if (mode() == ServerMode.PAPER) return legacy.get();
        try {
            return regionised.get();
        } catch (Throwable error) {
            if (mode() == ServerMode.HYBRID) return legacy.get();
            throw error;
        }
    }

    public static boolean isGlobalThread() {
        if (!nativeApi()) return Bukkit.isPrimaryThread();
        try {
            Object result = Bukkit.class.getMethod("isGlobalTickThread").invoke(null);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isTickThread() {
        if (Boolean.TRUE.equals(CONTEXT.get()) || Bukkit.isPrimaryThread()) return true;
        if (!nativeApi()) return false;
        for (String name : Arrays.asList(
            "ca.spottedleaf.moonrise.common.util.TickThread",
            "io.papermc.paper.util.TickThread")) {
            try {
                Object answer = Class.forName(name).getMethod("isTickThread").invoke(null);
                if (answer instanceof Boolean) return (Boolean) answer;
            } catch (Throwable ignored) { }
        }
        return isGlobalThread();
    }

    public static boolean owns(Entity entity) {
        if (!nativeApi()) return Bukkit.isPrimaryThread();
        try {
            Object result = Bukkit.class.getMethod("isOwnedByCurrentRegion", Entity.class)
                .invoke(null, entity);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Object invoke(Object target, String api, String name, Object... args) {
        try {
            Class<?> type = Class.forName("io.papermc.paper.threadedregions.scheduler." + api);
            for (Method method : type.getMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
                boolean match = true;
                for (int i = 0; i < method.getParameterTypes().length; i++) {
                    Class<?> t = method.getParameterTypes()[i];
                    Object v = args[i];
                    if (v != null && !t.isInstance(v) && !(t.isPrimitive() && v instanceof Number)) {
                        match = false;
                        break;
                    }
                }
                if (!match) continue;
                try {
                    return method.invoke(target, args);
                } catch (InvocationTargetException wrapped) {
                    throw wrapped.getTargetException();
                }
            }
            throw new IllegalStateException("Missing scheduler operation " + name + "/" + args.length);
        } catch (RuntimeException error) {
            throw error;
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    private static Object scheduler(String name) {
        try {
            return Bukkit.getServer().getClass().getMethod(name).invoke(Bukkit.getServer());
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    private static Cancelable wrap(Object handle) {
        if (handle == null) return NOOP;
        return new Cancelable() {
            @Override
            public void cancel() {
                invoke(handle, "ScheduledTask", "cancel");
            }
        };
    }

    private static Consumer<Object> consumer(Plugin plugin, Runnable task, boolean tick) {
        return ignored -> {
            if (!plugin.isEnabled()) return;
            Boolean previous = CONTEXT.get();
            if (tick) CONTEXT.set(true);
            try {
                task.run();
            } catch (Throwable error) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE, "Scheduled operation failed", error);
            } finally {
                if (previous == null) CONTEXT.remove();
                else CONTEXT.set(previous);
            }
        };
    }

    public static Cancelable runNow(Plugin plugin, Runnable task) {
        return scheduling(
            () -> wrap(invoke(scheduler("getGlobalRegionScheduler"), "GlobalRegionScheduler",
                "run", plugin, consumer(plugin, task, true))),
            () -> new HuHoBotTask(Bukkit.getScheduler().runTask(plugin, task)));
    }

    public static Cancelable runLater(Plugin plugin, long delayTicks, Runnable task) {
        return scheduling(
            () -> wrap(invoke(scheduler("getGlobalRegionScheduler"), "GlobalRegionScheduler",
                "runDelayed", plugin, consumer(plugin, task, true), Math.max(delayTicks, 1))),
            () -> new HuHoBotTask(Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(delayTicks, 1))));
    }

    public static Cancelable runTimer(Plugin plugin, long delayTicks, long periodTicks, Runnable task) {
        return scheduling(
            () -> wrap(invoke(scheduler("getGlobalRegionScheduler"), "GlobalRegionScheduler",
                "runAtFixedRate", plugin, consumer(plugin, task, true),
                Math.max(delayTicks, 1), Math.max(periodTicks, 1))),
            () -> new HuHoBotTask(Bukkit.getScheduler().runTaskTimer(plugin, task,
                Math.max(delayTicks, 1), Math.max(periodTicks, 1))));
    }

    public static Cancelable runAsync(Plugin plugin, Runnable task) {
        return scheduling(
            () -> wrap(invoke(scheduler("getAsyncScheduler"), "AsyncScheduler",
                "runNow", plugin, consumer(plugin, task, false))),
            () -> new HuHoBotTask(Bukkit.getScheduler().runTaskAsynchronously(plugin, task)));
    }

    public static Cancelable runAsyncTimer(Plugin plugin, long delayTicks, long periodTicks, Runnable task) {
        return scheduling(
            () -> wrap(invoke(scheduler("getAsyncScheduler"), "AsyncScheduler",
                "runAtFixedRate", plugin, consumer(plugin, task, false),
                Math.max(delayTicks, 1) * 50L, Math.max(periodTicks, 1) * 50L, TimeUnit.MILLISECONDS)),
            () -> new HuHoBotTask(Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, task,
                Math.max(delayTicks, 1), Math.max(periodTicks, 1))));
    }

    public static Cancelable runForEntity(Plugin plugin, Entity entity, Runnable task) {
        return runForEntityLater(plugin, entity, 1, task, () -> { });
    }

    public static Cancelable runForEntityLater(Plugin plugin, Entity entity, long delay,
                                               Runnable task, Runnable retired) {
        if (mode() == ServerMode.PAPER) return runLater(plugin, delay, task);
        Object owner;
        try {
            owner = entity.getClass().getMethod("getScheduler").invoke(entity);
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
        return wrap(invoke(owner, "EntityScheduler", "runDelayed",
            plugin, consumer(plugin, task, true), retired, Math.max(delay, 1)));
    }

    public static Cancelable runAt(Plugin plugin, Location location, Runnable task) {
        return scheduling(
            () -> wrap(invoke(scheduler("getRegionScheduler"), "RegionScheduler",
                "run", plugin, location, consumer(plugin, task, true))),
            () -> runNow(plugin, task));
    }

    public static void forEntity(Plugin plugin, Entity entity, Runnable task) {
        if (owns(entity)) task.run();
        else runForEntity(plugin, entity, task);
    }

    public static <T> CompletableFuture<T> entityFuture(Plugin plugin, Entity entity, Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable run = () -> {
            try {
                result.complete(action.get());
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        };
        try {
            if (owns(entity)) run.run();
            else runForEntityLater(plugin, entity, 1, run, () -> result.complete(null));
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
        return result.orTimeout(5, TimeUnit.SECONDS);
    }

    public static <T> CompletableFuture<T> globalFuture(Plugin plugin, Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable run = () -> {
            try {
                result.complete(action.get());
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        };
        try {
            if (isGlobalThread()) run.run();
            else runNow(plugin, run);
        } catch (Throwable error) {
            result.completeExceptionally(error);
        }
        return result;
    }
}
