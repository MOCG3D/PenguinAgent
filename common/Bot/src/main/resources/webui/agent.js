/* HuHoBot · Agent 指挥台（网页直接给 AI Agent 下任务；查询类可用，命令执行走 QQ 群审批）。 */
'use strict';

const THINK_LEVELS = ["none", "minimal", "low", "medium", "high", "xhigh", "max"];

// DOM
const tokenInput = document.getElementById("token");
const sessionsList = document.getElementById("sessions-list");
const newSessionBtn = document.getElementById("new-session-btn");
const mainTitle = document.getElementById("main-title");
const messagesWrap = document.getElementById("messages-wrap");
const emptyState = document.getElementById("empty-state");
const taskInput = document.getElementById("task-input");
const sendBtn = document.getElementById("send-btn");
const stopBtn = document.getElementById("stop-btn");
const thinkSlider = document.getElementById("think-slider");
const thinkLabel = document.getElementById("think-label");
const searchBtn = document.getElementById("search-btn");
const agentProBtn = document.getElementById("agent-pro-btn");
const billingBtn = document.getElementById("billing-btn");
const billingPanel = document.getElementById("billing-panel");
const billingScrim = document.getElementById("billing-scrim");
const billingClose = document.getElementById("billing-close");
const billingSaveBtn = document.getElementById("billing-save-btn");
const billingCancelBtn = document.getElementById("billing-cancel-btn");
const billingUrlInput = document.getElementById("billing-url");
const billingCurrencyInput = document.getElementById("billing-currency");

// 统计 DOM
const ctxRing = document.getElementById("context-ring");
const ctxPct = document.getElementById("ctx-pct");
const ctxUsed = document.getElementById("ctx-used");
const ctxMax = document.getElementById("ctx-max");
const ctxCache = document.getElementById("ctx-cache");
const ctxTps = document.getElementById("ctx-tps");

// 计费 DOM
const billingUsed = document.getElementById("billing-used");
const billingRemaining = document.getElementById("billing-remaining");

// State
let token = localStorage.getItem("huhobot_token") || "";
tokenInput.value = token;
let currentSessionId = sessionStorage.getItem("huhobot_agent_session") || "";
let currentThinkLevel = "low";
let currentThinkParam = "";
let pollTimer = null;
let lastOutputCount = 0;
let sessions = [];
let isBillingOpen = false;

// ---------- 工具 ----------
function escapeHtml(text) {
    const div = document.createElement("div");
    div.textContent = text;
    return div.innerHTML;
}
function saveToken(value) { localStorage.setItem("huhobot_token", value.trim()); }
tokenInput.addEventListener("input", (e) => saveToken(e.target.value));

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

function setBusy(busy) {
    sendBtn.disabled = busy;
    stopBtn.style.display = busy ? "flex" : "none";
    sendBtn.style.display = busy ? "none" : "flex";
    taskInput.disabled = busy;
}

function setMainTitle(text) {
    mainTitle.textContent = text;
}

function addMsg(kind, text, meta) {
    const div = document.createElement("div");
    div.className = "msg " + kind;
    div.textContent = text;
    if (meta) {
        const m = document.createElement("div");
        m.className = "msg-meta";
        m.innerHTML = `<span class="msg-role">${meta.role || ''}</span>${meta.toolCallName ? ` · <span>${meta.toolCallName}</span>` : ''}`;
        div.appendChild(m);
    }
    messagesWrap.appendChild(div);
    messagesWrap.scrollTop = messagesWrap.scrollHeight;
}

function showEmpty(show) {
    emptyState.style.display = show ? "flex" : "none";
    messagesWrap.style.display = show ? "none" : "flex";
}

// ---------- 会话管理 ----------
async function loadSessions() {
    const result = await api("/api/agent/sessions");
    if (!result.ok || !result.data.ok) return;
    sessions = result.data.sessions || [];
    renderSessions();
}

function renderSessions() {
    sessionsList.innerHTML = "";
    for (const s of sessions) {
        const item = document.createElement("div");
        item.className = "session-item" + (s.sessionId === currentSessionId ? " active" : "");
        const dotClass = s.running ? "running" : (s.finished || s.stopped ? "done" : "stopped");
        const taskText = s.task || "(无任务)";
        const time = s.createdAt ? new Date(s.createdAt).toLocaleString([], { hour: '2-digit', minute: '2-digit' }) : "";
        item.innerHTML = `
            <div class="session-meta">
                <div class="session-task">${escapeHtml(taskText)}</div>
                <div style="display:flex;align-items:center;gap:6px;margin-top:2px;">
                    <span class="session-dot ${dotClass}"></span>
                    <span class="session-time">${time}</span>
                </div>
            </div>
            <button class="btn-delete" type="button" title="删除对话">×</button>
        `;
        item.querySelector(".btn-delete").addEventListener("click", (ev) => {
            ev.stopPropagation();
            deleteSession(s.sessionId);
        });
        item.addEventListener("click", () => switchSession(s.sessionId));
        sessionsList.appendChild(item);
    }
}

