/* HuHoBot · Agent 指挥台（网页直接给 AI Agent 下任务；查询类可用，命令执行走 QQ 群审批）。 */
"use strict";

const tokenInput = document.getElementById("token");
const log = document.getElementById("log");
const statusLine = document.getElementById("status");
const taskBox = document.getElementById("task");
const sendBtn = document.getElementById("sendBtn");
const stopBtn = document.getElementById("stopBtn");

let sessionId = sessionStorage.getItem("huhobot_agent_session") || "";
let pollTimer = null;
let lastOutputCount = 0;

function saveToken(value) { localStorage.setItem("huhobot_token", value.trim()); }
tokenInput.value = localStorage.getItem("huhobot_token") || "";

function authHeaders() {
    const headers = { "Content-Type": "application/json" };
    if (tokenInput.value.trim()) headers["Authorization"] = "Bearer " + tokenInput.value.trim();
    return headers;
}

async function api(path, options) {
    const response = await fetch(path, Object.assign({ headers: authHeaders() }, options || {}));
    const text = await response.text();
    let data = {};
    try { data = JSON.parse(text); } catch (ignored) { }
    return { ok: response.ok, status: response.status, data };
}

function addMsg(kind, text) {
    const div = document.createElement("div");
    div.className = "msg " + kind;
    div.textContent = text;
    log.appendChild(div);
    log.scrollTop = log.scrollHeight;
}

function setBusy(busy) {
    sendBtn.disabled = busy;
    stopBtn.disabled = !busy;
}

function setStatus(text) { statusLine.textContent = text; }

async function sendTask() {
    const task = taskBox.value.trim();
    if (!task) { setStatus("请输入任务描述。"); return; }
    setBusy(true);
    addMsg("user", task);
    taskBox.value = "";
    setStatus("正在发起任务…");
    const result = await api("/api/agent/start", { method: "POST", body: JSON.stringify({ task }) });
    if (!result.ok || !result.data.ok) {
        addMsg("sys", "发起失败：" + (result.data.error || ("HTTP " + result.status)) +
            (result.status === 401 ? "（请先在管理控制台登录获取 Token）" : ""));
        setBusy(false);
        setStatus("空闲");
        return;
    }
    sessionId = result.data.sessionId;
    sessionStorage.setItem("huhobot_agent_session", sessionId);
    lastOutputCount = 0;
    addMsg("sys", "任务已受理（" + sessionId.slice(0, 8) + "…），输出将实时显示。");
    startPolling();
}

async function stopTask() {
    if (!sessionId) return;
    await api("/api/agent/stop", { method: "POST", body: JSON.stringify({ sessionId }) });
    addMsg("sys", "已请求紧急停止。");
}

function startPolling() {
    if (pollTimer) clearInterval(pollTimer);
    pollTimer = setInterval(pollOnce, 1500);
    pollOnce();
}

async function pollOnce() {
    if (!sessionId) { if (pollTimer) clearInterval(pollTimer); return; }
    const result = await api("/api/agent/session?id=" + encodeURIComponent(sessionId));
    if (!result.ok || !result.data.ok) {
        if (result.status === 404) {
            addMsg("sys", "会话已结束或不存在。");
            if (pollTimer) clearInterval(pollTimer);
            setBusy(false);
            setStatus("空闲");
        }
        return;
    }
    const session = result.data.session;
    const output = session.output || [];
    for (let i = lastOutputCount; i < output.length; i++) addMsg("bot", output[i]);
    lastOutputCount = output.length;
    const state = session.stopped ? "已停止" : session.finished ? "已完成"
        : session.running ? "执行中（第 " + session.stepsUsed + " 步）" : session.waiting ? "等待中" : "排队中";
    setStatus("状态：" + state + " · 输出 " + output.length + " 段");
    if (session.finished || session.stopped) {
        if (pollTimer) clearInterval(pollTimer);
        setBusy(false);
        setStatus("空闲 · " + state);
    }
}

taskBox.addEventListener("keydown", (event) => {
    if ((event.ctrlKey || event.metaKey) && event.key === "Enter") { event.preventDefault(); sendTask(); }
});

/* 恢复上次会话的输出 */
if (sessionId) {
    setBusy(true);
    startPolling();
}
