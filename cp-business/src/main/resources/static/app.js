"use strict";

const byId = (id) => document.getElementById(id);
const labels = { search: "条款检索", levels: "三级预防", material: "生成物料", training: "考题库" };
const topics = {
    search: ["岗位粉尘防护用品怎么选", "矽尘作业的职业健康检查周期"],
    levels: ["怎么从源头减少粉尘", "什么是二级预防", "尘肺病人怎么做康复训练"]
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
    role: storage.get("cp-role") === "student" ? "student" : "worker",
    tab: "search",
    request: null,
    speaking: false,
    modes: Object.fromEntries(["worker", "student"].map((role) => [role, {
        sessionId: storage.get("cp-session-" + role),
        envelope: null,
        survey: null,
        error: ""
    }]))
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

async function sendMessage(message, { surveyReply = false } = {}) {
    const current = mode();
    if (state.request || state.archiveOpen || placeholder() || !message.trim() || (current.survey && !surveyReply)) return false;
    const request = { role: state.role, controller: new AbortController() };
    state.request = request;
    current.error = "";
    stopSpeaking();
    render();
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
                if (type === "meta") rememberSession(request.role, payload.sessionId);
                if (type === "envelope") {
                    acceptEnvelope(current, payload);
                    received = true;
                }
                if (type === "done") finished = true;
                if (type === "error") failure = friendlyError(response.status, payload.message);
            });
            if (!failure && (!received || !finished)) failure = "回应没有接收完整，请重试";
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
    if (current.survey && received && !failure) byId("question-text").focus();
    else if (received && !failure) byId("response-title").focus();
    return !failure;
}

function acceptEnvelope(current, envelope) {
    current.envelope = envelope;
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
}

function renderCitations(citations) {
    const root = byId("citation-list");
    root.replaceChildren();
    byId("citations").hidden = citations.length === 0;
    for (const citation of citations) {
        const dense = state.role === "student";
        const item = document.createElement(dense ? "div" : "details");
        item.className = "citation";
        const heading = document.createElement(dense ? "strong" : "summary");
        heading.textContent = [citation.std, citation.clause].filter(Boolean).join("　");
        const quote = document.createElement("p");
        quote.textContent = citation.quote || "";
        item.append(heading, quote);
        root.append(item);
    }
}

