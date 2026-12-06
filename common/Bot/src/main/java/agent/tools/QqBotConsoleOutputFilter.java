package agent.tools;

import java.io.PrintStream;

/** 屏蔽 QQ Bot SDK 直接写入 System.out 的输出（按调用栈类名过滤）。 */
public final class QqBotConsoleOutputFilter {
    private static final String BLOCKED_PACKAGE_PREFIX = "io.github.kloping.qqbot.";
    private static PrintStream originalOutput = null;
    private static PrintStream filteredOutput = null;

    private QqBotConsoleOutputFilter() { }

    public static synchronized void install() {
        if (filteredOutput != null) return;
        PrintStream current = System.out;
        PrintStream replacement = new PackageFilteringPrintStream(current, BLOCKED_PACKAGE_PREFIX);
        System.setOut(replacement);
        originalOutput = current;
        filteredOutput = replacement;
    }

    public static synchronized void uninstall() {
        PrintStream replacement = filteredOutput;
        if (replacement == null) return;
        PrintStream original = originalOutput;
        replacement.flush();
        if (System.out == replacement && original != null) System.setOut(original);
        filteredOutput = null;
        originalOutput = null;
    }

    private static final class PackageFilteringPrintStream extends PrintStream {
        private final PrintStream delegate;
        private final String blockedPackagePrefix;

        PackageFilteringPrintStream(PrintStream delegate, String blockedPackagePrefix) {
            super(delegate, true);
            this.delegate = delegate;
            this.blockedPackagePrefix = blockedPackagePrefix;
        }

        @Override
        public void write(int value) {
            if (!isBlockedCaller()) super.write(value);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) {
            if (!isBlockedCaller()) super.write(buffer, offset, length);
        }

        @Override
        public void flush() {
            delegate.flush();
        }

        @Override
        public void close() {
            // System.out 的原始输出流属于运行环境，只刷新但不关闭。
            flush();
        }

        @Override
        public boolean checkError() {
            return delegate.checkError();
        }

        private boolean isBlockedCaller() {
            for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                if (frame.getClassName().startsWith(blockedPackagePrefix)) return true;
            }
            return false;
        }
    }
}
