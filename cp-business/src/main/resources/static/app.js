"use strict";

const byId = (id) => document.getElementById(id);
const labels = { search: "条款检索", levels: "三级预防", material: "生成物料", training: "考题库" };
const topicDesc = {
    search: "输入问题，匹配职业健康法规条款原文与出处。",
    levels: "一级、二级、三级预防分别做什么、怎么做。",
    material: "生成可直接张贴或转发的班组宣教文案。",
    training: "完成岗前职业健康考核，查看答题反馈和培训记录。"
};
const topics = {
    search: ["岗位粉尘防护用品怎么选", "矽尘作业的职业健康检查周期"],
    levels: ["什么是一级预防", "什么是二级预防", "尘肺病人怎么做康复训练"],
    material: ["生成班前会讲稿", "生成海报文案"],
    training: ["开始答题", "继续答题"]
};

// 学生端三个功能页各自的版式：不再共用同一个输入框皮肤。
const boardViews = {
    levels: {
        note: "三级预防按阶段分工：源头不让粉尘产生，中间尽早查出问题，末端保住已有功能。",
        cards: [
            {
                no: "一级", title: "源头控制", lead: "让粉尘不产生、不扬起",
                points: ["优先采用低尘工艺与设备", "密闭尘源，配合湿式作业", "局部通风与除尘设施同步开启"],
                ask: "什么是一级预防"
            },
            {
                no: "二级", title: "早期发现", lead: "产生粉尘后，尽早查出来",
                points: ["按周期参加职业健康检查", "重点看胸片与肺功能结果", "结果异常时及时复查"],
                ask: "什么是二级预防"
            },
            {
                no: "三级", title: "康复与功能维护", lead: "已受影响者，防止继续加重",
                points: ["按规定调整接尘岗位", "按医生要求做呼吸康复", "定期随访并留存检查记录"],
                ask: "什么是三级预防"
            }
        ]
    },
    training: {
        note: "考核按题库顺序出题，答完给出得分与逐题解析，成绩记入职业健康档案。",
        cards: [
            {
                no: "开始", title: "岗前培训考核", lead: "第一次参加，从头答题", action: "开始答题",
                points: ["题目依据职业病防治法条款编写", "每题提交后给出对错与依据", "达到及格线才算通过"],
                ask: "开始答题"
            },
            {
                no: "继续", title: "接着上次答", lead: "中断后回到未完成的题", action: "继续答题",
                points: ["已答题目会被跳过", "进度与成绩由服务端保存"],
                ask: "继续答题"
            }
        ]
    },
    material: {
        note: "选一种形式，生成后可直接张贴、转发或照着念。文案里的数字只引用已核验的条款原文。",
        cards: [
            {
                no: "60 秒", title: "短视频脚本", lead: "手机竖屏拍摄，班前会播放",
                points: ["钩子 · 错误示范 · 正确做法 · 行动号召"],
                ask: "生成短视频脚本"
            },
            {
                no: "口语", title: "顺口溜", lead: "班前会带读，好记好背",
                points: ["开场 · 要点 · 结尾"],
                ask: "生成顺口溜"
            },
            {
                no: "张贴", title: "海报文案", lead: "贴在更衣室、井口、车间入口",
                points: ["主标题 · 副标题 · 防护要点"],
                ask: "生成海报文案"
            },
            {
                no: "3 分钟", title: "班前会讲稿", lead: "班组长照着讲一遍",
                points: ["为什么讲 · 怎么做 · 行动提醒"],
                ask: "生成班前会讲稿"
            }
        ]
    }
};
const defaultDisclaimer = byId("disclaimer-text").textContent.trim();
const storage = {
    get(key) {
        try { return localStorage.getItem(key); } catch { return null; }
    },
    set(key, value) {
        try {
            if (value) localStorage.setItem(key, value);
            else localStorage.removeItem(key);
        } catch {
            // 浏览器禁用存储时，会话仍可在当前页面使用。
        }
    }
};
const state = {
    archiveOpen: false,
    archiveRequest: null,
    heroExpanded: false,
    role: storage.get("cp-role") === "student" ? "student" : "worker",
    tab: "search",
    request: null,
    speaking: false,
    modes: Object.fromEntries(["worker", "student"].map((role) => [role, {
        sessionId: storage.get("cp-session-" + role),
        envelope: null,
        survey: null,
        training: null,
        firstTextMs: null,
        question: "",
        intent: "",
        elapsed: null,
        error: "",
        history: []
    }]))
};
const intentLabels = {
    RISK_ASSESS: "岗位风险评估",
    EDU: "职业健康科普",
    SELF_CHECK: "症状自查",
    TRAINING: "培训考核",
    MATERIAL: "宣教物料",
    COMPLIANCE: "现场合规识别",
    GROUP_REPORT: "群体风险报告",
    CHITCHAT: "问候",
    UNKNOWN: "未识别"
};
const agentLabels = {
    risk: "岗位风险 Agent",
    edu: "科普 Agent",
    selfcheck: "症状自查 Agent",
    training: "培训考核 Agent",
    material: "宣教物料 Agent",
    compliance: "合规识别 Agent",
    group: "群体健康分析 Agent",
    safety: "安全拦截",
    router: "路由兜底"
};
const speech = typeof window.SpeechSynthesisUtterance === "function" ? window.speechSynthesis : null;
const mode = () => state.modes[state.role];
const placeholder = () => state.role === "student" && !state.archiveOpen && !(state.tab in topics);

async function readEventStream(body, onEvent) {
    const reader = body.getReader();
    const decoder = new TextDecoder();
    let buffer = "";

    function dispatch(block) {
        let event = "message";
        const lines = [];
        for (const line of block.split(/\r?\n/)) {
            const separator = line.indexOf(":");
            if (separator < 0) continue;
            const key = line.slice(0, separator);
            const value = line.slice(separator + 1).replace(/^ /, "");
            if (key === "event") event = value;
            if (key === "data") lines.push(value);
        }
        if (lines.length) onEvent(event, JSON.parse(lines.join("\n")));
    }

    function drain() {
        let boundary;
        while ((boundary = /\r?\n\r?\n/.exec(buffer))) {
            const block = buffer.slice(0, boundary.index);
            buffer = buffer.slice(boundary.index + boundary[0].length);
            dispatch(block);
        }
    }

    try {
        while (true) {
            const { value, done } = await reader.read();
            if (done) break;
            buffer += decoder.decode(value, { stream: true });
            drain();
        }
        buffer += decoder.decode();
        drain();
        if (buffer.trim()) dispatch(buffer);
    } finally {
        await reader.cancel().catch(() => {});
        reader.releaseLock();
    }
}

