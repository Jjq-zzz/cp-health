// 仅在离线审查副本中执行，用浏览器计算实际样式。
const rows = [];
const worker = document.body.dataset.role === "worker";
const add = (status, item, node, detail) => {
    const selector = node.id ? "#" + node.id : node.localName +
        [...node.classList].map(name => "." + name).join("");
    rows.push([status, item, selector, detail]);
};
const px = value => /^-?[\d.]+px$/.test(value) ? parseFloat(value) : null;
const rgba = value => {
    const found = /^rgba?\((.+)\)$/.exec(value);
    if (!found) return null;
    const parts = found[1].split(",").map(Number);
    return parts.length === 3 ? [...parts, 1] : parts;
};
const blend = (top, bottom) => top.slice(0, 3).map((v, i) =>
    v * top[3] + bottom[i] * (1 - top[3]));
const luminance = color => color.reduce((sum, channel, i) => {
    const s = channel / 255;
    const linear = s <= 0.04045 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
    return sum + linear * [0.2126, 0.7152, 0.0722][i];
}, 0);

function background(node) {
    const layers = [];
    for (let el = node; el; el = el.parentElement) {
        const style = getComputedStyle(el);
        if (style.backgroundImage !== "none" || style.opacity !== "1" || style.filter !== "none") return null;
        const layer = rgba(style.backgroundColor);
        if (!layer) return null;
        layers.push(layer);
        if (layer[3] === 1) return layers.reverse().reduce((base, top) => blend(top, base), [0, 0, 0]);
    }
    return null;
}

document.querySelectorAll("[hidden]").forEach(node => node.removeAttribute("hidden"));
document.querySelectorAll("[data-role-choice]").forEach(node =>
    node.setAttribute("aria-pressed", String(node.dataset.roleChoice === document.body.dataset.role)));
const samples = [
    ["#answer", "回答正文"], ["#error", "操作未完成"], ["#progress", "答题进度"],
    ["#level", "岗位分级"], ["#follow-up-text", "请补充实测浓度"],
    ["#archive-items", "<li><time>演示时间</time><p>记录摘要</p></li>"],
    ["#citation-list", "<details class='citation' open><summary>引用标题</summary><p>条款摘录</p></details>"],
    ["#result-actions", "<button>后续行动</button>"],
];
for (const [selector, content] of samples) {
    const node = document.querySelector(selector);
    if (node && !node.textContent.trim()) node.innerHTML = content;
}
let textCount = 0, touchCount = 0, lowest = Infinity;
const bodySize = px(getComputedStyle(document.body).fontSize);
if (worker && (bodySize === null || bodySize < 18)) {
    add(2, "A 字号", document.body, "工人模式基础字号未达到 18px");
}
for (const node of document.body.querySelectorAll("*")) {
    if (node.closest("svg, script, style, [aria-hidden=true]")) continue;
    const style = getComputedStyle(node);
    const text = [...node.childNodes].some(child => child.nodeType === 3 && child.textContent.trim());
    const input = node.matches("textarea, input:not([type=hidden])");
    if (text || input) {
        const textStyle = input && node.getAttribute("placeholder") ? getComputedStyle(node, "::placeholder") : style;
        const size = px(textStyle.fontSize);
        textCount++;
        if (size === null) add(1, "A 字号", node, "无法判定实际字号");
        else if (worker && node.matches("body, p, li, .answer, #answer") && size < 18) {
            add(2, "A 字号", node, size + "px，正文下限 18px");
        } else if (size < 13) add(1, "A 字号", node, size + "px，低于 13px");
        const fg = rgba(textStyle.color);
        const bg = background(node);
        if (!fg || !bg || textStyle.opacity !== "1") {
            add(1, "C 对比度", node, "无法判定前景或背景");
        } else {
            const light = [luminance(blend(fg, bg)), luminance(bg)].sort((a, b) => b - a);
            const ratio = (light[0] + .05) / (light[1] + .05);
            lowest = Math.min(lowest, ratio);
            const large = size >= 24 || (size >= 18.66 && Number(textStyle.fontWeight) >= 700);
            if (ratio < (large ? 3 : 4.5)) add(large ? 1 : 2, "C 对比度", node,
                ratio.toFixed(2) + ":1，阈值 " + (large ? 3 : 4.5) + ":1");
        }
    }
    if (node.matches("button, [role=button], a.button, a.btn, a.primary, a.secondary, a.text-button, summary")) {
        touchCount++;
        const min = [style.minHeight, style.minWidth].map(px);
        if (min.some(value => value === null || value < 44)) add(1, "B 触控目标", node,
            "最小高宽 " + style.minHeight + " × " + style.minWidth + "，需确认实际点击区域");
    }
}
// 计算样式基线：只在原有检查跑完后补齐动态节点并采集，不改动上面的判定。
const answerRoot = document.querySelector("#answer");
if (answerRoot && !answerRoot.querySelector(".answer-lead")) {
    answerRoot.insertAdjacentHTML("afterbegin", "<p class='answer-lead'>示例小标题</p>");
}
const citationRoot = document.querySelector("#citation-list");
if (citationRoot && !citationRoot.querySelector(".citation-summary")) {
    const summary = citationRoot.querySelector(".citation summary");
    if (summary) summary.insertAdjacentHTML("afterbegin", "<span class='citation-summary'>引用标题</span>");
}
const styleProbes = [
    ".site-header", ".site-header .brand-name", "#worker-title", ".lead", "#answer",
    ".answer-lead", ".citation", ".citation-summary", "button.primary", "#message",
];
const styleProps = ["fontFamily", "fontSize", "fontWeight", "color", "backgroundColor",
    "letterSpacing", "lineHeight", "borderRadius"];
const styles = {};
for (const selector of styleProbes) {
    const node = document.querySelector(selector);
    if (!node) {
        styles[selector] = null;
        continue;
    }
    const computed = getComputedStyle(node);
    const record = {};
    for (const property of styleProps) record[property] = computed[property];
    styles[selector] = record;
}
const output = document.createElement("pre");
output.id = "audit-result";
output.textContent = JSON.stringify({rows, textCount, touchCount, lowest, width: innerWidth, styles});
document.body.replaceChildren(output);
