package agent.state;

import agent.datapack.StoredCommandSettings;
import java.io.File;
import java.util.Collections;

/** 群命令运行状态的统一入口（原 KT object 语义 1:1）。 */
public final class CommandRepositories {
    private static final HumanReadableStateFile STATE_FILE = new HumanReadableStateFile();

    public static final AdministratorRepository administrators =
        new AdministratorRepository(CommandRepositories::save);
    public static final GroupSettingsRepository groupSettings =
        new GroupSettingsRepository(CommandRepositories::save);
    public static final BindingRepository bindings =
        new BindingRepository(CommandRepositories::save);
    public static final MemberRoleCache memberRoles =
        new MemberRoleCache(CommandRepositories::save);

    private CommandRepositories() { }

    public static AdministratorRepository getAdministrators() { return administrators; }
    public static GroupSettingsRepository getGroupSettings() { return groupSettings; }
    public static BindingRepository getBindings() { return bindings; }
    public static MemberRoleCache getMemberRoles() { return memberRoles; }

    /** 在插件数据目录中加载状态；没有数据目录时退化为内存存储。 */
    public static synchronized void initialize(File dataDirectory,
                                               kotlin.jvm.functions.Function1<String, kotlin.Unit> log) {
        StoredCommandSettings snapshot = STATE_FILE.initialize(dataDirectory,
            log != null ? log : (message) -> kotlin.Unit.INSTANCE);
        administrators.replaceAll(snapshot.getAdministrators());
        groupSettings.replaceAll(snapshot.getAdministratorModes(), snapshot.getFullForwarding());
        bindings.replaceAll(snapshot.getBindings());
        memberRoles.replaceAll(snapshot.getMemberRoles());
    }

    public static synchronized void initialize(File dataDirectory) {
        initialize(dataDirectory, null);
    }

    private static synchronized void save() {
        STATE_FILE.save(new StoredCommandSettings(
            administrators.snapshot(),
            Collections.emptyMap(),
            groupSettings.administratorModeSnapshot(),
            groupSettings.fullForwardingSnapshot(),
            bindings.snapshot(),
            memberRoles.snapshot()));
    }
}