function friendlyError(status, message) {
    if (status === 429) return "操作太频繁，请稍等一分钟";
    if (status === 400) return message || "请检查输入内容";
    if (status === 413) return "照片太大了，请压缩到 5MB 以内";
    if (status === 415) return "请选择 JPG、PNG 或 WEBP 格式的照片";
    if (status === 503) return "服务暂不可用";
    if (status === 409) return "会话已过期，请清空会话后重试";
    return message || "暂时无法完成请求，请稍后重试";
}

function stopSpeaking() {
    state.speaking = false;
    speech?.cancel();
}

function cancelRequest() {
    const previous = state.request;
    state.request = null;
    previous?.controller.abort();
}

function rememberSession(role, sessionId) {
    if (typeof sessionId !== "string" || !sessionId) return;
    state.modes[role].sessionId = sessionId;
    storage.set("cp-session-" + role, sessionId);
}

async function sendMessage(message, { surveyReply = false, trainingReply = false } = {}) {
    const current = mode();
    if (state.request || state.archiveOpen || placeholder() || !message.trim() || (current.survey && !surveyReply)) return false;
    if (!surveyReply && !trainingReply) pushTurn();
    state.heroExpanded = false;
    const request = { role: state.role, controller: new AbortController(), question: surveyReply || trainingReply ? "" : message.trim(), photo: false };
    state.request = request;
    current.error = "";
    stopSpeaking();
    render();
    const started = performance.now();
    current.firstTextMs = null;
    let finished = false;
    let received = false;
    let failure = "";
    const body = { message, role: request.role };
    if (current.sessionId) body.sessionId = current.sessionId;

    try {
        const response = await fetch("/api/chat", {
            method: "POST",
            headers: { "Content-Type": "application/json", Accept: "text/event-stream" },
            body: JSON.stringify(body),
            signal: request.controller.signal
        });
        if (!response.ok && !response.headers.get("Content-Type")?.includes("text/event-stream")) {
            const error = await response.json().catch(() => ({}));
            failure = friendlyError(response.status, error.message);
        } else {
            if (!response.body) throw new Error("响应为空");
            await readEventStream(response.body, (type, payload) => {
                if (state.request !== request) return;
                if (type === "meta") {
                    rememberSession(request.role, payload.sessionId);
                    current.intent = typeof payload.intent === "string" ? payload.intent : "";
                }
                if (type === "answer" && typeof payload.text === "string" && payload.text) {
                    current.firstTextMs ??= Math.round(performance.now() - started);
                    request.preview = (request.preview || "") + payload.text;
                    byId("response").hidden = false;
                    byId("response-title").textContent = "回答";
                    for (const id of ["urgent", "level", "question-echo", "follow-up", "result-actions", "citations", "pipeline"]) {
                        byId(id).hidden = true;
                    }
                    byId("answer").textContent = request.preview;
                }
                if (type === "envelope") {
                    if (payload.answer) current.firstTextMs ??= Math.round(performance.now() - started);
                    current.question = request.question || (surveyReply ? "症状自查" : "");
                    acceptEnvelope(current, payload);
                    received = true;
                }
                if (type === "done") {
                    finished = true;
                    current.elapsed = Number.isFinite(payload.elapsedMs) ? payload.elapsedMs : null;
                }
                if (type === "error") failure = friendlyError(response.status, payload.message);
            });
            if (!failure && (!received || !finished)) failure = "回应没有接收完整，请重试";
            const jobId = current.envelope?.facts?.materialJobId;
            if (!failure && received && jobId) {
                render();
                revealPanel("response", "response-title");
                const result = await waitForMaterial(current.sessionId, jobId, request.controller.signal);
                if (state.request !== request) return false;
                if (result) acceptEnvelope(current, result);
                else failure = "物料暂时未生成，可返回档案查看已完成的任务。";
            }
        }
    } catch (error) {
        if (state.request !== request || error.name === "AbortError") return false;
        failure = error instanceof TypeError || !navigator.onLine
            ? "网络不可用，请检查连接" : "回应没有接收完整，请重试";
    }
    if (state.request !== request) return false;
    state.request = null;
    current.error = failure;
    render();
    if (current.survey && received && !failure) revealPanel("questionnaire", "question-text");
    else if (received && !failure) revealPanel("response", "response-title");
    return !failure;
}

async function waitForMaterial(session, id, signal) {
    const url = "/api/material/" + encodeURIComponent(session) + "/" + encodeURIComponent(id);
    for (let attempt = 0; attempt < 75 && !signal.aborted; attempt++) {
        const response = await fetch(url, { signal, cache: "no-store" });
        if (!response.ok) return null;
        const job = await response.json();
        if (job.status === "DONE") return job.result;
        if (job.status === "FAILED") return null;
        await new Promise((resolve) => setTimeout(resolve, 1000));
    }
    return null;
}

async function sendPhoto(file) {
    const current = mode();
    if (state.request || state.archiveOpen || placeholder() || !file) return false;
    pushTurn();
    const request = { role: state.role, controller: new AbortController(), question: "", photo: true };
    state.request = request;
    current.error = "";
    stopSpeaking();
    render();
    let failure = "";
    let received = false;
    const started = performance.now();
    const note = byId("message").value.trim();
    try {
        const form = new FormData();
        form.append("image", file);
        if (note) form.append("note", note.slice(0, 200));
        const response = await fetch("/api/compliance/photo", {
            method: "POST",
            body: form,
            signal: request.controller.signal
        });
        if (!response.ok) {
            const error = await response.json().catch(() => ({}));
            failure = friendlyError(response.status, error.message);
        } else {
            const envelope = await response.json();
            if (state.request !== request) return false;
            acceptEnvelope(current, envelope);
            current.intent = "COMPLIANCE";
            current.question = note || "现场照片：" + file.name;
            current.elapsed = Math.round(performance.now() - started);
            current.firstTextMs = null;
            received = true;
        }
    } catch (error) {
        if (state.request !== request || error.name === "AbortError") return false;
        failure = error instanceof TypeError || !navigator.onLine
            ? "网络不可用，请检查连接" : "照片识别没有完成，请重试";
    }
    if (state.request !== request) return false;
    state.request = null;
    current.error = failure;
    render();
    if (received && !failure) revealPanel("response", "response-title");
    return !failure;
}

