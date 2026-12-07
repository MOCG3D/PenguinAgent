package agent.provider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 配置文件自动升级系统（Java 手写版，原 KT object 语义 1:1）。 */
public final class ConfigUpgrader {

    private ConfigUpgrader() { }

    /** 自动补全缺失的配置字段，返回是否补全了至少一个字段。 */
    public static boolean fillMissing(Map<String, Object> defaults,
                                      java.util.function.Predicate<String> has,
                                      java.util.function.BiConsumer<String, Object> set) {
        boolean changed = false;
        for (Map.Entry<String, Object> entry : defaults.entrySet()) {
            if (!has.test(entry.getKey())) {
                set.accept(entry.getKey(), entry.getValue());
                changed = true;
            }
        }
        return changed;
    }

    /** 根据版本号升级已有配置项的值，返回是否修改了至少一个字段。 */
    public static boolean upgradeValues(int currentVersion,
                                        List<VersionedUpgrade> upgrades,
                                        java.util.function.Function<String, Object> get,
                                        java.util.function.BiConsumer<String, Object> set) {
        boolean changed = false;
        if (upgrades == null) return false;
        for (VersionedUpgrade upgrade : upgrades) {
            if (currentVersion < upgrade.toVersion) {
                for (Map.Entry<String, Object> entry : upgrade.values.entrySet()) {
                    Object current = get.apply(entry.getKey());
                    if (!java.util.Objects.equals(current, entry.getValue())) {
                        set.accept(entry.getKey(), entry.getValue());
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    /** 版本化升级条目（原 KT data class）。 */
    public static final class VersionedUpgrade {
        public final int toVersion;
        public final Map<String, Object> values;

        public VersionedUpgrade(int toVersion, Map<String, Object> values) {
            this.toVersion = toVersion;
            this.values = values == null ? new LinkedHashMap<>() : values;
        }

        public int getToVersion() { return toVersion; }
        public Map<String, Object> getValues() { return values; }
    }
}
