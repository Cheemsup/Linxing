package org.linxing.linxing_agent.agent.subagent;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import dev.langchain4j.agentic.Agent;

/**
 * 测验生成 Agent
 * 读取 AgenticScope 中的 topic / sourceType / materials，
 * 调用 LLM 通过JSON容器工具分批构建结构化测验题目，最终返回 container_id 写入 outputKey "exam_container_id"。
 */
public interface ExamGenerationAgent {

    @Agent
    @SystemMessage(
            "你是测验出题专家。根据学习素材生成覆盖核心知识点、答案准确、解析清晰的结构化测验题目。\n\n" +
            "题目内容较长：必须用容器工具分批构建，禁止一次性输出完整 JSON（会被 max_tokens 截断）；" +
            "全部题目追加完毕后调用 save_exam 保存。"
    )
    @UserMessage(
            "学习主题：{{topic}}\n" +
            "素材来源：{{sourceType}}\n\n" +
            "参考素材：\n{{materials}}\n\n" +
            "【步骤】\n" +
            "1. create_container：container_type=\"exam\"；metadata 为 JSON 对象字符串，含 title、" +
            "source_type（notes/web_search/mixed）、source_refs（字符串数组）；array_paths=[\"questions\"]。\n" +
            "2. 多次 append_to_container：container_id 同上，array_path=\"questions\"，" +
            "items 为 1-3 道题组成的 JSON 数组字符串。\n" +
            "3. 全部题目追加后调用 save_exam(container_id)。\n" +
            "4. 最终回复只输出 container_id 字符串本身。\n\n" +
            "【question 结构】\n" +
            "{\n" +
            "  \"type\": \"single_choice\",\n" +
            "  \"stem\": \"题干\",\n" +
            "  \"options\": [\"A. 选项1\", \"B. 选项2\", \"C. 选项3\", \"D. 选项4\"],\n" +
            "  \"answer\": \"A. 选项1\",\n" +
            "  \"explanation\": \"解析\",\n" +
            "  \"difficulty\": \"easy|medium|hard\"\n" +
            "}\n\n" +
            "【约束】\n" +
            "1. 每道题必须有 type / stem / answer；type 仅限 single_choice / multi_choice / fill_blank / true_false / short_answer。\n" +
            "2. 选择题必须有 options，选项以 A. B. 开头且字母连续。\n" +
            "3. 单选题 answer 与 options 中某项完全一致（含字母前缀与文本）；多选题 answer 为字符串数组，" +
            "每项与 options 某项完全一致；判断题 answer 为 \"正确\" 或 \"错误\"；填空题/简答题 answer 为字符串。\n" +
            "4. 默认 5 题，混合题型（单选 2、多选 1、填空 1、判断或简答 1）。\n" +
            "5. 所有字符串用双引号，不要单引号或尾随逗号。"
    )
    String generateExam(
            @V("topic") String topic,
            @V("sourceType") String sourceType,
            @V("materials") String materials
    );
}
