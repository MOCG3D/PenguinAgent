package agent.events.commands;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 指令注解：标记在 BaseCommand 子类的方法上，声明该方法可处理的指令名称与面板描述。 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Commands {
    /** 指令名，同时作为 QQ 指令面板中的名称。 */
    String command();

    /** 指令说明，同时作为 QQ 指令面板中的描述。 */
    String describe();

    /** 是否仅管理员可用，同时写入 QQ 指令面板的 only_admin。 */
    boolean onlyAdmin() default false;
}
