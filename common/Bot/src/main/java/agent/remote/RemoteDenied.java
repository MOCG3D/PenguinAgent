package agent.remote;

/** 远程操作被拒绝（原 KT 顶层 class）。 */
public class RemoteDenied extends IllegalArgumentException {
    public final int code;

    public RemoteDenied(int code, String message) {
        super(message);
        this.code = code;
    }
}
