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

    /**
     * 互动召回消息（官方能力）：用户主动与机器人对话后，未来 30 天内可下发，
     * 周期分别为当天/1-3天/3-7天/7-30天，每周期一条；发消息时以 is_wakeup 声明使用该能力。
     */
    private Boolean is_wakeup;

    public List<String> getSuggest_prompt() { return suggest_prompt; }

    public void setSuggest_prompt(List<String> suggest_prompt) { this.suggest_prompt = suggest_prompt; }

    public Boolean getIs_wakeup() { return is_wakeup; }

    public void setIs_wakeup(Boolean is_wakeup) { this.is_wakeup = is_wakeup; }

    @JSONField(serialize = false)
    public boolean hasSuggestions() {
        return suggest_prompt != null && !suggest_prompt.isEmpty();
    }
}
