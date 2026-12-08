package agent.velocity;

import java.lang.reflect.Method;

/** 宿主 Component 类型来自真实 sendMessage 参数，避免单 jar 重定位造成 NoSuchMethodError（原 KT object）。 */
public final class HostText {
    private HostText() { }

    public static void send(Object target, String text) {
        try {
            Method send = null;
            for (Method method : target.getClass().getMethods()) {
                if (method.getName().equals("sendMessage") && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].getName().endsWith(".Component")) {
                    send = method;
                    break;
                }
            }
            if (send == null) return;
            Class<?> type = send.getParameterTypes()[0];
            Object component = type.getMethod("text", String.class).invoke(null, text);
            send.setAccessible(true);
            send.invoke(target, component);
        } catch (Throwable ignored) { }
    }
}