function choosePhoto(file) {
    if (!file) return;
    if (!["image/jpeg", "image/png", "image/webp"].includes(file.type)) {
        mode().error = "请选择 JPG、PNG 或 WEBP 格式的照片";
        render();
        return;
    }
    if (file.size > 5 * 1024 * 1024) {
        mode().error = "照片不能超过 5MB，请压缩后再试";
        render();
        return;
    }
    void sendPhoto(file);
}

function revealPanel(panelId, focusId) {
    byId(focusId).focus();
    byId(panelId).scrollIntoView({ block: "start" });
}

function setInvalid(invalid) {
    document.querySelector(".input-frame").classList.toggle("is-invalid", invalid);
    byId("message").setAttribute("aria-invalid", String(invalid));
}

function acceptEnvelope(current, envelope) {
    current.envelope = envelope;
    if (envelope.agent === "training") {
        if (envelope.facts?.mode === "quiz") {
            try {
                current.training = JSON.parse(envelope.facts.questions);
            } catch {
                current.training = null;
            }
        }
        if (envelope.facts?.mode === "record") current.training = null;
    }
    if (envelope.agent === "selfcheck" && envelope.facts?.stage === "questions") {
        try {
            const questions = JSON.parse(envelope.facts.questions);
            if (!Array.isArray(questions) || !questions.length ||
                questions.some((question) => typeof question.id !== "string" || typeof question.text !== "string")) {
                throw new Error("问卷格式无效");
            }
            current.survey = { questions, index: 0, answers: Object.create(null) };
        } catch {
            current.survey = null;
            throw new Error("问卷格式无效");
        }
    } else {
        current.survey = null;
    }
}

function addButton(container, label, value) {
    const button = document.createElement("button");
    button.type = "button";
    button.textContent = label;
    button.dataset.message = value;
    button.disabled = Boolean(state.request || mode().survey);
    container.append(button);
    return button;
}

function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text != null) node.textContent = text;
    return node;
}

// 学生端三个功能页的结构化入口：卡片说明 + 一键提问，避免三个页面长得一模一样。
function drawBoard() {
    const root = byId("student-board");
    const view = state.role === "student" && !state.archiveOpen ? boardViews[state.tab] : null;
    root.replaceChildren();
    if (!view) {
        root.hidden = true;
        return;
    }
    root.hidden = false;
    root.dataset.tab = state.tab;
    root.append(el("p", "board-note", view.note));
    const grid = el("div", "board-grid");
    const fallbackText = state.tab === "material" ? "生成" : "问这个";
    for (const card of view.cards) {
        const actionText = card.action || fallbackText;
        const article = el("article", "board-card");
        const head = el("div", "board-head");
        head.append(el("span", "board-no", card.no), el("h3", "board-title", card.title));
        article.append(head, el("p", "board-lead", card.lead));
        const list = el("ul", "board-points");
        for (const point of card.points) list.append(el("li", null, point));
        const button = el("button", "secondary board-ask", actionText);
        button.type = "button";
        button.dataset.message = card.ask;
        button.setAttribute("aria-label", actionText + "：" + card.ask);
        article.append(list, button);
        grid.append(article);
    }
    root.append(grid);
}

// 折叠头摘要：取引文第一个分句，截到 18 个字，超出加省略号；纯前端截取，不做语义总结。
function citationSummary(quote) {
    const firstClause = String(quote || "").split(/[。；]/)[0].trim();
    if (!firstClause) return "";
    const characters = Array.from(firstClause);
    return characters.length > 18 ? characters.slice(0, 18).join("") + "…" : firstClause;
}

// 引文正文：按「。」分句成段；含 a) b) 这类编号时改渲染成有序列表，并去掉原编号避免重复。
function fillCitationQuote(container, text) {
    const raw = String(text || "").trim();
    if (!raw) return;
    // 编号标记：小写字母加右括号，且前面是行首或标点/空白（保留前一个字符，不吞正文）
    const marks = [];
    const marker = /[a-zA-Z]\)\s*/g;
    let match;
    while ((match = marker.exec(raw)) !== null) {
        const prev = raw.slice(0, match.index).slice(-1);
        if (prev === "" || /[；;。\s：:]/.test(prev)) marks.push({ start: match.index, end: match.index + match[0].length });
    }
    if (marks.length >= 2) {
        const head = raw.slice(0, marks[0].start).trim();
        if (head) container.append(el("p", null, head));
        const list = document.createElement("ol");
        list.className = "citation-steps";
        marks.forEach((mark, index) => {
            const end = index + 1 < marks.length ? marks[index + 1].start : raw.length;
            const item = raw.slice(mark.end, end).replace(/[；;。\s]+$/, "").trim();
            if (item) list.append(el("li", null, item));
        });
        if (list.childElementCount) {
            container.append(list);
            return;
        }
    }
    // 没有编号列表：按句号切段，标点留在句尾，不增删原文
    let buffer = "";
    for (const char of raw) {
        buffer += char;
        if (char === "。") {
            container.append(el("p", null, buffer.trim()));
            buffer = "";
        }
    }
    if (buffer.trim()) container.append(el("p", null, buffer.trim()));
}

