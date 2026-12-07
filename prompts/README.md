# 提示词索引与使用顺序

| 文件 | 阶段 | 状态 | 说明 |
|---|---|---|---|
| [D1.prompt.txt](D1.prompt.txt) | D1 脚手架 | ✅ 已执行 | 纯提示词，直接喂 Codex |
| [D1-scaffold-codex.md](D1-scaffold-codex.md) | D1 | ✅ | 用法说明 + 通用六段框架 + 翻车补救话术 |
| [D2.prompt.txt](D2.prompt.txt) | D2 检索模块 | ⬜ 待执行 | 纯提示词 |
| D3.prompt.txt | D3 补语料至 20 条 + 拒答阈值调优 | ⬜ | 待写 |

---

## 执行顺序（D2）

**Codex 不是第一步。** 顺序反过来会浪费一次生成：

```
① 人工：按 data/standards/README.md 录制 ≥15 条条款（1–2 小时）
        └─ 这一步 Codex 做不了，它没有可信的国标原文
② 人工：起草 evals/qa.jsonl ≥10 条（含 4 条负样本）
③ Codex：跑 D2.prompt.txt
④ 人工：看报告里的命中率表，把没命中的 query 改成更贴近工人说法
⑤ 人工：把 _sample.md 换成真实语料后重跑测试
```

第 ① 步不做，D2 跑出来的是一次性演示——测试绿了但检索的是假数据。

---

## 命令

```powershell
cd "D:\1\Documents\基于多 Agent 的尘肺病职业健康预防系统"
codex exec "$(Get-Content prompts\D2.prompt.txt -Raw)"
```

---

## 怎么判断 Codex 这次干得好不好

不看它说了什么，看这四件事：

1. `mvn -pl cp-knowledge test` 的真实输出里**有没有命中率数字**
2. 依赖树里**有没有** lucene / elasticsearch / spring-ai（应该没有）
3. `_sample.md` 里**有没有** 伪装成真实国标限值的数字（应该没有）
4. `git status` 里 cp-common 等模块**有没有**被动过（应该没有）

任一条不对，用 D1 文档 §5 的话术追问。

---

## 通用六段框架

背景 / 目标 / 契约 / 验收 / 禁令 / 报告 —— 详见 [D1-scaffold-codex.md §2](D1-scaffold-codex.md)。
缺任何一段，Codex 都会自由发挥；D2 及以后每个阶段都套这个结构写。
