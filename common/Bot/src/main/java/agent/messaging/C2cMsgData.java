package agent.messaging;

import com.alibaba.fastjson.annotation.JSONField;
import java.util.List;

/**
 * 单聊消息 payload：在官方 V2MsgData 基础上支持 suggest_prompt 自动建议
 * （官方 20261218 新增：单聊文本/Markdown/流式消息可携带，单条最多 3 条、
 * 每条建议最多 20 个汉字）。
 *
 * fastjson 按 getter 名序列化：getSuggest_prompt → "suggest_prompt"。
 */
public class C2cMsgData extends io.github.kloping.qqbot.http.data.V2MsgData {

    private List<String> suggest_prompt;

    public List<String> getSuggest_prompt() { return suggest_prompt; }

    public void setSuggest_prompt(List<String> suggest_prompt) { this.suggest_prompt = suggest_prompt; }

    @JSONField(serialize = false)
    public boolean hasSuggestions() {
        return suggest_prompt != null && !suggest_prompt.isEmpty();
    }
}