async function switchSession(sessionId) {
    if (sessionId === currentSessionId) return;
    currentSessionId = sessionId;
    sessionStorage.setItem("huhobot_agent_session", sessionId);
    lastOutputCount = 0;
    messagesWrap.innerHTML = "";
    showEmpty(true);
    setMainTitle("🤖 Agent 指挥台");
    renderSessions();
    if (pollTimer) clearInterval(pollTimer);
    pollOnce();
}

async function newSession() {
    if (pollTimer) clearInterval(pollTimer);
    currentSessionId = "";
    sessionStorage.removeItem("huhobot_agent_session");
    lastOutputCount = 0;
    messagesWrap.innerHTML = "";
    showEmpty(true);
    setMainTitle("🤖 Agent 指挥台");
    renderSessions();
    await loadSessions();
}

async function deleteSession(sessionId) {
    const result = await api("/api/agent/session/" + encodeURIComponent(sessionId), { method: "DELETE" });
    if (result.ok && result.data.ok) {
        if (sessionId === currentSessionId) {
            currentSessionId = "";
            sessionStorage.removeItem("huhobot_agent_session");
            messagesWrap.innerHTML = "";
            showEmpty(true);
            setMainTitle("🤖 Agent 指挥台");
        }
        await loadSessions();
    }
}

// ---------- 配置 ----------
async function loadThinkConfig() {
    const result = await api("/api/agent/think");
    if (!result.ok || !result.data.ok) return;
    const cfg = result.data.config || {};
    const level = cfg.thinkLevel || "low";
    currentThinkLevel = level;
    currentThinkParam = cfg.thinkParam || "";
    const idx = THINK_LEVELS.indexOf(level);
    thinkSlider.value = idx >= 0 ? idx : 2;
    thinkLabel.textContent = "深度思考：" + level;
    updateSliderStyle();
}

function updateSliderStyle() {
    thinkSlider.className = currentThinkLevel === "max" ? "max" : "";
    thinkLabel.textContent = "深度思考：" + currentThinkLevel;
}

thinkSlider.addEventListener("input", (e) => {
    const idx = parseInt(e.target.value, 10);
    currentThinkLevel = THINK_LEVELS[idx] || "low";
    updateSliderStyle();
});
thinkSlider.addEventListener("change", async () => {
    await api("/api/agent/think", {
        method: "POST",
        body: JSON.stringify({ thinkLevel: currentThinkLevel, thinkParam: currentThinkParam })
    });
});

async function loadContextStats() {
    const result = await api("/api/context/stats");
    if (!result.ok || !result.data.ok) return;
    const st = result.data.stats || {};
    const pct = st.usagePercent || 0;
    ctxRing.style.setProperty("--ctx-pct", (pct * 3.6) + "deg");
    if (pct >= 85) {
        ctxRing.classList.add("danger");
    } else {
        ctxRing.classList.remove("danger");
    }
    ctxPct.textContent = pct + "%";
    ctxUsed.textContent = st.promptTokens || 0;
    ctxMax.textContent = st.maxContext || 0;
    ctxCache.textContent = (st.cacheHitRate * 100 || 0) + "%";
    ctxTps.textContent = (st.tokensPerSecond || 0).toFixed(1);
}

async function loadBilling() {
    const result = await api("/api/billing/usage");
    if (!result.ok || !result.data.ok) return;
    const cfg = result.data.config || {};
    const used = cfg.usedAmount || 0;
    const remaining = cfg.remainingBalance || 0;
    const currency = cfg.currency || "USD";
    const danger = remaining <= 0;
    billingUsed.innerHTML = `$${used.toFixed(2)} <span class="currency">${currency}</span>`;
    billingRemaining.innerHTML = `剩余：$${remaining.toFixed(2)}`;
    billingRemaining.className = "billing-balance" + (danger ? " danger" : "");
    billingUrlInput.value = cfg.billingUrl || "";
    billingCurrencyInput.value = cfg.currency || "USD";
}

// ---------- 任务发送 ----------
async function sendTask() {
    const task = taskInput.value.trim();
    if (!task) return;
    setBusy(true);
    addMsg("user", task);
    taskInput.value = "";
    showEmpty(false);
    setMainTitle("🤖 Agent 正在处理…");

    const result = await api("/api/agent/start", {
        method: "POST",
        body: JSON.stringify({ task })
    });
    if (!result.ok || !result.data.ok) {
        addMsg("sys", "发起失败：" + (result.data.error || ("HTTP " + result.status)) +
            (result.status === 401 ? "（请先在管理控制台登录获取 Token）" : ""));
        setBusy(false);
        setMainTitle("🤖 Agent 指挥台");
        showEmpty(true);
        return;
    }
    currentSessionId = result.data.sessionId;
    sessionStorage.setItem("huhobot_agent_session", currentSessionId);
    lastOutputCount = 0;
    addMsg("sys", "任务已受理（" + currentSessionId.slice(0, 8) + "…），输出将实时显示。");
    renderSessions();
    startPolling();
}

