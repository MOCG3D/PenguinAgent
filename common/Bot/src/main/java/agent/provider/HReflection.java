package agent.provider;

import java.lang.reflect.Field;

public final class HReflection {
    private HReflection() { }

    public static Object findFieldByType(Object instance, String type) throws IllegalAccessException {
        Class<?> clazz = instance.getClass();
        for (Field field : clazz.getDeclaredFields()) {
            if (!field.getType().getName().endsWith(type)) continue;
            field.setAccessible(true);
            return field.get(instance);
        }
        return null;
    }
}
