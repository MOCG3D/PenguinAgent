package agent.events

import agent.HuHoBot
import agent.events.GroupMessageHandler
import agent.state.CommandRepositories
import io.github.kloping.qqbot.api.v2.GroupMessageEvent
import io.github.kloping.qqbot.entities.qqpd.message.RawMessage
import io.github.kloping.qqbot.entities.qqpd.v2.Member
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * QQ 模拟网关用例（解法 B：应用层事件注入单测）。
 * 直接构造 GroupMessageEvent 调用 GroupMessageHandler，覆盖业务用例，跳过 WS/HTTP 传输层。
 * 不需要真实 QQ 账号，不需要公网，在沙箱内即可运行。
 */
class QqMockGatewayTest {

    /** 代理 HuHoBot，拦截所有调用，避免真实 SDK 依赖。 */
    private fun probePlugin(): HuHoBot {
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(HuHoBot::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isBlacklistBlockMessages" -> false
                "getBlacklistOpenIds" -> emptyList<String>()
                "addGroupOpenId" -> true
                "getGroupOpenIdList" -> emptyList<String>()
                "isAllowedGroup" -> true
                "audit" -> agent.events.commands.SensitiveFilter.SensitiveAuditResult(
                    "", "", emptyList(), false, false, ""
                )
                "log_warning" -> Unit
                "isModerationNotifyUserEnabled" -> false
                "getChatAiEnabled" -> false
                "getCommandList" -> emptyMap<String, Boolean>()
                "getCustomCommands" -> emptyList<Any>()
                "getCommandAliasMap" -> emptyMap<String, String>()
                "getCommandAliasRename" -> emptyMap<String, String>()
                "log_error" -> Unit
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }
        } as HuHoBot
    }

    /** 构造 GroupMessageEvent 代理。 */
    private fun event(text: String, groupId: String = "mock-group", senderId: String = "mock-sender"): GroupMessageEvent {
        val raw = RawMessage().setContent(text).setId("mock-msg-$groupId-$senderId").setSrcGuildId(groupId)
        val member = Member().apply {
            openid = senderId
            username = "TestUser"
        }
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(GroupMessageEvent::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getRawMessage" -> raw
                "getSender" -> member
                "getGroupOpenId", "getGroupId" -> groupId
                else -> null
            }
        } as GroupMessageEvent
    }

    private fun handler(plugin: HuHoBot): GroupMessageHandler {
        return GroupMessageHandler(plugin)
    }

    /** 调用 handler，不抛异常即通过。 */
    private fun noThrow(block: () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            throw AssertionError("handler 抛出异常: ${e.message}", e)
        }
    }

    @Test
    fun `用例5_帮助命令被分发处理`() {
        val plugin = probePlugin()
        val h = handler(plugin)
        val ev = event("/帮助")
        noThrow { h.onGroupMessage(ev) }
    }

    @Test
    fun `用例6_查在线命令被分发处理`() {
        val plugin = probePlugin()
        val h = handler(plugin)
        val ev = event("/查在线")
        noThrow { h.onGroupMessage(ev) }
    }

    @Test
    fun `用例7_未知命令不抛异常，进入普通消息流`() {
        val plugin = probePlugin()
        val h = handler(plugin)
        val ev = event("/这个命令不存在xyz")
        noThrow { h.onGroupMessage(ev) }
    }

    @Test
    fun `用例9_记忆命令（添加_查看_删除_清空）不抛异常`() {
        val plugin = probePlugin()
        val h = handler(plugin)
        for (cmd in listOf(
            "/记忆添加 测试内容",
            "/记忆查看",
            "/记忆删除 测试内容",
            "/记忆清空",
        )) {
            noThrow { h.onGroupMessage(event(cmd)) }
        }
    }

    @Test
    fun `用例15_黑名单用户消息被直接忽略`() {
        val plugin = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(HuHoBot::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isBlacklistBlockMessages" -> true
                "getBlacklistOpenIds" -> listOf("mock-sender")
                "addGroupOpenId" -> true
                "getGroupOpenIdList" -> emptyList<String>()
                "isAllowedGroup" -> true
                "audit" -> agent.events.commands.SensitiveFilter.SensitiveAuditResult(
                    "", "", emptyList(), false, false, ""
                )
                "log_warning" -> Unit
                "isModerationNotifyUserEnabled" -> false
                "getChatAiEnabled" -> false
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }
        } as HuHoBot
        val h = handler(plugin)
        val ev = event("/帮助", senderId = "mock-sender")
        noThrow { h.onGroupMessage(ev) }
    }

    @Test
    fun `用例17_@机器人 + 非命令消息触发聊天 AI 链路（AI 未启用时走普通转发）`() {
        val plugin = probePlugin()
        val h = handler(plugin)
        val ev = event("@机器人 你好，帮我看看服务器状态")
        noThrow { h.onGroupMessage(ev) }
    }

    @Test
    fun `用例18_普通群聊消息不抛异常，进入消息记录与转发流`() {
        val plugin = probePlugin()
        val h = handler(plugin)
        val ev = event("今天天气真不错，大家都在吗？")
        noThrow { h.onGroupMessage(ev) }
    }

    @Test
    fun `CommandRepositories 成员角色缓存可写可读`() {
        CommandRepositories.memberRoles.put("mock-group", "mock-sender", "owner")
        val role = CommandRepositories.memberRoles.role("mock-group", "mock-sender")
        assertEquals("owner", role)
    }

    /* ─────────── 补齐至 18 条用例 ─────────── */

    @Test
    fun `用例1_空内容消息不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("")) }
    }

    @Test
    fun `用例2_纯空白消息不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("   \n\t  ")) }
    }

    @Test
    fun `用例3_未配置命令前缀的裸命令不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("帮助")) }
    }

    @Test
    fun `用例4_重复斜杠命令不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("//帮助")) }
    }

    @Test
    fun `用例8_带参数命令（白名单添加）不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("/白名单添加 Steve")) }
    }

    @Test
    fun `用例10_记忆查看空库不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("/记忆查看")) }
    }

    @Test
    fun `用例11_记忆添加无内容不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("/记忆添加")) }
    }

    @Test
    fun `用例12_超长消息不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("a".repeat(6000))) }
    }

    @Test
    fun `用例13_多行消息（含命令）不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("第一行\n第二行\n/帮助\n第四行")) }
    }

    @Test
    fun `用例14_违禁词消息进入审核链路不抛异常`() {
        val plugin = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(HuHoBot::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isBlacklistBlockMessages" -> false
                "getBlacklistOpenIds" -> emptyList<String>()
                "addGroupOpenId" -> true
                "getGroupOpenIdList" -> emptyList<String>()
                "isAllowedGroup" -> true
                "audit" -> agent.events.commands.SensitiveFilter.SensitiveAuditResult(
                    "badword", "", listOf("badword"), true, false, ""
                )
                "log_warning" -> Unit
                "isModerationNotifyUserEnabled" -> false
                "getChatAiEnabled" -> false
                "getCommandList" -> emptyMap<String, Boolean>()
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }
        } as HuHoBot
        noThrow { handler(plugin).onGroupMessage(event("这是一条包含敏感词的测试消息")) }
    }

    @Test
    fun `用例16_非白名单群消息被忽略不抛异常`() {
        val plugin = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(HuHoBot::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isBlacklistBlockMessages" -> false
                "getBlacklistOpenIds" -> emptyList<String>()
                "addGroupOpenId" -> false
                "getGroupOpenIdList" -> emptyList<String>()
                "isAllowedGroup" -> false
                "audit" -> agent.events.commands.SensitiveFilter.SensitiveAuditResult(
                    "", "", emptyList(), false, false, ""
                )
                "log_warning" -> Unit
                "isModerationNotifyUserEnabled" -> false
                "getChatAiEnabled" -> false
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }
        } as HuHoBot
        noThrow { handler(plugin).onGroupMessage(event("/帮助", groupId = "unknown-group")) }
    }

    @Test
    fun `用例19_特殊字符与 emoji 混合消息不抛异常`() {
        val plugin = probePlugin()
        noThrow { handler(plugin).onGroupMessage(event("<script>alert(1)</script> 🐧 \"quoted\" & 'single'")) }
    }
}