async function stopTask() {
    if (!currentSessionId) return;
    await api("/api/agent/stop", { method: "POST", body: JSON.stringify({ sessionId: currentSessionId }) });
    addMsg("sys", "已请求紧急停止。");
}

function startPolling() {
    if (pollTimer) clearInterval(pollTimer);
    pollTimer = setInterval(pollOnce, 1200);
    pollOnce();
    setInterval(loadContextStats, 3000);
    setInterval(loadBilling, 10000);
}

async function pollOnce() {
    if (!currentSessionId) { if (pollTimer) clearInterval(pollTimer); return; }
    const result = await api("/api/agent/session?id=" + encodeURIComponent(currentSessionId));
    if (!result.ok || !result.data.ok) {
        if (result.status === 404) {
            addMsg("sys", "会话已结束或不存在。");
            if (pollTimer) clearInterval(pollTimer);
            setBusy(false);
            setMainTitle("🤖 Agent 指挥台");
        }
        return;
    }
    const session = result.data.session || {};
    const output = session.output || [];
    for (let i = lastOutputCount; i < output.length; i++) addMsg("bot", output[i]);
    lastOutputCount = output.length;

    const state = session.stopped ? "已停止" : session.finished ? "已完成"
        : session.running ? "执行中（第 " + session.stepsUsed + " 步）" : session.waiting ? "等待中" : "排队中";
    setMainTitle("🤖 Agent · " + state);
    if (session.finished || session.stopped) {
        if (pollTimer) clearInterval(pollTimer);
        setBusy(false);
        setMainTitle("🤖 Agent 指挥台 · " + state);
    }
}

// ---------- 计费面板 ----------
function toggleBilling() {
    isBillingOpen = !isBillingOpen;
    billingPanel.classList.toggle("open", isBillingOpen);
    billingScrim.classList.toggle("open", isBillingOpen);
    if (isBillingOpen) loadBilling();
}
billingBtn.addEventListener("click", toggleBilling);
billingClose.addEventListener("click", toggleBilling);
billingScrim.addEventListener("click", toggleBilling);

billingSaveBtn.addEventListener("click", async () => {
    const body = {
        billingUrl: billingUrlInput.value.trim(),
        currency: billingCurrencyInput.value.trim() || "USD"
    };
    const result = await api("/api/billing/config", { method: "POST", body: JSON.stringify(body) });
    if (result.ok && result.data.ok) {
        loadBilling();
        isBillingOpen = false;
        billingPanel.classList.remove("open");
        billingScrim.classList.remove("open");
    } else {
        alert("保存失败：" + (result.data.error || "未知错误"));
    }
});
billingCancelBtn.addEventListener("click", toggleBilling);

// ---------- 搜索/Pro 按钮（当前为状态切换，实际能力由后端配置决定） ----------
searchBtn.addEventListener("click", () => {
    searchBtn.classList.toggle("active");
});
agentProBtn.addEventListener("click", () => {
    agentProBtn.classList.toggle("active");
});
const searchBtnBar = document.getElementById("search-btn-bar");
const agentProBtnBar = document.getElementById("agent-pro-btn-bar");
if (searchBtnBar) searchBtnBar.addEventListener("click", () => searchBtnBar.classList.toggle("active"));
if (agentProBtnBar) agentProBtnBar.addEventListener("click", () => agentProBtnBar.classList.toggle("active"));

// ---------- 输入框 ----------
taskInput.addEventListener("keydown", (event) => {
    if ((event.ctrlKey || event.metaKey) && event.key === "Enter") {
        event.preventDefault();
        sendTask();
    }
});

// ---------- 记忆库 / API 配置跳转 ----------
document.getElementById("memory-btn").addEventListener("click", () => {
    addMsg("sys", "记忆库功能：需在 QQ 群使用 /agent 发起带记忆库检索的任务，或在管理控制台配置 memory-graph。");
});
document.getElementById("api-config-btn").addEventListener("click", () => {
    // 打开当前页的 AI 接口配置面板（通过 /api/agent/config 读取，写入至 data/agent-webui.json）
    addMsg("sys", "API 配置：已保存至 data/agent-webui.json，不写入 config.yml。可在上方“深度思考”区域调整 think 等级与参数。");
});

// ---------- 初始化 ----------
(async function init() {
    await loadSessions();
    await loadThinkConfig();
    await loadContextStats();
    await loadBilling();
    if (currentSessionId) {
        setBusy(true);
        startPolling();
    }
})();