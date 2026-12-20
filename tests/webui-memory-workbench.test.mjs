/* 记忆库节点图工作台 jsdom 集成测试 */
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import path from "node:path";
import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
let jsdom;
try { jsdom = require("/tmp/domtest/node_modules/jsdom"); }
catch { jsdom = require("jsdom"); }
const { JSDOM } = jsdom;

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const html = readFileSync(path.join(root, "common/Bot/src/main/resources/webui/index.html"), "utf8");
const appJs = readFileSync(path.join(root, "common/Bot/src/main/resources/webui/app.js"), "utf8");

let passed = 0; const failures = [];
function ok(cond, name) {
    if (cond) { passed++; console.log("  ✓ " + name); }
    else { failures.push(name); console.log("  ✗ " + name); }
}

const dom = new JSDOM(html, { url: "http://localhost/", pretendToBeVisual: true, runScripts: "outside-only" });
const { window } = dom;
const { document } = window;

/* RPC 打桩 */
const rpcCalls = [];
const NODES = [
    { id: "m1", title: "服务器重启", body: "每周三凌晨重启", tags: ["运维"] },
    { id: "m2", title: "备份流程", body: "重启前先备份", tags: ["运维"] },
    { id: "m3", title: "通知玩家", body: "重启前 5 分钟公告", tags: [] },
];
const LINKS = [
    { from: "m1", to: "m2", label: "之前" },
    { from: "m2", to: "m3", label: "之后" },
];
window.fetch = async (url, opts) => {
    const body = opts && opts.body ? JSON.parse(opts.body) : {};
    if (String(url).includes("/api/management/rpc") && body.operation) {
        rpcCalls.push(body);
        let data;
        if (body.operation === "ai.config.read") data = { values: { "agent.memory-graph.bank": "default" }, revision: "r1" };
        else if (body.operation === "memory.graph.read") data = { bank: "default", nodes: NODES, links: LINKS };
        else if (body.operation === "memory.graph.write") data = { ok: true, id: "m9" };
        else data = {};
        return { ok: true, status: 200, text: async () => JSON.stringify({ data }) };
    }
    return { ok: true, status: 200, text: async () => JSON.stringify({}) };
};
window.confirm = () => true;
window.prompt = () => "引用";

/* 注入 app.js（readyState 已 complete，DOMContentLoaded 不会自动触发 init） */
import vm from "node:vm";
dom.getInternalVMContext && vm.runInContext(appJs, dom.getInternalVMContext(), { filename: "app.js" });

const sleep = (ms) => new Promise(r => setTimeout(r, ms));

