package agent.tools;

import java.util.List;
import java.util.Set;
/** 公共入口。 */
public final class CollectionUtils {
    private CollectionUtils() { }
    public static java.util.List<java.util.List<String>> chunkSet(java.util.Set<String> set, int size) {
        return ToolsImpl.chunkSet(set, size);
    }
    public static java.util.List<String> searchInSet(java.util.Set<String> set, String keyword) {
        return ToolsImpl.searchInSet(set, keyword);
    }
}
