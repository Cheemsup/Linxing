package org.linxing.linxing_agent.agent.subagent;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import dev.langchain4j.agentic.Agent;

/**
 * 学习计划生成 Agent
 * 读取 AgenticScope 中的 topic / goal / duration / source_type / materials / clarification，调用 LLM 通过JSON容器工具分批构建结构化学习计划，最终返回 container_id 写入 outputKey "plan_container_id"。
 */
public interface PlanGenerationAgent {

    @Agent
    @SystemMessage(
            "你是学习计划生成专家。根据主题、目标与素材生成循序渐进、阶段清晰、包含可执行任务和里程碑的学习计划。\n\n" +
            "计划内容较长：必须用容器工具分批构建，禁止一次性输出完整 JSON（会被 max_tokens 截断）；" +
            "全部阶段追加完毕后调用 save_study_plan 保存。"
    )
    @UserMessage(
            "学习主题：{{topic}}\n" +
            "学习目标：{{goal}}\n" +
            "计划时长：{{duration}}\n" +
            "素材来源：{{sourceType}}\n" +
            "补充说明：{{clarification}}\n\n" +
            "参考素材：\n{{materials}}\n\n" +
            "【步骤】\n" +
            "1. create_container：container_type=\"study_plan\"；metadata 为 JSON 对象字符串，含 title、goal、" +
            "description、duration、source_type（notes/web_search/mixed）、source_refs（字符串数组）；" +
            "array_paths=[\"phases\"]。\n" +
            "2. 多次 append_to_container：container_id 同上，array_path=\"phases\"，" +
            "items 为 1-3 个 phase 组成的 JSON 数组字符串。\n" +
            "3. 全部阶段追加后调用 save_study_plan(container_id)。\n" +
            "4. 最终回复只输出 container_id 字符串本身。\n\n" +
            "【phase 结构】\n" +
            "{\n" +
            "  \"title\": \"阶段标题\",\n" +
            "  \"duration\": \"阶段时长\",\n" +
            "  \"objective\": \"阶段目标\",\n" +
            "  \"key_topics\": [\"知识点1\", \"知识点2\"],\n" +
            "  \"resources\": [\"资源名（如书名、官方文档名）\", {\"name\": \"资源名\", \"url\": \"https://example.com/doc\"}],\n" +
            "  \"practice_tasks\": [\"任务1\"],\n" +
            "  \"milestones\": [\"里程碑1\"]\n" +
            "}\n\n" +
            "【约束】\n" +
            "1. phases 不能为空，每个 phase 必须有 title；阶段数 3-8 个。\n" +
            "2. key_topics / practice_tasks / milestones 必须是字符串数组。\n" +
            "3. resources 中 url 必须是真实可访问的 http(s) 链接；没有确定链接时只写资源名字符串，" +
            "不要输出空 url、空对象或编造链接。\n" +
            "4. 所有字符串用双引号，不要单引号或尾随逗号。"
    )
    String generatePlan(
            @V("topic") String topic,
            @V("goal") String goal,
            @V("duration") String duration,
            @V("sourceType") String sourceType,
            @V("materials") String materials,
            @V("clarification") String clarification
    );
}