function renderCitations(citations) {
    const root = byId("citation-list");
    root.replaceChildren();
    byId("citations").hidden = citations.length === 0;
    byId("citations-title").textContent = citations.length ? "引用条款 · " + citations.length + " 条" : "引用条款";
    citations.forEach((citation, index) => {
        const dense = state.role === "student";
        const item = document.createElement(dense ? "div" : "details");
        item.className = "citation";
        const heading = document.createElement(dense ? "div" : "summary");
        heading.className = "citation-head";
        if (citation.std) {
            const std = document.createElement("span");
            std.className = "citation-std";
            std.textContent = citation.std;
            heading.append(std);
        }
        if (citation.clause) {
            const clause = document.createElement("span");
            clause.className = "citation-clause";
            clause.textContent = citation.clause;
            heading.append(clause);
        }
        // 折叠状态下也能看出这条讲什么，不必逐个展开
        const summaryText = citationSummary(citation.quote);
        if (summaryText) heading.append(el("span", "citation-summary", summaryText));
        if (!heading.childElementCount) heading.textContent = "条款 " + (index + 1);
        const quote = document.createElement("div");
        quote.className = "citation-quote";
        fillCitationQuote(quote, citation.quote || "");
        item.append(heading, quote);
        root.append(item);
    });
}

function answerText(envelope) {
    const flags = envelope?.safetyFlags || [];
    if (flags.includes("blocked_input") || flags.includes("blocked_output")) {
        return "这条请求超出职业健康宣教范围。如有不适，请到职业病防治院咨询。";
    }
    return envelope?.answer || "";
}

/* ───────── 回答正文分块 ─────────
   只改 DOM 呈现，不改 answerText 返回的字符串：医学与法规文本一个字都不增删。
   切分只在句号、分号与换行处进行，括号内部与数字/编号内部不断开。 */

// 句末标点切分：括号外的「。」「；」与换行才是断点
function splitSentences(text) {
    const sentences = [];
    let buffer = "";
    let depth = 0;
    for (const char of text) {
        if (char === "（" || char === "(") depth += 1;
        if (char === "）" || char === ")") depth = Math.max(0, depth - 1);
        buffer += char;
        if (char === "\n" || (depth === 0 && (char === "。" || char === "；"))) {
            sentences.push(buffer.trim());
            buffer = "";
        }
    }
    if (buffer.trim()) sentences.push(buffer.trim());
    return sentences.filter(Boolean);
}

// 超长分句在「，」「、」处再切；单个小节本身超长时保留完整，避免在数字中间断开
function splitLongSentence(sentence, limit) {
    if (sentence.length <= limit) return [sentence];
    const units = [];
    let unit = "";
    let depth = 0;
    for (const char of sentence) {
        if (char === "（" || char === "(") depth += 1;
        if (char === "）" || char === ")") depth = Math.max(0, depth - 1);
        unit += char;
        if (depth === 0 && (char === "，" || char === "、")) {
            units.push(unit);
            unit = "";
        }
    }
    if (unit) units.push(unit);
    const chunks = [];
    let chunk = "";
    for (const part of units) {
        if (chunk && (chunk + part).length > limit) {
            chunks.push(chunk.trim());
            chunk = "";
        }
        chunk += part;
    }
    if (chunk.trim()) chunks.push(chunk.trim());
    return chunks;
}

// 首句独立成结论块，其余按 60 字上限合并；长回答继续分块，不截断内容
function answerBlocks(text) {
    const sentences = [];
    for (const sentence of splitSentences(text)) {
        for (const part of splitLongSentence(sentence, 60)) sentences.push(part);
    }
    if (!sentences.length) return [];
    const blocks = [sentences[0]];
    for (const sentence of sentences.slice(1)) {
        const last = blocks.length - 1;
        if (last >= 1 && blocks[last].length + sentence.length <= 60) blocks[last] += sentence;
        else blocks.push(sentence);
    }
    return blocks;
}

// 数值 + 单位：单位可缺省，缺省时只认带一位小数的实测值（如 6.2）
const MEASURE = /(\d+(?:\.\d+)*)(\s*(?:mg\/m³|μg\/m³|%|个月|年|月|天|周|小时|分钟|次|级|人|台|套))?/g;

// 条款编号、年份、编号串一律不高亮：GBZ 188-2025、6.1.2.3、229.1 都走这里跳过
function measurable(before, number, unit, after) {
    if (/GBZ\s*\/?\s*T?\s*$/i.test(before)) return false;
    if (/[.\-–—]$/.test(before)) return false;
    if (/^[.\-–—]\d/.test(after)) return false;
    if ((number.match(/\./g) || []).length >= 2) return false;
    if (/^\d{4}$/.test(number) && Number(number) > 1900 && Number(number) < 2100) return false;
    return Boolean(unit) || number.includes(".");
}

// 写入文本时给可辨识的数值包一层 <mark>；全程 textContent，不拼 HTML
function appendHighlighted(parent, text) {
    MEASURE.lastIndex = 0;
    let cursor = 0;
    let match;
    while ((match = MEASURE.exec(text)) !== null) {
        const [token, number, unit = ""] = match;
        const before = text.slice(0, match.index);
        const after = text.slice(match.index + token.length);
        if (!measurable(before, number, unit, after)) continue;
        if (match.index > cursor) parent.append(text.slice(cursor, match.index));
        parent.append(el("mark", null, token));
        cursor = match.index + token.length;
    }
    if (cursor < text.length) parent.append(text.slice(cursor));
}

// 回答正文：首块放大加粗作结论，其余按段落排列，段间距交给样式表
function renderAnswer(envelope) {
    const root = byId("answer");
    root.replaceChildren();
    const blocks = answerBlocks(answerText(envelope));
    blocks.forEach((block, index) => {
        const paragraph = document.createElement("p");
        paragraph.className = index === 0 ? "answer-lead" : "answer-body";
        appendHighlighted(paragraph, block);
        root.append(paragraph);
    });
}

const riskKeys = { LOW: "low", MEDIUM: "medium", HIGH: "high" };
const riskKey = (level) => riskKeys[level] || "unknown";
let renderedHistory = "";

function historySignature() {
    return state.role + "|" + mode().history.map((turn) => turn.question + turn.answer.length).join("\n");
}

