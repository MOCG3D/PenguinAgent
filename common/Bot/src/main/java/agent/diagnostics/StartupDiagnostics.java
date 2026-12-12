package agent.diagnostics;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Independent startup observer: never relies on the Minecraft tick or waits for it. */
public final class StartupDiagnostics implements AutoCloseable {
    private final File file;
    private final Consumer<String> log;
    private final ConcurrentLinkedQueue<String> entries = new ConcurrentLinkedQueue<>();
    private final ScheduledExecutorService observer;
    private volatile Thread owner;
    private volatile String phase = "queued";
    private volatile long since = System.nanoTime();
    private volatile boolean closed;

    public StartupDiagnostics(File file, Consumer<String> log) {
        this.file = file;
        this.log = log;
        observer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "HuHoBot-StartupDiagnostics");
            thread.setDaemon(true);
            return thread;
        });
        observer.scheduleWithFixedDelay(this::observe, 1, 5, TimeUnit.SECONDS);
    }

    public void step(String name, Runnable action) {
        if (closed) throw new IllegalStateException("Startup observer already closed");
        phase = name;
        since = System.nanoTime();
        owner = Thread.currentThread();
        record("BEGIN " + name + " thread=" + owner.getName());
        try {
            action.run();
            record("END " + name + " durationMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since));
        } catch (Throwable error) {
            failure(error);
            throw error;
        } finally {
            owner = null;
        }
    }

    private void record(String message) {
        String line = "[HuHoBot-Startup] " + message;
        entries.add(line);
        log.accept(line);
    }

    public void failure(Throwable error) {
        StringWriter text = new StringWriter();
        error.printStackTrace(new PrintWriter(text));
        // Startup exceptions can contain addresses or configuration values: use the shared redactor.
        String safe = agent.provider.LogSafety.clean(text.toString());
        entries.add("[HuHoBot-Startup] FAILED phase=" + phase + "\n" + safe);
        log.accept("[HuHoBot-Startup] FAILED phase=" + phase + " type=" + error.getClass().getSimpleName()
            + "; details: data/logs/startup-debug.log");
    }

    private void observe() {
        Thread thread = owner;
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since);
        if (!closed && thread != null && elapsed >= 5000) {
            StringBuilder dump = new StringBuilder("[HuHoBot-Startup] SLOW phase=")
                .append(phase).append(" elapsedMs=").append(elapsed)
                .append(" thread=").append(thread.getName()).append(" state=").append(thread.getState());
            for (StackTraceElement frame : thread.getStackTrace()) dump.append("\n\tat ").append(frame);
            entries.add(dump.toString());
            log.accept(dump.toString());
        }
        flush();
    }

    private void flush() {
        try {
            if (entries.isEmpty()) return;
            File parent = file.getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());
            if (file.length() > 2L * 1024 * 1024) {
                Files.move(file.toPath(), new File(parent, file.getName() + ".previous").toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            StringBuilder text = new StringBuilder();
            for (String entry; (entry = entries.poll()) != null;) text.append(entry).append('\n');
            Files.write(file.toPath(), text.toString().getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception error) {
            log.accept("[HuHoBot-Startup] Cannot write diagnostic log: " + error.getClass().getSimpleName());
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        observer.execute(this::flush);
        observer.shutdown();
    }
}