function answerText(envelope) {
    const flags = envelope?.safetyFlags || [];
    if (flags.includes("blocked_input") || flags.includes("blocked_output")) {
        return "这条请求超出职业健康宣教范围。如有不适，请到职业病防治院咨询。";
    }
    return envelope?.answer || "";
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
    byId("archive").hidden = !state.archiveOpen;
    byId("worker-archive").hidden = student || state.archiveOpen;
    byId("student").hidden = !student;
    byId("student-topic").hidden = !student || state.archiveOpen;
    byId("topic-title").textContent = labels[state.tab];
    document.querySelectorAll("[data-tab]").forEach((button) => {
        if (button.dataset.tab === state.tab) button.setAttribute("aria-current", "true");
        else button.removeAttribute("aria-current");
    });
    byId("topic-examples").replaceChildren();
    if (student) for (const text of topics[state.tab] || []) addButton(byId("topic-examples"), text, text);
    byId("coming-soon").hidden = !coming;
    byId("conversation").hidden = coming || state.archiveOpen;
    byId("message-label").textContent = student ? "请输入学习问题" : "你的问题";
    byId("message").placeholder = student ? "例如，粉尘作业有哪些防护要求？" : "例如，我在井下掘进，想了解岗位粉尘风险。";
    byId("message").disabled = Boolean(survey);
    byId("send").disabled = Boolean(busy || survey);
    byId("status").textContent = busy ? "正在查询，请稍候…" : "";
    byId("error").textContent = current.error;
    byId("error").hidden = !current.error;
    byId("disclaimer-text").textContent = envelope?.disclaimer || defaultDisclaimer;

    byId("questionnaire").hidden = !survey || coming || state.archiveOpen;
    if (survey) {
        byId("progress").textContent = "第 " + (survey.index + 1) + " 题，共 " + survey.questions.length + " 题";
        byId("question-text").textContent = survey.questions[survey.index].text;
    }
    document.querySelectorAll("[data-answer]").forEach((button) => { button.disabled = busy; });
    byId("response").hidden = !responseVisible;
    byId("urgent").hidden = !responseVisible || blocked || facts.adviceLevel !== "URGENT";
    byId("response-title").textContent = envelope?.agent === "selfcheck" ? "自查建议" : "回答";
    byId("answer").textContent = answerText(envelope);
    byId("answer").scrollTop = 0;
    const level = facts.levelLabel || facts.gradeLabel || "";
    byId("level").textContent = level;
    byId("level").hidden = !level || blocked;
    byId("follow-up").hidden = !responseVisible || !facts.pendingField || blocked;
    byId("follow-up-text").textContent = facts.pendingField
        ? "需要继续补充信息，请按上方问题回答。" : "";
    byId("result-actions").replaceChildren();
    if (responseVisible && !blocked && !facts.pendingField && envelope.actions?.some((action) => action.type === "open_selfcheck")) {
        addButton(byId("result-actions"), "做个症状自查", "我想做个症状自查");
    }
    byId("result-actions").hidden = !byId("result-actions").childElementCount;
    renderCitations(responseVisible && !blocked ? envelope.citations || [] : []);
    document.querySelectorAll("[data-message]").forEach((button) => { button.disabled = Boolean(busy || survey); });
    renderVoice();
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
        render();
        input.focus();
        return;
    }
    if (await sendMessage(text) && input.value.trim() === text) input.value = "";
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
        render();
        if (state.role === "student") void loadHealth();
    } else if (button.dataset.tab === "archive") {
        state.tab = "archive";
        openArchive();
    } else if (button.dataset.tab && button.dataset.tab !== state.tab) {
        closeArchive();
        cancelRequest();
        state.tab = button.dataset.tab;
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
    Object.assign(mode(), { sessionId: null, survey: null, envelope: null, error: "" });
    storage.set("cp-session-" + state.role, null);
    byId("message").value = "";
    render();
    byId("message").focus();
});

render();
if (state.role === "student") void loadHealth();

const archiveTypes = { risk: "岗位风险", selfcheck: "症状自查", exam: "培训考核", material: "宣教物料" };

function closeArchive() {
    state.archiveOpen = false;
    state.archiveRequest?.abort();
    state.archiveRequest = null;
    if (state.tab === "archive") state.tab = "search";
    byId("archive-confirm").hidden = true;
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
        const title = document.createElement("strong");
        const detail = document.createElement("p");
        const time = document.createElement("time");
        title.textContent = entry.title;
        detail.textContent = entry.detail;
        time.dateTime = entry.createdAt;
        time.textContent = new Date(entry.createdAt).toLocaleString("zh-CN", { hour12: false });
        row.append(time, title, detail);
        items.append(row);
    }
    return items.childElementCount;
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
    status.textContent = id ? "正在读取档案…" : empty;
    if (!id) return;
    try {
        const response = await fetch(archiveUrl(id), { signal: request.signal, cache: "no-store" });
        if (!response.ok) throw new Error();
        const data = await response.json();
        if (state.archiveRequest !== request || !state.archiveOpen) return;
        const count = drawArchive(data);
        status.textContent = count ? "" : (deleted ? "档案已删除。" : "") + empty;
        byId("archive-export").disabled = !count;
        byId("archive-delete").disabled = !count;
    } catch {
        if (!request.signal.aborted) status.textContent = "暂时无法读取档案，请返回后重试。";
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
byId("archive-delete").addEventListener("click", () => {
    byId("archive-confirm").hidden = false;
    byId("archive-cancel").focus();
});
byId("archive-cancel").addEventListener("click", () => {
    byId("archive-confirm").hidden = true;
    byId("archive-delete").focus();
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
            byId("archive-confirm").hidden = true;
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