function historyNode(turn) {
    const article = document.createElement("article");
    article.className = "turn";
    const question = document.createElement("p");
    question.className = "turn-question";
    question.textContent = turn.question;
    const answer = document.createElement("p");
    answer.className = "turn-answer";
    answer.textContent = turn.answer;
    article.append(question, answer);
    const meta = [];
    if (turn.level) meta.push(turn.level);
    if (turn.citations) meta.push(turn.citations + " 条条款");
    if (meta.length) {
        const foot = document.createElement("p");
        foot.className = "turn-meta";
        foot.textContent = meta.join(" · ");
        article.append(foot);
    }
    return article;
}

function renderHistory() {
    const root = byId("thread-history");
    const signature = historySignature();
    if (signature === renderedHistory) return;
    renderedHistory = signature;
    root.replaceChildren();
    for (const turn of mode().history) root.append(historyNode(turn));
    root.hidden = root.childElementCount === 0;
}

// 新问题发出前，把上一轮完整回答归档成对话记录，避免被覆盖。
function pushTurn() {
    const current = mode();
    if (!current.envelope || current.survey || !current.question) return;
    if (current.envelope.agent === "training") return;
    const answer = answerText(current.envelope).trim();
    if (!answer) return;
    const facts = current.envelope.facts || {};
    current.history.push({
        question: current.question,
        answer,
        level: facts.levelLabel || facts.gradeLabel || "",
        citations: (current.envelope.citations || []).length
    });
    if (current.history.length > 20) current.history.shift();
    current.envelope = null;
    current.question = "";
    current.training = null;
}

function setPipelineExpanded(expanded) {
    byId("pipeline-toggle").setAttribute("aria-expanded", String(expanded));
    byId("pipeline-steps").hidden = !expanded;
}

function setStep(id, value, state_) {
    const node = byId("step-" + id);
    node.dataset.state = state_;
    node.querySelector(".step-value").textContent = value;
}

// 用 meta.intent、envelope.agent、safetyFlags、citations 与 done.elapsedMs 还原真实链路。
function renderPipeline(visible, envelope) {
    byId("pipeline").hidden = !visible;
    if (!visible) return;
    const flags = envelope.safetyFlags || [];
    const blocked = flags.includes("blocked_input") || flags.includes("blocked_output");
    const degraded = flags.includes("degraded");
    const lost = flags.includes("archive_failed");
    const citations = envelope.citations || [];
    const safety = blocked ? "已拦截" : degraded ? "降级运行" : lost ? "档案未写入" : "通过";
    setStep("intent", intentLabels[mode().intent] || "未识别", "ok");
    setStep("agent", agentLabels[envelope.agent] || envelope.agent || "—", "ok");
    setStep("safety", safety, blocked ? "bad" : degraded || lost ? "warn" : "ok");
    setStep("citation", citations.length ? citations.length + " 条" : "无", citations.length ? "ok" : "warn");
    const { elapsed, firstTextMs } = mode();
    const timing = [];
    if (Number.isFinite(firstTextMs)) timing.push("首段 " + firstTextMs + " 毫秒");
    if (Number.isFinite(elapsed)) timing.push("处理 " + elapsed + " 毫秒");
    const summary = [citations.length ? citations.length + " 条条款" : "无条款引用", "安全校验" + safety,
        timing[0] || ""];
    byId("pipeline-summary").textContent = "识别详情 · " + summary.filter(Boolean).join(" · ");
    const key = (envelope.agent || "") + "|" + (mode().question || "") + "|" + (envelope.answer || "").length;
    if (byId("pipeline").dataset.key !== key) {
        byId("pipeline").dataset.key = key;
        setPipelineExpanded(state.role === "student");
    }
}

function renderCounter() {
    byId("counter").textContent = byId("message").value.length + "/500";
}

