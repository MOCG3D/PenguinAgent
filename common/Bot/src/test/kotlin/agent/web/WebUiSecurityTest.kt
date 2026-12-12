package agent.web

import agent.HuHoBot
import agent.provider.BotShared
import java.lang.reflect.Proxy
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import kotlin.test.*

class WebUiSecurityTest {
    private fun request(port: Int, path: String, method: String = "GET", body: String? = null,
                        bearer: String? = null, origin: String? = null,
                        secFetchSite: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 5000; c.requestMethod = method
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
        if (origin != null) c.setRequestProperty("Origin", origin)
        if (secFetchSite != null) c.setRequestProperty("Sec-Fetch-Site", secFetchSite)
        if (body != null) {
            c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect(); return code to text
    }

    @Test fun realHttpServerRejectsUnauthorisedRequestsAndConnectsAgentRoutes() {
        val previous = BotShared.getPluginOrNull()
        val dir = Files.createTempDirectory("web-security").toFile()
        val port = ServerSocket(0).use { it.localPort }
        val plugin = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HuHoBot::class.java)) { _, method, _ ->
            when (method.name) {
                "getWebUiPort" -> port
                "getWebUiBindAddress" -> "127.0.0.1"
                "getDataDirectory" -> dir
                "getGameCommandPath" -> "/huhobot"
                "getAgentConfig" -> null
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        } as HuHoBot
        try {
            BotShared.setInstance(plugin)
            val fixturePassword = "fixture-" + java.util.UUID.randomUUID()
            assertTrue(WebUiPassword.changePassword(fixturePassword))
            WebUiServer.start()
            for (path in listOf("/api/config", "/api/management/state", "/api/agent/list", "/api/agent/session?id=missing")) {
                assertEquals(401, request(port, path).first, path)
            }
            for (path in listOf("/api/agent/start", "/api/agent/stop", "/api/password", "/api/config")) {
                assertEquals(401, request(port, path, "POST", "{}").first, path)
            }
            val login = request(port, "/api/login", "POST", com.alibaba.fastjson.JSON.toJSONString(mapOf("password" to fixturePassword)))
            assertEquals(200, login.first)
            val token = com.alibaba.fastjson.JSON.parseObject(login.second).getString("token")
            assertEquals(200, request(port, "/api/agent/list", bearer = token).first)
            assertEquals(404, request(port, "/api/agent/session?id=missing", bearer = token).first)
            assertEquals(503, request(port, "/api/agent/start", "POST", "{\"task\":\"fixture\"}", token).first)
            assertEquals(401, request(port, "/api/agent/stop", "POST", "{}", "invalid-token").first)
            WebUiServer.invalidateAllTokens()
            assertEquals(401, request(port, "/api/agent/list", bearer = token).first)
        } finally {
            WebUiServer.stop(); BotShared.setInstance(previous); dir.deleteRecursively()
        }
    }

    @Test fun loginAttemptsAreRateLimited() {
        val previous = BotShared.getPluginOrNull()
        val dir = Files.createTempDirectory("web-rate").toFile()
        val port = ServerSocket(0).use { it.localPort }
        val plugin = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HuHoBot::class.java)) { _, method, _ ->
            when (method.name) {
                "getWebUiPort" -> port
                "getWebUiBindAddress" -> "127.0.0.1"
                "getDataDirectory" -> dir
                "getGameCommandPath" -> "/huhobot"
                else -> null
            }
        } as HuHoBot
        try {
            BotShared.setInstance(plugin); WebUiServer.start()
            val codes = (1..12).map { request(port, "/api/login", "POST", "{\"password\":\"wrong\"}").first }
            assertTrue(429 in codes, "brute force must receive 429")
        } finally { WebUiServer.stop(); BotShared.setInstance(previous); dir.deleteRecursively() }
    }
}
