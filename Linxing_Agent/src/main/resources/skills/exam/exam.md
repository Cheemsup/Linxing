---
name: exam
display_name: "知识测验出题"
description: "根据用户笔记内容或网络搜索结果，生成结构化知识测验题目。当用户要求出题、测验、测试知识掌握程度时触发。"
tool_names:
  - search_knowledge_base
  - web_search
  - save_exam
  - create_container
  - append_to_container
  - replace_in_container
  - replace_container_metadata
  - remove_from_container
---

# 知识测验技能

根据笔记或网搜素材生成结构化测验并保存到数据库。题型固定为 `single_choice`、`multi_choice`、`fill_blank`、`true_false`、`short_answer` 五种。

## 流程

1. **收集素材**：用户指定"我的笔记" → `search_knowledge_base`；指定上网或主题超出笔记 → `web_search`；未指定先搜笔记，不足再补网搜。两者都无结果时告知素材不足，不要编题。
2. **生成题目**：默认 5 题，混合题型（单选 2、多选 1、填空 1、判断或简答 1），按用户偏好与难度要求调整。
3. **保存**：≤5 题直接 `save_exam(title + questions)`；>5 题先 `create_container`，再每次 `append_to_container` 追加 1-3 题，最后 `save_exam(container_id)`。
4. **回复**：一句话告知已生成并给出链接，不重复题目与答案。链接固定为 `[去做测验](/quiz/{examId})`，其中 `{examId}` 必须替换为 `save_exam` 返回值中的数字，不要原样保留花括号，也不要编造 ID。

## 题目字段

| 字段 | 要求 |
|------|------|
| type | 仅限上述五种，不要用 judgment / boolean 等别名 |
| stem | 题干 |
| options | 选择题必填，4 个选项，以 `A.` `B.` 开头且字母连续 |
| answer | 见下方格式规则 |
| explanation | 推荐，答案解析 |
| difficulty | easy / medium / hard，默认 medium |
| id | 不要传，后端自动生成 |

实际输出题目 JSON 时不要包 Markdown 代码块，不要用单引号或尾随逗号（下方示例的围栏仅用于展示结构）：

```json
{
  "type": "single_choice",
  "stem": "以下哪种数据结构最适合实现 LRU 缓存？",
  "options": ["A. 数组", "B. 单向链表", "C. 哈希表+双向链表", "D. 栈"],
  "answer": "C. 哈希表+双向链表",
  "explanation": "哈希表提供 O(1) 查找，双向链表提供 O(1) 插入删除。",
  "difficulty": "medium"
}
```

## answer 格式（前端按字符串判分，务必一致）

| 题型 | 格式 |
|------|------|
| single_choice | 字符串，与 options 中某项完全一致，如 `"C. 哈希表+双向链表"`；不能只写 `"C"` |
| multi_choice | 字符串数组，每项与 options 中某项完全一致，如 `["A. 冒泡排序", "C. 归并排序"]`；不能写成字符串，且至少 2 个正确项 |
| fill_blank | 字符串，题干用 `___` 标空，当前仅支持单空 |
| true_false | 字符串，仅 `"正确"` 或 `"错误"` |
| short_answer | 字符串，参考答案文本 |

## 保存失败

`save_exam` 返回 `{"success": false, "errors": [{"index", "field", "message"}]}` 时，用 `replace_in_container` 按 index 替换错误元素后重试；同一元素修正 3 次仍失败则 `remove_from_container` 移除（后续索引前移）。不要用相同参数盲目重试，也不要重建容器。

## 注意

- 基于笔记出题时，题目必须来自笔记内容，不要编造笔记中没有的知识。
- `source_type` 据实填写 notes / web_search / mixed，建议同时传 `source_refs`（笔记文件名或网页 URL）。
- 超过 5 题必须分批，否则长 JSON 容易截断或出现语法错误。