function render() {
    const current = mode();
    const student = state.role === "student";
    const busy = Boolean(state.request);
    const coming = placeholder();
    const envelope = current.envelope;
    const survey = current.survey;
    const flags = envelope?.safetyFlags || [];
    const facts = envelope?.facts || {};
    const blocked = flags.includes("blocked_input") || flags.includes("blocked_output");
    const responseVisible = Boolean(envelope && !survey && !coming && !state.archiveOpen);
    document.body.dataset.role = state.role;
    document.querySelectorAll("[data-role-choice]").forEach((button) => {
        button.setAttribute("aria-pressed", String(button.dataset.roleChoice === state.role));
    });
    byId("worker").hidden = student || state.archiveOpen;
    // 有回答、问卷或正在查询时收起首屏说明，把回答顶到可视区，避免答案被推出屏幕。
    const heroActive = !student && !state.archiveOpen && Boolean(envelope || survey || busy);
    const heroCollapsed = heroActive && !state.heroExpanded;
    byId("worker").classList.toggle("is-collapsed", heroCollapsed);
    byId("hero-toggle").hidden = !heroActive;
    byId("hero-toggle").textContent = heroCollapsed ? "展开说明" : "收起说明";
    byId("hero-toggle").setAttribute("aria-expanded", String(!heroCollapsed));
    byId("archive").hidden = !state.archiveOpen;
    byId("worker-archive").hidden = student || state.archiveOpen;
    byId("student").hidden = !student;
    byId("student-topic").hidden = !student || state.archiveOpen;
    // 学生端有了回答后收起功能卡片，避免长列表把回答推到第二屏
    const topicCollapsed = Boolean(student) && !state.archiveOpen && Boolean(envelope || survey || busy) && !state.heroExpanded;
    byId("student-topic").classList.toggle("is-collapsed", topicCollapsed);
    byId("topic-title").textContent = labels[state.tab];
    byId("topic-desc").textContent = topicDesc[state.tab] || "";
    // 三个功能页已有卡片说明，不再重复一句概述
    byId("topic-desc").hidden = Boolean(student) && state.tab !== "search";
    document.querySelectorAll("[data-tab]").forEach((button) => {
        if (button.dataset.tab === state.tab) button.setAttribute("aria-current", "true");
        else button.removeAttribute("aria-current");
    });
    byId("topic-examples").replaceChildren();
    if (student) for (const text of topics[state.tab] || []) addButton(byId("topic-examples"), text, text);
    byId("topic-examples").hidden = Boolean(student) && state.tab !== "search";
    drawBoard();
    byId("coming-soon").hidden = !coming;
    byId("conversation").hidden = coming || state.archiveOpen;
    byId("thread").hidden = coming || state.archiveOpen;
    byId("message-label").textContent = student ? "请输入学习问题" : "你的问题";
    byId("message").placeholder = student ? "例如，粉尘作业有哪些防护要求？" : "例如，我在井下掘进，想了解岗位粉尘风险。";
    byId("message").disabled = Boolean(survey);
    byId("photo").hidden = student;
    byId("photo").disabled = Boolean(busy || survey);
    byId("photo-note").hidden = student;
    byId("send").disabled = Boolean(busy || survey);
    byId("send").setAttribute("aria-busy", String(busy));
    byId("send").textContent = busy && !state.request?.photo ? "发送中…" : "发送问题";
    byId("status").textContent = busy
        ? (state.request?.photo ? "正在识别现场照片…" : "正在查询，请稍候…") : "";
    byId("busy-dot").hidden = !busy;
    byId("main").setAttribute("aria-busy", String(busy));
    byId("error").textContent = current.error;
    byId("error").hidden = !current.error;
    byId("disclaimer-text").textContent = envelope?.disclaimer || defaultDisclaimer;

    byId("questionnaire").hidden = !survey || coming || state.archiveOpen;
    if (survey) {
        byId("progress").textContent = "第 " + (survey.index + 1) + " 题，共 " + survey.questions.length + " 题";
        byId("progress-fill").style.width = ((survey.index + 1) / survey.questions.length) * 100 + "%";
        byId("question-text").textContent = survey.questions[survey.index].text;
    }
    document.querySelectorAll("[data-answer]").forEach((button) => { button.disabled = busy; });
    byId("response").hidden = !responseVisible;
    renderPipeline(responseVisible, envelope || {});
    byId("urgent").hidden = !responseVisible || blocked || facts.adviceLevel !== "URGENT";
    byId("response-title").textContent = envelope?.agent === "selfcheck" ? "自查建议"
        : envelope?.agent === "compliance" ? "现场合规识别"
        : envelope?.agent === "training" ? "岗前培训" : "回答";
    renderAnswer(envelope);
    byId("answer").scrollTop = 0;
    byId("question-echo").textContent = current.question;
    byId("question-echo").hidden = !responseVisible || !current.question;
    const level = facts.levelLabel || facts.gradeLabel || "";
    byId("level").textContent = level;
    byId("level").dataset.risk = riskKey(envelope?.riskLevel);
    byId("level").hidden = !level || blocked;
    byId("follow-up").hidden = !responseVisible || !facts.pendingField || blocked;
    byId("follow-up-text").textContent = facts.pendingField
        ? "需要继续补充信息，请按上方问题回答。" : "";
    byId("result-actions").replaceChildren();
    if (responseVisible && !blocked && !facts.pendingField && envelope.actions?.some((action) => action.type === "open_selfcheck")) {
        addButton(byId("result-actions"), "做个症状自查", "我想做个症状自查").classList.add("secondary");
    }
    const training = byId("training-question");
    const answeredIds = new Set((facts.answeredIds || "").split(","));
    const question = responseVisible && envelope.agent === "training" && Array.isArray(current.training)
        ? current.training.find((item) => !answeredIds.has(item.id)) : null;
    training.hidden = !question;
    byId("training-options").replaceChildren();
    if (question) {
        byId("training-title").textContent = question.stem;
        byId("training-progress").textContent = "已答 " + facts.answered + " / " + facts.total + " 题";
        question.options.forEach((option, choice) => {
            const button = document.createElement("button");
            button.type = "button";
            button.className = "secondary";
            button.textContent = option;
            button.disabled = busy;
            button.addEventListener("click", () => {
                void sendMessage(JSON.stringify({ questionId: question.id, choice }), { trainingReply: true });
            });
            byId("training-options").append(button);
        });
        if (facts.mode === "quiz") byId("answer").textContent = "选择一个选项提交答案。";
    }
    byId("result-actions").hidden = !byId("result-actions").childElementCount;
    renderCitations(responseVisible && !blocked ? envelope.citations || [] : []);
    document.querySelectorAll("[data-message]").forEach((button) => { button.disabled = Boolean(busy || survey); });
    renderVoice();
    renderCounter();
    renderHistory();
}

function chineseVoice() {
    return speech?.getVoices().filter((voice) => voice.localService && /^zh(?:[-_]|$)/i.test(voice.lang))
        .sort((a, b) => Number(/^zh[-_]cn$/i.test(b.lang)) - Number(/^zh[-_]cn$/i.test(a.lang)))[0];
}

function renderVoice() {
    const voice = chineseVoice();
    byId("listen").disabled = !voice || !answerText(mode().envelope) || Boolean(mode().survey || state.request);
    byId("listen").querySelector("span").textContent = state.speaking ? "停止朗读" : "朗读回答";
    byId("voice-note").textContent = !speech ? "此浏览器不支持朗读"
        : !voice ? "此设备暂无离线中文语音" : !mode().envelope ? "有回答后即可朗读" : "";
}

speech?.addEventListener("voiceschanged", renderVoice);
byId("listen").addEventListener("click", () => {
    if (state.speaking) {
        stopSpeaking();
        renderVoice();
        return;
    }
    const voice = chineseVoice();
    if (!voice) return;
    const utterance = new SpeechSynthesisUtterance(answerText(mode().envelope));
    utterance.lang = "zh-CN";
    utterance.voice = voice;
    utterance.onend = utterance.onerror = () => {
        state.speaking = false;
        renderVoice();
    };
    state.speaking = true;
    speech.speak(utterance);
    renderVoice();
});

async function loadHealth() {
    try {
        const response = await fetch("/api/health");
        if (!response.ok) throw new Error("服务不可用");
        const data = await response.json();
        byId("knowledge").textContent = "已加载 " + data.knowledgeChunks + " 条条款";
        byId("model").textContent = data.llmConfigured ? "模型已配置" : "当前为离线规则模式";
    } catch {
        byId("knowledge").textContent = "暂无法读取条款数";
        byId("model").textContent = "服务状态暂不可用";
    }
}

