/* 工具台脚本：零依赖原生实现
   约定一：模型输出一律走 textContent，禁止 innerHTML 拼接。
   约定二：所有请求复用既有 /api/chat 与 /api/archive 契约，不新增后端接口。
   约定三：会话编号存在本机浏览器，档案台账页读取同一键名。 */
(function () {
    "use strict";

    var SESSION_KEY = "cp-session-platform";

    /* 各 Agent 的展示名，与后端 agent 字段对应 */
    var AGENT_LABELS = {
        risk: "岗位风险分级 Agent",
        edu: "科普宣教 Agent",
        selfcheck: "症状自查 Agent",
        training: "培训考核 Agent",
        material: "宣教物料 Agent",
        compliance: "合规识别 Agent",
        group: "群体健康分析 Agent",
        safety: "安全拦截",
        router: "路由兜底"
    };

    /* 结构化事实的中文标签，未列出的键直接使用原键名 */
    var FACT_LABELS = {
        grade: "风险等级",
        gradeLabel: "等级名称",
        level: "预防层级",
        levelLabel: "层级说明",
        wm: "粉尘浓度 Wm",
        wb: "班制 Wb",
        wl: "工时 Wl",
        g: "体力强度 G",
        pcTwa: "接触比值",
        examInterval: "检查周期",
        dustType: "粉尘类型",
        total: "覆盖人数",
        highRiskRatio: "高风险占比",
        maskRate: "防护用品使用率",
        symptomMax: "最高症状得分",
        missing: "缺失项",
        passed: "是否通过",
        score: "得分",
        answered: "已答题数",
        wrongIds: "错题",
        completedAt: "完成时间",
        pendingField: "待填字段",
        reportType: "报告类型",
        dataComplete: "数据是否完整",
        consistent: "口径是否一致"
    };

    /* 不在事实区展示的长字段 */
    var FACT_SKIP = { questions: true, answeredIds: true, materialJobId: true, mode: true };

    /* 枚举值的中文显示，未匹配时原样展示 */
    var FACT_FORMAT = {
        grade: { UNDETERMINED: "未分级" },
        dustType: { SILICA: "矽尘", COAL: "煤尘", OTHER: "其他粉尘" },
        passed: { "true": "通过", "false": "未通过" }
    };

    /* 后端哨兵值（如 -1.0）不代表真实数据，统一显示为待补充 */
    function factValue(key, value) {
        var text = String(value);
        if (/^-[\d.]+$/.test(text)) return "待补充";
        var table = FACT_FORMAT[key];
        return (table && table[text]) || text;
    }

    /* total 在群体报告里是覆盖人数、在培训里是总题数，按模块区分 */
    function factLabel(agent, key) {
        if (key === "total") return agent === "training" ? "总题数" : "覆盖人数";
        return FACT_LABELS[key] || key;
    }

    var RISK_LABELS = { LOW: "低风险", MEDIUM: "中风险", HIGH: "高风险", UNDETERMINED: "未判定", UNKNOWN: "未判定" };

    /* 工具目录注册表：新增工具只改这里，页面自动出卡片 */
    var TOOLS = [
        {
            id: "risk",
            name: "岗位风险分级",
            desc: "按粉尘类型、实测浓度、游离二氧化硅含量与工龄计算分级，并给出检查周期。等级由程序计算，不由模型猜测。",
            category: "查询",
            tags: ["确定性计算", "GBZ/T 229.1"],
            prompt: "我是掘进工，干了五年，车间粉尘浓度实测 6.2，游离二氧化硅 30%"
        },
        {
            id: "edu",
            name: "条款查询",
            desc: "检索本地标准语料，回答里带条款号与原文摘录，来源可回查。",
            category: "查询",
            tags: ["RAG 检索", "引用可回溯"],
            prompt: "什么是二级预防"
        },
        {
            id: "selfcheck",
            name: "症状自查",
            desc: "按问卷逐项记录症状，给出是否建议到专业机构检查的指引，不做判断。",
            category: "自查",
            tags: ["问卷外置", "不诊断"],
            prompt: "我想做个症状自查"
        },
        {
            id: "training",
            name: "培训考核",
            desc: "从外部题库随机抽题，答完给出得分与错题回顾，答案不随题目下发。",
            category: "培训",
            tags: ["题库外置", "可复考"],
            prompt: "我想做培训考核"
        },
        {
            id: "material",
            name: "宣教物料",
            desc: "按岗位与受众生成班前会用得上的宣教材料，数字必须命中已核验原句。",
            category: "培训",
            tags: ["数字门禁", "可导出"],
            prompt: "帮我生成一份班前会用的防尘口罩宣教物料"
        },
        {
            id: "group",
            name: "群体风险评估",
            desc: "汇总班组人数、高风险占比与防护用品使用情况，输出群体层面的简报。",
            category: "管理",
            tags: ["班组视角", "汇总口径"],
            prompt: "我们班组有 60 人，想做个群体职业健康风险评估"
        },
        {
            id: "archive",
            name: "档案台账",
            desc: "按会话编号查看匿名档案时间线，可导出 Markdown 或清空本会话记录。",
            category: "管理",
            tags: ["匿名", "可删除"],
            href: "/platform/archive.html"
        }
    ];

    /* ───────── 基础工具 ───────── */

    function byId(id) {
        return document.getElementById(id);
    }

    function el(tag, className, text) {
        var node = document.createElement(tag);
        if (className) node.className = className;
        if (text !== undefined && text !== null) node.textContent = String(text);
        return node;
    }

    function readSession() {
        try {
            return localStorage.getItem(SESSION_KEY) || "";
        } catch (error) {
            return "";
        }
    }

    function writeSession(id) {
        if (typeof id !== "string" || !id) return;
        try {
            localStorage.setItem(SESSION_KEY, id);
        } catch (error) {
            // 浏览器禁用存储时，会话仍可在当前页面继续使用。
        }
    }

    function isUuid(value) {
        return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
    }

    /* ───────── 顶部服务状态 ───────── */

    function initHealth() {
        var label = document.querySelector("[data-health]");
        var retry = document.querySelector("[data-health-retry]");
        if (!label) return;

        function check() {
            label.textContent = "正在检测服务状态";
            fetch("/api/health", { cache: "no-store" })
                .then(function (response) {
                    if (!response.ok) throw new Error("服务不可用");
                    return response.json();
                })
                .then(function (data) {
                    var parts = ["服务正常"];
                    if (typeof data.knowledgeChunks === "number") parts.push("语料 " + data.knowledgeChunks + " 条");
                    parts.push(data.llmConfigured ? "模型已配置" : "离线规则模式");
                    label.textContent = parts.join(" · ");
                })
                .catch(function () {
                    label.textContent = "未检测到后端服务 · 页面仍可浏览";
                });
        }

        if (retry) {
            retry.addEventListener("click", check);
        }
        check();
    }

    /* ───────── 工具目录 ───────── */

    function initDirectory() {
        var grid = byId("toolGrid");
        if (!grid) return;
        var search = byId("toolSearch");
        var filters = byId("toolFilters");
        var count = byId("toolCount");
        var input = byId("message");
        var status = byId("chatStatus");
        var active = "全部";
        var keyword = "";

        var categories = ["全部"];
        TOOLS.forEach(function (tool) {
            if (categories.indexOf(tool.category) < 0) categories.push(tool.category);
        });

        categories.forEach(function (name) {
            var chip = el("button", "pf-chip", name);
            chip.type = "button";
            chip.setAttribute("aria-pressed", name === active ? "true" : "false");
            chip.addEventListener("click", function () {
                active = name;
                Array.prototype.forEach.call(filters.children, function (node) {
                    node.setAttribute("aria-pressed", node === chip ? "true" : "false");
                });
                render();
            });
            filters.appendChild(chip);
        });

        function matches(tool) {
            if (active !== "全部" && tool.category !== active) return false;
            if (!keyword) return true;
            var haystack = (tool.name + tool.desc + tool.tags.join("")).toLowerCase();
            return haystack.indexOf(keyword) >= 0;
        }

        function render() {
            grid.textContent = "";
            var shown = TOOLS.filter(matches);
            if (!shown.length) {
                grid.appendChild(el("p", "pf-empty", "没有匹配的工具，换个关键词试试。"));
            }
            shown.forEach(function (tool) {
                var card;
                if (tool.href) {
                    card = document.createElement("a");
                    card.href = tool.href;
                    card.className = "pf-tool";
                } else {
                    card = el("button", "pf-tool");
                    card.type = "button";
                    card.addEventListener("click", function () {
                        useTool(tool);
                    });
                }
                card.appendChild(el("span", "pf-tool__name", tool.name));
                card.appendChild(el("span", "pf-tool__desc", tool.desc));
                var meta = el("span", "pf-tool__meta");
                meta.appendChild(el("span", "pf-tag", tool.category));
                tool.tags.forEach(function (tag) {
                    meta.appendChild(el("span", "pf-tag pf-tag--muted", tag));
                });
                card.appendChild(meta);
                grid.appendChild(card);
            });
            if (count) count.textContent = "共 " + shown.length + " 个工具";
        }

        function useTool(tool) {
            if (!input) return;
            input.value = tool.prompt || "";
            input.focus();
            if (status) {
                status.dataset.tone = "";
                status.textContent = "已载入「" + tool.name + "」的示例问题，可直接发送或改成你的说法。";
            }
            var chat = byId("chat");
            if (chat && chat.scrollIntoView) chat.scrollIntoView({ behavior: "smooth", block: "start" });
        }

        if (search) {
            search.addEventListener("input", function () {
                keyword = search.value.trim().toLowerCase();
                render();
            });
        }
        render();
    }

    /* ───────── 问答：SSE 解析与渲染 ───────── */

    function readEventStream(body, onEvent) {
        var reader = body.getReader();
        var decoder = new TextDecoder();
        var buffer = "";

        function dispatch(block) {
            var event = "message";
            var lines = [];
            block.split(/\r?\n/).forEach(function (line) {
                var separator = line.indexOf(":");
                if (separator < 0) return;
                var key = line.slice(0, separator);
                var value = line.slice(separator + 1).replace(/^ /, "");
                if (key === "event") event = value;
                if (key === "data") lines.push(value);
            });
            if (!lines.length) return;
            try {
                onEvent(event, JSON.parse(lines.join("\n")));
            } catch (error) {
                // 单条事件解析失败不影响后续事件。
            }
        }

        function drain() {
            var boundary;
            while ((boundary = /\r?\n\r?\n/.exec(buffer))) {
                var block = buffer.slice(0, boundary.index);
                buffer = buffer.slice(boundary.index + boundary[0].length);
                dispatch(block);
            }
        }

        return (function loop() {
            return reader.read().then(function (chunk) {
                if (chunk.done) {
                    buffer += decoder.decode();
                    drain();
                    if (buffer.trim()) dispatch(buffer);
                    return reader.cancel().catch(function () {});
                }
                buffer += decoder.decode(chunk.value, { stream: true });
                drain();
                return loop();
            });
        })();
    }

    function friendlyError(status, message) {
        if (status === 429) return "操作太频繁，请等一分钟再试。";
        if (status === 400) return message || "请检查输入内容。";
        if (status === 503) return "服务暂不可用，请稍后再试。";
        return message || "暂时无法完成请求，请稍后重试。";
    }

    function renderAnswer(payload, previewText) {
        var panel = byId("answer");
        if (!panel) return;
        panel.textContent = "";
        panel.hidden = false;
        /* 重放入场动效：先移除类并强制重排，再加回，保证第二次回答也会播放 */
        panel.classList.remove("is-new");
        void panel.offsetWidth;
        panel.classList.add("is-new");
        panel.addEventListener("animationend", function () {
            panel.classList.remove("is-new");
        }, { once: true });

        var head = el("div", "pf-answer__head");
        var agent = AGENT_LABELS[payload.agent] || payload.agent || "回答";
        head.appendChild(el("span", "pf-answer__agent", agent));
        /* 只有真正算出了等级才显示风险徽标，未判定留白比显示「未判定」更像失败 */
        if (payload.riskLevel && payload.riskLevel !== "UNKNOWN" && payload.riskLevel !== "UNDETERMINED") {
            var level = el("span", "pf-level", RISK_LABELS[payload.riskLevel] || payload.riskLevel);
            level.dataset.level = payload.riskLevel;
            head.appendChild(level);
        }
        panel.appendChild(head);

        var body = el("div", "pf-answer__body");
        var text = typeof payload.answer === "string" && payload.answer ? payload.answer : (previewText || "");
        /* 培训 quiz 模式：原文里的机器格式题干交给可点选题组渲染，正文只留引导句 */
        var training = payload.facts ? renderTrainingQuiz(payload) : null;
        if (training && payload.facts && payload.facts.mode === "quiz") {
            text = text.split(/\n+/).filter(function (line) {
                return !/^(q\d+\s|\d+\s)/.test(line.trim());
            }).join("\n");
        }
        text.split(/\n+/).forEach(function (line) {
            var trimmed = line.trim();
            if (trimmed) body.appendChild(el("p", null, trimmed));
        });
        panel.appendChild(body);

        if (payload.facts) {
            var quiz = renderQuiz(payload);
            if (quiz) panel.appendChild(quiz);
            if (training) panel.appendChild(training);
            var keys = Object.keys(payload.facts).filter(function (key) {
                return !FACT_SKIP[key] && payload.facts[key];
            });
            if (keys.length) {
                var facts = el("dl", "pf-facts");
                keys.forEach(function (key) {
                    var item = el("div");
                    item.appendChild(el("dt", null, factLabel(payload.agent, key)));
                    item.appendChild(el("dd", null, factValue(key, payload.facts[key])));
                    facts.appendChild(item);
                });
                panel.appendChild(facts);
            }
        }

        if (Array.isArray(payload.citations) && payload.citations.length) {
            var cites = el("div", "pf-cites");
            payload.citations.forEach(function (citation) {
                var details = document.createElement("details");
                details.className = "pf-cite";
                var summary = document.createElement("summary");
                summary.appendChild(el("span", null, [citation.std, citation.clause].filter(Boolean).join(" · ") || "引用"));
                details.appendChild(summary);
                details.appendChild(el("p", "pf-cite__quote", citation.quote || "该条引用没有摘录。"));
                cites.appendChild(details);
            });
            panel.appendChild(cites);
        }

        if (Array.isArray(payload.safetyFlags) && payload.safetyFlags.length) {
            var note = el("div", "pf-note");
            note.appendChild(el("p", null, "安全标记：" + payload.safetyFlags.join("、")));
            panel.appendChild(note);
        }

        if (Array.isArray(payload.actions) && payload.actions.length) {
            var actions = el("div", "pf-actions");
            payload.actions.forEach(function (action) {
                var button = el("button", "pf-chip", action.label || action.type);
                button.type = "button";
                button.addEventListener("click", function () {
                    var input = byId("message");
                    if (!input) return;
                    input.value = action.label || "";
                    input.focus();
                });
                actions.appendChild(button);
            });
            panel.appendChild(actions);
        }

        if (payload.disclaimer) {
            panel.appendChild(el("p", "pf-disclaimer", payload.disclaimer));
        }
    }

    /* 症状自查：把 facts.questions 的 JSON 还原成可作答问卷，提交时拼成「第1题是，第2题否」 */
    function renderQuiz(payload) {
        if (!payload.facts || payload.agent !== "selfcheck" || !payload.facts.questions) return null;
        var list;
        try {
            list = JSON.parse(payload.facts.questions);
        } catch (error) {
            return null;
        }
        if (!Array.isArray(list) || !list.length) return null;
        var box = el("div", "pf-quiz");
        var hint = el("p", "pf-quiz__hint", "逐题选「是」或「否」，全部选完后点提交。");
        box.appendChild(hint);
        var answers = [];
        var ol = document.createElement("ol");
        ol.className = "pf-quiz__list";
        list.forEach(function (item, index) {
            answers.push(null);
            var li = document.createElement("li");
            var question = el("p", "pf-quiz__q", item.text || ("第" + (index + 1) + "题"));
            if (item.redFlag) question.appendChild(el("span", "pf-quiz__flag", "需要重视"));
            li.appendChild(question);
            var options = el("div", "pf-quiz__opts");
            ["是", "否"].forEach(function (label) {
                var button = document.createElement("button");
                button.type = "button";
                button.className = "pf-quiz__opt";
                button.textContent = label;
                button.setAttribute("aria-pressed", "false");
                button.addEventListener("click", function () {
                    answers[index] = label;
                    Array.prototype.forEach.call(options.children, function (other) {
                        other.setAttribute("aria-pressed", other === button ? "true" : "false");
                    });
                });
                options.appendChild(button);
            });
            li.appendChild(options);
            ol.appendChild(li);
        });
        box.appendChild(ol);
        var submit = document.createElement("button");
        submit.type = "button";
        submit.className = "pf-quiz__submit";
        submit.textContent = "提交答卷";
        submit.addEventListener("click", function () {
            var missing = answers.filter(function (item) {
                return item === null;
            }).length;
            if (missing) {
                hint.textContent = "还有 " + missing + " 题没选。";
                return;
            }
            var input = byId("message");
            var form = byId("chatForm");
            if (!input || !form) return;
            input.value = answers.map(function (item, index) {
                return "第" + (index + 1) + "题" + item;
            }).join("，");
            form.requestSubmit();
        });
        box.appendChild(submit);
        return box;
    }

    /* 培训考核：把题目渲染成可点选的选择题，点选项即以单题 JSON 提交 */
    /* 评分回应（mode=grading）不带题目，用这缓存补渲染剩余题 */
    var trainingBank = null;

    function renderTrainingQuiz(payload) {
        if (!payload.facts || payload.agent !== "training") return null;
        var mode = payload.facts.mode;
        var bank = parseQuestionBank(payload.facts.questions);
        if (bank) {
            trainingBank = { list: bank, answered: {} };
        }
        if (trainingBank) {
            /* 已答编号在每轮回应里都会带，评分轮没有题目也要更新，已答题才不会反复出现 */
            (payload.facts.answeredIds || "").split(",").forEach(function (id) {
                if (id) trainingBank.answered[id] = true;
            });
        }

        if (mode === "record") {
            /* 交卷后给一个重考入口，直接提交后端识别的「重新答题」 */
            trainingBank = null;
            return restartBox();
        }
        if (!trainingBank) return null;
        var remaining = trainingBank.list.filter(function (item) {
            return !trainingBank.answered[item.id];
        });
        if (!remaining.length) return null;
        var box = el("div", "pf-quiz");
        var done = trainingBank.list.length - remaining.length;
        var hint = el("p", "pf-quiz__hint", done
                ? "已答 " + done + " / " + trainingBank.list.length + " 题，点选选项即提交该题答案。"
                : "点选一个选项即提交该题答案。");
        box.appendChild(hint);
        box.appendChild(optionList(remaining));
        return box;
    }

    /* facts.questions 可能是 JSON 数组，也可能是字符串，两种都能接 */
    function parseQuestionBank(raw) {
        if (!raw) return null;
        var list = raw;
        if (typeof raw === "string") {
            try { list = JSON.parse(raw); } catch (error) { return null; }
        }
        if (!Array.isArray(list) || !list.length) return null;
        return list.filter(function (item) {
            return item && item.id && item.stem && Array.isArray(item.options) && item.options.length > 1;
        });
    }

    var QUIZ_LETTERS = ["A", "B", "C", "D", "E", "F"];

    function optionList(questions) {
        var ol = document.createElement("ol");
        ol.className = "pf-quiz__list";
        questions.forEach(function (question) {
            var li = document.createElement("li");
            li.appendChild(el("p", "pf-quiz__q", question.stem));
            var options = el("div", "pf-quiz__opts");
            question.options.forEach(function (option, index) {
                var button = document.createElement("button");
                button.type = "button";
                button.className = "pf-quiz__opt";
                button.textContent = QUIZ_LETTERS[index] + "．" + option;
                button.addEventListener("click", function () {
                    var input = byId("message");
                    var form = byId("chatForm");
                    if (!input || !form) return;
                    /* 后端约定的单题作答格式：questionId + 从零开始的 choice */
                    input.value = JSON.stringify({ questionId: question.id, choice: index });
                    form.requestSubmit();
                });
                options.appendChild(button);
            });
            li.appendChild(options);
            ol.appendChild(li);
        });
        return ol;
    }

    function restartBox() {
        var box = el("div", "pf-quiz");
        var hint = el("p", "pf-quiz__hint", "想再考一次可以点下面的按钮。");
        var submit = document.createElement("button");
        submit.type = "button";
        submit.className = "pf-quiz__submit";
        submit.textContent = "重新答题";
        submit.addEventListener("click", function () {
            var input = byId("message");
            var form = byId("chatForm");
            if (!input || !form) return;
            input.value = "重新答题";
            form.requestSubmit();
        });
        box.appendChild(hint);
        box.appendChild(submit);
        return box;
    }

    function initChat() {
        var form = byId("chatForm");
        if (!form) return;
        var input = byId("message");
        var send = byId("send");
        var status = byId("chatStatus");
        var panel = byId("answer");
        var controller = null;

        function setStatus(text, tone) {
            if (!status) return;
            status.textContent = text;
            status.dataset.tone = tone || "";
        }

        /* 服务重启后浏览器里存的旧会话编号会失效，409 时清掉本地编号自动重发一次 */
        form.addEventListener("submit", function (event) {
            event.preventDefault();
            var message = input.value.trim();
            if (!message || (send && send.getAttribute("aria-busy") === "true")) return;

            dispatch(0);

            function dispatch(attempt) {
            if (controller) controller.abort();
            controller = new AbortController();
            if (send) {
                send.setAttribute("aria-busy", "true");
                send.disabled = true;
            }
            if (panel) {
                panel.hidden = false;
                panel.textContent = "";
                panel.appendChild(el("p", "pf-status-line", "正在生成回答…"));
            }
            setStatus("正在请求…");

            var body = { message: message, role: "worker" };
            var session = readSession();
            if (session) body.sessionId = session;

            var preview = "";
            var envelope = null;
            var failure = "";
            var expired = false;

            fetch("/api/chat", {
                method: "POST",
                headers: { "Content-Type": "application/json", Accept: "text/event-stream" },
                body: JSON.stringify(body),
                signal: controller.signal
            })
                .then(function (response) {
                    if (!response.ok && (response.headers.get("Content-Type") || "").indexOf("text/event-stream") < 0) {
                        return response.json().catch(function () { return {}; }).then(function (error) {
                            if (response.status === 409 && error.code === "SESSION_EXPIRED" && attempt === 0) {
                                expired = true;
                                return;
                            }
                            failure = friendlyError(response.status, error.message);
                        });
                    }
                    if (!response.body) throw new Error("响应为空");
                    return readEventStream(response.body, function (type, payload) {
                        if (type === "meta" && payload.sessionId) {
                            writeSession(payload.sessionId);
                        }
                        if (type === "answer" && typeof payload.text === "string") {
                            preview += payload.text;
                            if (panel) {
                                panel.textContent = "";
                                var head = el("div", "pf-answer__head");
                                head.appendChild(el("span", "pf-answer__agent", "正在输出"));
                                panel.appendChild(head);
                                var body = el("div", "pf-answer__body");
                                body.appendChild(el("p", null, preview));
                                panel.appendChild(body);
                            }
                        }
                        if (type === "envelope") {
                            envelope = payload;
                        }
                        if (type === "error") {
                            failure = friendlyError(200, payload.message);
                        }
                    });
                })
                .then(function () {
                    if (expired) {
                        // 丢弃失效编号，重开一次会话重发同一句话
                        try { localStorage.removeItem(SESSION_KEY); } catch (error) { /* 忽略存储异常 */ }
                        dispatch(1);
                        return;
                    }
                    if (failure) {
                        setStatus(failure, "error");
                        if (panel) {
                            panel.textContent = "";
                            panel.appendChild(el("p", "pf-status-line", failure));
                        }
                        return;
                    }
                    if (!envelope) {
                        setStatus("回应没有接收完整，请重试。", "error");
                        return;
                    }
                    renderAnswer(envelope, preview);
                    setStatus("回答已生成。会话编号已保存，可在档案台账查看记录。");
                })
                .catch(function (error) {
                    if (error && error.name === "AbortError") return;
                    setStatus(navigator.onLine ? "网络中断，请重试。" : "当前没有网络连接。", "error");
                })
                .then(function () {
                    if (send) {
                        send.removeAttribute("aria-busy");
                        send.disabled = false;
                    }
                });
            }
        });

        if (input) {
            input.addEventListener("keydown", function (event) {
                if (event.key === "Enter" && (event.ctrlKey || event.metaKey)) {
                    event.preventDefault();
                    form.requestSubmit();
                }
            });
        }

        /* 清空本机会话：用户卡在补字段流程时可以直接重开，不必等会话过期 */
        var clear = byId("clearSession");
        if (clear) {
            clear.addEventListener("click", function () {
                if (controller) controller.abort();
                try { localStorage.removeItem(SESSION_KEY); } catch (error) { /* 忽略存储异常 */ }
                if (input) input.value = "";
                if (panel) { panel.hidden = true; panel.textContent = ""; }
                setStatus("已清空本机会话，下次提问将开启新会话。");
            });
        }
    }

    /* ───────── 档案台账 ───────── */

    function initArchive() {
        var form = byId("archiveForm");
        if (!form) return;
        var field = byId("archiveSession");
        var status = byId("archiveStatus");
        var summary = byId("archiveSummary");
        var timeline = byId("archiveTimeline");
        var exportBtn = byId("archiveExport");
        var clearBtn = byId("archiveClear");
        var TYPE_LABELS = { risk: "岗位风险分级", selfcheck: "症状自查", exam: "培训考核", material: "宣教物料" };

        if (field && !field.value) field.value = readSession();

        function setStatus(text, tone) {
            if (!status) return;
            status.textContent = text;
            status.dataset.tone = tone || "";
        }

        function currentId() {
            return field ? field.value.trim() : "";
        }

        function load(event) {
            if (event) event.preventDefault();
            var id = currentId();
            if (!isUuid(id)) {
                setStatus("会话编号格式不正确，应为 36 位 UUID。", "error");
                return;
            }
            setStatus("正在读取档案…");
            fetch("/api/archive/" + encodeURIComponent(id), { cache: "no-store" })
                .then(function (response) {
                    if (!response.ok) throw new Error("读取失败");
                    return response.json();
                })
                .then(function (data) {
                    writeSession(id);
                    render(data);
                    setStatus(data.items && data.items.length ? "已读取 " + data.items.length + " 条记录。" : "该会话还没有档案记录。");
                })
                .catch(function () {
                    setStatus("读取失败，请确认后端服务是否可用。", "error");
                });
        }

        function render(data) {
            if (summary) {
                summary.textContent = "";
                var counts = data.summary || {};
                Object.keys(counts).forEach(function (key) {
                    var item = document.createElement("li");
                    item.appendChild(el("strong", null, counts[key]));
                    item.appendChild(el("span", null, TYPE_LABELS[key] || key));
                    summary.appendChild(item);
                });
            }
            /* 没有任何记录时显示空状态引导，摘要与时间线一并隐藏 */
            var empty = !data || !data.items || data.items.length === 0;
            var emptyBox = byId("archiveEmpty");
            if (emptyBox) emptyBox.hidden = !empty;
            if (summary) summary.hidden = empty;
            if (timeline) timeline.hidden = empty;
            if (!timeline) return;
            timeline.textContent = "";
            (data.items || []).forEach(function (item) {
                var row = document.createElement("li");
                row.appendChild(el("h3", null, (TYPE_LABELS[item.type] || item.type) + " · " + (item.title || "")));
                if (item.detail) row.appendChild(el("p", null, item.detail));
                if (item.createdAt) {
                    var time = document.createElement("time");
                    time.dateTime = item.createdAt;
                    time.textContent = String(item.createdAt).replace("T", " ").slice(0, 19);
                    row.appendChild(time);
                }
                timeline.appendChild(row);
            });
        }

        form.addEventListener("submit", load);

        if (exportBtn) {
            exportBtn.addEventListener("click", function () {
                var id = currentId();
                if (!isUuid(id)) {
                    setStatus("请先填入有效的会话编号。", "error");
                    return;
                }
                window.location.href = "/api/archive/" + encodeURIComponent(id) + "/export";
            });
        }

        if (clearBtn) {
            clearBtn.addEventListener("click", function () {
                var id = currentId();
                if (!isUuid(id)) {
                    setStatus("请先填入有效的会话编号。", "error");
                    return;
                }
                if (!window.confirm("将删除该会话的全部档案记录，且不可恢复。确定继续？")) return;
                fetch("/api/archive/" + encodeURIComponent(id), { method: "DELETE" })
                    .then(function (response) {
                        if (!response.ok) throw new Error("删除失败");
                        return response.json();
                    })
                    .then(function (data) {
                        setStatus("已删除 " + (data.removed || 0) + " 条记录。");
                        load();
                    })
                    .catch(function () {
                        setStatus("删除失败，请稍后再试。", "error");
                    });
            });
        }
    }

    /* ───────── 滚动入场 ───────── */

    function initReveal() {
        var nodes = document.querySelectorAll(".pf-card");
        if (!nodes.length) return;
        var reduce = window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
        if (reduce || typeof IntersectionObserver !== "function") return;
        var observer = new IntersectionObserver(function (entries) {
            entries.forEach(function (entry) {
                if (!entry.isIntersecting) return;
                entry.target.classList.add("is-in");
                observer.unobserve(entry.target);
            });
        }, { threshold: 0.15 });
        Array.prototype.forEach.call(nodes, function (node) {
            node.classList.add("pf-reveal");
            observer.observe(node);
        });
    }

    function init() {
        initHealth();
        initDirectory();
        initChat();
        initArchive();
        initReveal();
    }

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", init);
    } else {
        init();
    }
})();
