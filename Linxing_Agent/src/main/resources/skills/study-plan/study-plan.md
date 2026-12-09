---
name: study_plan
display_name: "学习计划制定"
description: "根据用户学习意向、知识库笔记或网络搜索结果，生成结构化分阶段学习计划，可选生成关联测验。当用户要求制定学习计划、规划学习路径、安排学习进度时触发。"
tool_names:
  - search_knowledge_base
  - web_search
  - start_study_plan_workflow
---

# 学习计划制定技能

用 `start_study_plan_workflow` 触发后端多 Agent 工作流：阶段一按需澄清并自主检索知识库/联网收集素材，阶段二生成计划、可选生成测验并自动持久化。主循环不需要预先搜索素材。

## 调用参数

| 参数 | 类型 | 必填 | 说明 |
|------|------|------|------|
| topic | string | 是 | 学习主题 |
| goal | string | 否 | 学习目标 |
| duration | string | 否 | 学习时长，如"3个月"；未指定时按主题复杂度推断，不必为此澄清 |
| materials | string | 否 | 已收集的素材摘要；留空时工作流内部自主搜索 |
| source_type | string | 否 | notes / web_search / mixed / none，默认 none |
| generate_exam | boolean | 否 | 是否同时生成测验，默认 false |
| needs_clarification | boolean | 否 | 关键信息缺失时设为 true |
| clarification_question | string | 否 | needs_clarification=true 时必填，一次问全所有缺失信息 |

信息充足时：

```json
{"topic": "Rust", "goal": "从零到能写项目", "duration": "3个月", "source_type": "web_search"}
```

信息不足时：

```json
{"topic": "机器学习", "needs_clarification": true, "clarification_question": "计划用多长时间？目标是面试、科研还是项目应用？"}
```

## 规则

- 只有主题、缺少目标或时长，且这些信息明显影响计划质量时才澄清。工作流只给一次澄清机会，超时后按现有信息生成初版。
- 用户提到"出题/测验/考考我"时传 `generate_exam=true`，否则 false。
- 仅当已有素材（如用户要求"先用我的笔记"）才传 `materials`，并据实填写 `source_type`。

## 结果处理

- `planSaved=true`：回复"已生成《标题》，共 N 个阶段。[查看计划](/study-plan/{planId})"，不要在回答中重复计划正文。
- `examSaved=true`：补充"已生成关联测验（N 题），[去做测验](/quiz/{examId})"。
- `clarificationTimedOut=true`：说明"未收到补充信息，已按现有信息生成初版"。
- `planSaved=false`：根据 `error` 说明失败原因。计划成功但 `examSaved=false` 时，说明测验生成失败、计划已保存。

## 站内链接

- 计划链接固定为 `/study-plan/{planId}`，测验链接固定为 `/quiz/{examId}`，只能使用这两种路径形态。
- 花括号是占位符：必须替换为工具结果中的 `planId` / `examId` 数字。不要原样输出 `{planId}`，也不要使用 `/study-plan?planId=`、`/exam?examId=` 等旧路径。
- 工具结果没有对应 ID 时不要编造链接，直接省略链接。

## 注意

- 不要手动生成计划 JSON，工作流的计划生成阶段负责构建与校验。
- 计划正文与测验题目都不在聊天中复述。