byId("composer").addEventListener("submit", async (event) => {
    event.preventDefault();
    const input = byId("message");
    const text = input.value.trim();
    if (!text) {
        mode().error = "请输入问题后再发送";
        setInvalid(true);
        render();
        input.focus();
        return;
    }
    setInvalid(false);
    if (await sendMessage(text) && input.value.trim() === text) input.value = "";
});
byId("message").addEventListener("input", () => {
    if (byId("message").value.trim()) setInvalid(false);
    renderCounter();
});
byId("message").addEventListener("keydown", (event) => {
    if (event.key === "Enter" && event.ctrlKey && !event.isComposing) {
        event.preventDefault();
        byId("composer").requestSubmit();
    }
});

document.addEventListener("click", (event) => {
    const button = event.target.closest("button");
    if (!button) return;
    if (button.dataset.roleChoice && button.dataset.roleChoice !== state.role) {
        cancelRequest();
        stopSpeaking();
        closeArchive();
        state.role = button.dataset.roleChoice;
        storage.set("cp-role", state.role);
        byId("message").value = "";
        setInvalid(false);
        render();
        if (state.role === "student") void loadHealth();
    } else if (button.dataset.tab === "archive") {
        state.tab = "archive";
        openArchive();
    } else if (button.dataset.tab && button.dataset.tab !== state.tab) {
        closeArchive();
        cancelRequest();
        state.tab = button.dataset.tab;
        state.heroExpanded = false;
        render();
        // 窄屏栏目是横向滚动的，切换后把当前项滚进视野
        document.querySelector(".student-nav button[aria-current='true']")
            ?.scrollIntoView({ block: "nearest", inline: "center" });
    } else if (button.dataset.tab === state.tab && state.heroExpanded === false) {
        // 重复点当前栏目：把收起的说明重新展开
        state.heroExpanded = true;
        render();
    } else if (button.dataset.message) {
        void sendMessage(button.dataset.message);
    } else if (button.dataset.answer && !state.request) {
        const survey = mode().survey;
        if (!survey) return;
        survey.answers[survey.questions[survey.index].id] = button.dataset.answer === "yes";
        if (survey.index + 1 === survey.questions.length) {
            void sendMessage(JSON.stringify({ answers: survey.answers }), { surveyReply: true });
        } else {
            survey.index++;
            render();
            byId("question-text").focus();
        }
    }
});

byId("clear").addEventListener("click", () => {
    cancelRequest();
    stopSpeaking();
    Object.assign(mode(), { sessionId: null, survey: null, training: null, envelope: null, question: "", intent: "", elapsed: null, firstTextMs: null, error: "", history: [] });
    state.heroExpanded = false;
    renderedHistory = "";
    storage.set("cp-session-" + state.role, null);
    byId("message").value = "";
    byId("photo-input").value = "";
    setInvalid(false);
    render();
    byId("message").focus();
});

byId("pipeline-toggle").addEventListener("click", () => {
    setPipelineExpanded(byId("pipeline-toggle").getAttribute("aria-expanded") !== "true");
});

byId("hero-toggle").addEventListener("click", () => {
    state.heroExpanded = !state.heroExpanded;
    render();
});

byId("photo").addEventListener("click", () => {
    if (state.request || mode().survey) return;
    byId("photo-input").click();
});
byId("photo-input").addEventListener("change", () => {
    const file = byId("photo-input").files?.[0];
    byId("photo-input").value = "";
    choosePhoto(file);
});

render();
void loadHealth();

const archiveTypes = { risk: "岗位风险", selfcheck: "症状自查", exam: "培训考核", material: "宣教物料" };

function hideModal() {
    byId("archive-confirm").hidden = true;
    document.body.classList.remove("has-modal");
}

function openModal() {
    byId("archive-confirm").hidden = false;
    document.body.classList.add("has-modal");
    byId("archive-cancel").focus();
}

function closeModal() {
    if (byId("archive-confirm").hidden) return;
    hideModal();
    byId("archive-delete").focus();
}

function closeArchive() {
    state.archiveOpen = false;
    state.archiveRequest?.abort();
    state.archiveRequest = null;
    if (state.tab === "archive") state.tab = "search";
    hideModal();
}

function openArchive() {
    cancelRequest();
    stopSpeaking();
    state.archiveOpen = true;
    render();
    byId("archive-title").focus();
    void loadArchive();
}

function drawArchive(data) {
    const summary = byId("archive-summary");
    const items = byId("archive-items");
    summary.replaceChildren();
    items.replaceChildren();
    for (const [type, label] of Object.entries(archiveTypes)) {
        const cell = document.createElement("div");
        const name = document.createElement("dt");
        const number = document.createElement("dd");
        name.textContent = label;
        number.textContent = String(data?.summary?.[type] ?? 0);
        cell.append(name, number);
        summary.append(cell);
    }
    for (const entry of data?.items ?? []) {
        const row = document.createElement("li");
        row.dataset.type = entry.type || "";
        const head = document.createElement("div");
        head.className = "archive-item-head";
        const tag = document.createElement("span");
        tag.className = "archive-tag";
        tag.textContent = archiveTypes[entry.type] || "记录";
        const time = document.createElement("time");
        time.dateTime = entry.createdAt;
        time.textContent = new Date(entry.createdAt).toLocaleString("zh-CN", { hour12: false });
        head.append(tag, time);
        const title = document.createElement("strong");
        title.className = "archive-item-title";
        // 类型已经由标签表达，标题里重复的前缀就不再显示
        const prefix = (archiveTypes[entry.type] || "") + " · ";
        title.textContent = (archiveTypes[entry.type] && entry.title.startsWith(prefix))
            ? entry.title.slice(prefix.length) : entry.title;
        const detail = document.createElement("p");
        detail.textContent = entry.detail;
        row.append(head, title, detail);
        if (entry.nextExamAt) {
            const due = document.createElement("span");
            due.className = "archive-due-tag";
            due.textContent = "下次检查 " + new Date(entry.nextExamAt).toLocaleDateString("zh-CN");
            row.append(due);
        }
        items.append(row);
    }
    drawDue(data?.items ?? []);
    return items.childElementCount;
}