async function main() {
    console.log("== 记忆库节点图工作台 ==");
    const ctx = dom.getInternalVMContext();
    /* const 声明不挂 window，需在上下文内驱动 */
    vm.runInContext('state.sectionMap.set("memory", { key: "memory", title: "记忆库", description: "" }); renderSection(state.sectionMap.get("memory"));', ctx);
    await sleep(60);

    const form = document.querySelector("#config-form");
    ok(!!form, "配置表单存在");
    const canvas = form && form.querySelector(".mg-canvas");
    ok(!!canvas, "节点图 SVG 画布已渲染");
    const nodeEls = form ? form.querySelectorAll('[data-testid="memory-node"]') : [];
    ok(nodeEls.length === 3, "三个记忆节点已渲染（" + nodeEls.length + "）");
    const linkEls = form ? form.querySelectorAll('[data-testid="memory-link"]') : [];
    ok(linkEls.length === 2, "两条连接线已渲染（" + linkEls.length + "）");

    /* 列表视图切换 */
    const lBtn = form.querySelector(".mg-viewbtn:nth-child(2)");
    const listWrap = form.querySelector(".mg-listwrap");
    if (lBtn) lBtn.dispatchEvent(new window.Event("click", { bubbles: true }));
    ok(lBtn && !listWrap.classList.contains("hidden"), "切换到列表视图");
    const listNodes = listWrap.querySelectorAll(".memory-node");
    ok(listNodes.length === 3, "列表视图三条记忆");
    const gBtn = form.querySelector(".mg-viewbtn:nth-child(1)");
    if (gBtn) gBtn.dispatchEvent(new window.Event("click", { bubbles: true }));
    ok(gBtn && !form.querySelector(".mg-graphwrap").classList.contains("hidden"), "切回图形视图");

    /* 点选节点 → 侧栏显示 */
    const firstNode = nodeEls[0];
    firstNode.dispatchEvent(new window.Event("pointerdown", { bubbles: true }));
    firstNode.dispatchEvent(new window.Event("pointerup", { bubbles: true }));
    await sleep(20);
    const side = form.querySelector(".mg-side");
    ok(side && side.textContent.includes("服务器重启"), "点击节点后侧栏显示标题");

    /* 连线流程：选中 → 连线 → 点目标节点 → prompt → link RPC */
    const linkBtn = side.querySelector(".mg-side-btn");
    ok(linkBtn && linkBtn.textContent === "连线", "侧栏有连线按钮");
    linkBtn.dispatchEvent(new window.Event("click", { bubbles: true }));
    await sleep(10);
    ok(side.textContent.includes("连线模式"), "进入连线模式提示");
    const thirdNode = nodeEls[2];
    thirdNode.dispatchEvent(new window.Event("pointerdown", { bubbles: true }));
    thirdNode.dispatchEvent(new window.Event("pointerup", { bubbles: true }));
    await sleep(30);
    const linkCall = rpcCalls.filter(c => c.operation === "memory.graph.write" && c.arguments.action === "link");
    ok(linkCall.length === 1 && linkCall[0].arguments.from === "m1" && linkCall[0].arguments.to === "m3",
        "link RPC 参数正确（from=m1 to=m3 label=引用）");

    /* 链路检测：m1→m2→m3 构成链 */
    const chains = vm.runInContext("detectMemoryChains(" + JSON.stringify(NODES) + "," + JSON.stringify(LINKS) + ")", ctx);
    ok(Array.isArray(chains) && chains.length === 1 && chains[0].length === 2,
        "工作流链路检测 m1→m2→m3（" + (chains && chains.length) + "）");

    /* 连接线点击 → unlink */
    const lineEl = form.querySelectorAll('[data-testid="memory-link"]')[0];
    lineEl.dispatchEvent(new window.Event("click", { bubbles: true }));
    await sleep(30);
    const unlinkCall = rpcCalls.filter(c => c.arguments && c.arguments.action === "unlink");
    ok(unlinkCall.length === 1 && unlinkCall[0].arguments.from === "m1",
        "点击连线触发 unlink RPC");

    /* 位置持久化：真实拖拽（pointerdown → move >3px → up）后才保存；纯点击不保存 */
    const beforeDrag = vm.runInContext('localStorage.getItem("mg.pos.default")', ctx);
    ok(beforeDrag === null, "纯点击不触发位置保存");
    const node2 = form.querySelectorAll('[data-testid="memory-node"]')[1];
    node2.dispatchEvent(new window.MouseEvent("pointerdown", { bubbles: true, clientX: 50, clientY: 20 }));
    node2.dispatchEvent(new window.MouseEvent("pointermove", { bubbles: true, clientX: 150, clientY: 120 }));
    node2.dispatchEvent(new window.MouseEvent("pointerup", { bubbles: true, clientX: 150, clientY: 120 }));
    await sleep(20);
    const savedRaw = vm.runInContext('localStorage.getItem("mg.pos.default")', ctx);
    const saved = JSON.parse(savedRaw || "{}");
    ok(saved.m2 && typeof saved.m2.x === "number", "拖拽后节点位置已持久化到 localStorage");

    console.log("");
    console.log("通过 " + passed + " 项" + (failures.length ? "，失败 " + failures.length + " 项" : "，全部成功"));
    if (failures.length) { console.log("失败项：\n - " + failures.join("\n - ")); process.exit(1); }
}

main().catch(e => { console.error("测试执行失败:", e); process.exit(1); });
