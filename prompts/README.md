# 提示词索引与使用顺序

| 文件 | 阶段 | 状态 | 说明 |
|---|---|---|---|
| [D1.prompt.txt](D1.prompt.txt) | D1 脚手架 | ✅ 已执行 | 纯提示词，直接喂 TraeAgent |
| [D1-scaffold-trae.md](D1-scaffold-trae.md) | D1 | ✅ | 用法说明 + 通用六段框架 + 翻车补救话术 |
| [D2.prompt.txt](D2.prompt.txt) | D2 检索模块 | ✅ 已执行 | 9 个测试全绿，正/负样本各 8 条 100% |
| [D3.prompt.txt](D3.prompt.txt) | D3 岗位风险分级 | ✅ 已执行 | 28 测试全绿（9 + 19），确定性内核 |
| [D4.prompt.txt](D4.prompt.txt) | D4 路由 + 槽位抽取 + 输出安全层 | ✅ 已执行 | 71 测试全绿（修了 Mockito 替身问题） |
| [D5.prompt.txt](D5.prompt.txt) | D5 HTTP 接口 + 会话 + 多轮补字段 | ✅ 已执行 | 89 测试全绿（修了 Mockito 环境问题） |
| [D6.prompt.txt](D6.prompt.txt) | D6 科普 + 症状自查 | ✅ 已执行 | 114 测试全绿，问卷与话术均外置 |
| [D7.prompt.txt](D7.prompt.txt) | D7 双模式静态前端 | ✅ 已执行 | 117 测试全绿；修了启动路径问题 |
| [D8.prompt.txt](D8.prompt.txt) | D8 培训考核 + 物料生成 | ✅ 已执行 | 150 测试全绿，5 个 Agent 全部落地 |
| [D9.prompt.txt](D9.prompt.txt) | D9 职业健康档案落库 | ✅ 已执行 | 166 测试全绿；修了建表语法与限值核实 |
| [D10.prompt.txt](D10.prompt.txt) | D10 评测体系 + 对抗用例 | ✅ 已执行 | 180 测试全绿；对抗集存在自测偏差 |
| [D11.prompt.txt](D11.prompt.txt) | D11 演示脚本 + 故障演练 + Q&A | ✅ 已执行 | 180 测试全绿；一键启动/双版脚本/兜底视频齐备 |
| [D12.prompt.txt](D12.prompt.txt) | D12 PPT 大纲 + 三张图 + 逐字稿 | ✅ 已执行 | 12 页、3 张 SVG、双版讲稿 |
| [D13.prompt.txt](D13.prompt.txt) | D13 PPTX 生成 + 一致性校验 + 封版 | ✅ 已执行 | 12 页 35pt，三处数字对齐 |
| [D14.prompt.txt](D14.prompt.txt) | D14 交付前质检（前端审查/联调/演示数据） | ✅ 已执行 | 质检结果和待验证项见最终质检表 |

---

## 执行顺序（D2）

**TraeAgent 不是第一步。** 顺序反过来会浪费一次生成：

```
① 人工：按 data/standards/README.md 录制 ≥15 条条款（1–2 小时）
        └─ 这一步 TraeAgent 做不了，它没有可信的国标原文
② 人工：起草 evals/qa.jsonl ≥10 条（含 4 条负样本）
③ TraeAgent：跑 D2.prompt.txt
④ 人工：看报告里的命中率表，把没命中的 query 改成更贴近工人说法
⑤ 人工：把 _sample.md 换成真实语料后重跑测试
```

第 ① 步不做，D2 跑出来的是一次性演示——测试绿了但检索的是假数据。

---

## 命令

```powershell
cd "D:\1\Documents\基于多 Agent 的尘肺病职业健康预防系统"
Get-Content prompts\D2.prompt.txt -Raw | Set-Clipboard   # 复制后粘进 TraeAgent 对话框
```

---

## 怎么判断 TraeAgent 这次干得好不好

不看它说了什么，看这四件事：

1. `mvn -pl cp-knowledge test` 的真实输出里**有没有命中率数字**
2. 依赖树里**有没有** lucene / elasticsearch / spring-ai（应该没有）
3. `_sample.md` 里**有没有** 伪装成真实国标限值的数字（应该没有）
4. `git status` 里 cp-common 等模块**有没有**被动过（应该没有）

任一条不对，用 D1 文档 §5 的话术追问。

---

## 通用六段框架

背景 / 目标 / 契约 / 验收 / 禁令 / 报告 —— 详见 [D1-scaffold-trae.md §2](D1-scaffold-trae.md)。
缺任何一段，TraeAgent 都会自由发挥；D2 及以后每个阶段都套这个结构写。