const DAY_MS = 86400000;

// 只提示最近的一次在岗检查；到期后转成红色提醒。
function drawDue(items) {
    const banner = byId("archive-due");
    const next = items
        .filter((entry) => entry.nextExamAt)
        .map((entry) => new Date(entry.nextExamAt))
        .filter((date) => !Number.isNaN(date.getTime()))
        .sort((a, b) => a - b)[0];
    banner.className = "archive-due";
    if (!next) {
        banner.hidden = true;
        banner.textContent = "";
        return;
    }
    const days = Math.ceil((next.getTime() - Date.now()) / DAY_MS);
    const dateText = next.toLocaleDateString("zh-CN");
    banner.textContent = days < 0
        ? "在岗职业健康检查已到期（原定 " + dateText + "），请尽快安排复查。"
        : "下次在岗职业健康检查：" + dateText + "，还有 " + days + " 天。";
    if (days < 0) banner.classList.add("is-overdue");
    else if (days <= 90) banner.classList.add("is-soon");
    banner.hidden = false;
}

function drawArchiveSkeleton() {
    const items = byId("archive-items");
    items.replaceChildren();
    for (let index = 0; index < 3; index++) {
        const row = document.createElement("li");
        row.className = "skeleton-row";
        row.setAttribute("aria-hidden", "true");
        for (const width of ["32%", "58%", "86%"]) {
            const bar = document.createElement("span");
            bar.className = "skeleton";
            bar.style.width = width;
            row.append(bar);
        }
        items.append(row);
    }
}

async function loadArchive(deleted = false) {
    state.archiveRequest?.abort();
    const request = new AbortController();
    state.archiveRequest = request;
    const id = mode().sessionId;
    const status = byId("archive-status");
    const empty = "还没有记录，去做一次风险自查或症状自查吧";
    drawArchive(null);
    byId("archive-export").disabled = true;
    byId("archive-delete").disabled = true;
    byId("archive-print").disabled = true;
    if (!id) {
        byId("archive-empty").hidden = false;
        status.textContent = empty;
        return;
    }
    byId("archive-empty").hidden = true;
    drawArchiveSkeleton();
    status.textContent = "正在读取档案…";
    try {
        const response = await fetch(archiveUrl(id), { signal: request.signal, cache: "no-store" });
        if (!response.ok) throw new Error();
        const data = await response.json();
        if (state.archiveRequest !== request || !state.archiveOpen) return;
        const count = drawArchive(data);
        byId("archive-empty").hidden = count > 0;
        status.textContent = count ? "" : (deleted ? "档案已删除。" : "") + empty;
        byId("archive-export").disabled = !count;
        byId("archive-delete").disabled = !count;
        byId("archive-print").disabled = !count;
    } catch {
        if (!request.signal.aborted) {
            drawArchive(null);
            status.textContent = "暂时无法读取档案，请返回后重试。";
        }
    }
}

function archiveUrl(id) {
    return "/api/archive/" + encodeURIComponent(id);
}

byId("worker-archive").addEventListener("click", openArchive);
byId("archive-back").addEventListener("click", () => {
    closeArchive();
    render();
    (state.role === "worker" ? byId("worker-archive") : document.querySelector('[data-tab="search"]')).focus();
});
byId("archive-delete").addEventListener("click", openModal);
byId("archive-print").addEventListener("click", () => {
    if (!state.archiveOpen || byId("archive-print").disabled) return;
    document.body.classList.add("print-archive");
    try {
        window.print();
    } finally {
        document.body.classList.remove("print-archive");
    }
});
byId("archive-cancel").addEventListener("click", closeModal);
byId("archive-confirm").addEventListener("click", (event) => {
    if (event.target === byId("archive-confirm")) closeModal();
});
byId("archive-confirm").addEventListener("keydown", (event) => {
    if (event.key !== "Tab") return;
    const focusable = [...byId("archive-confirm").querySelectorAll("button:not(:disabled)")];
    if (!focusable.length) return;
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (event.shiftKey && document.activeElement === first) {
        event.preventDefault();
        last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault();
        first.focus();
    }
});
document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") closeModal();
});
byId("archive-remove").addEventListener("click", async () => {
    const id = mode().sessionId;
    const request = state.archiveRequest;
    if (!id) return;
    byId("archive-remove").disabled = true;
    try {
        const response = await fetch(archiveUrl(id), { method: "DELETE", cache: "no-store" });
        if (!response.ok) throw new Error();
        if (state.archiveOpen && state.archiveRequest === request) {
            hideModal();
            byId("archive-title").focus();
            await loadArchive(true);
        }
    } catch {
        if (state.archiveOpen && state.archiveRequest === request) {
            byId("archive-status").textContent = "删除未完成，请重试。";
        }
    } finally {
        byId("archive-remove").disabled = false;
    }
});
byId("archive-export").addEventListener("click", async () => {
    const id = mode().sessionId;
    const request = state.archiveRequest;
    if (!id) return;
    try {
        const response = await fetch(archiveUrl(id) + "/export", { cache: "no-store", signal: request?.signal });
        if (!response.ok) throw new Error();
        const blob = await response.blob();
        if (state.archiveRequest !== request || !state.archiveOpen) return;
        const url = URL.createObjectURL(blob);
        const link = document.createElement("a");
        link.href = url;
        link.download = "职业健康档案.md";
        document.body.append(link);
        link.click();
        link.remove();
        setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch {
        if (state.archiveOpen && state.archiveRequest === request) {
            byId("archive-status").textContent = "导出未完成，请重试。";
        }
    }
});

const revealPanels = document.querySelectorAll(".panel, #student-topic");
if ("IntersectionObserver" in window && revealPanels.length) {
    const observer = new IntersectionObserver((entries) => {
        for (const entry of entries) {
            if (!entry.isIntersecting) continue;
            entry.target.classList.add("is-visible");
            observer.unobserve(entry.target);
        }
    }, { rootMargin: "0px 0px -6% 0px" });
    for (const panel of revealPanels) {
        panel.classList.add("reveal");
        observer.observe(panel);
    }
}
