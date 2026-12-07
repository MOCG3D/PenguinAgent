package agent.tools;

/** 可取消任务（抽象类：Kotlin 编译器对 Java 接口返回同项目接口的解析有限制，故用抽象类）。 */
public abstract class Cancelable {
    public abstract void cancel();

    /** 空实现（任务已完成或无需取消）。 */
    public static Cancelable noop() {
        return new Cancelable() {
            @Override
            public void cancel() { }
        };
    }
}
