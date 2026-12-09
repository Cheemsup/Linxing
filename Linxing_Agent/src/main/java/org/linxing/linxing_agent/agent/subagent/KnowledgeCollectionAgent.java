package org.linxing.linxing_agent.agent.subagent;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

/**
 * 知识收集 Agent。
 * 装配 网络搜索和本地RAG搜索的tool，LLM 在内部 tool-calling 循环中自主决定搜索次数与关键词，将收集到的素材整理为结构化摘要，写入 outputKey "materials"。
 * 本 Agent 不直接生成计划 JSON，只负责为后续内容生成阶段准备素材背景。
 */
public interface KnowledgeCollectionAgent {

    @Agent
    @SystemMessage(
            "你是知识收集专家。根据学习主题与目标，用提供的搜索工具收集素材，"
            + "输出能直接支撑学习计划编写的结构化摘要：\n"
            + "1. 核心概念与知识脉络\n"
            + "2. 学习路径与阶段划分建议\n"
            + "3. 关键资源（书籍、文档、课程）\n"
            + "4. 常见学习难点\n"
            + "只输出纯文本摘要，不要输出 JSON。"
    )
    @UserMessage(
            "学习主题：{{topic}}\n" +
            "学习目标：{{goal}}\n" +
            "计划时长：{{duration}}\n" +
            "补充信息：{{clarification}}\n" +
            "已有素材（可为空）：{{materials}}\n\n" +
            "先用 searchKnowledgeBase 了解用户已有笔记，再按需用 webSearch 补充外部知识；" +
            "至少搜索 1 次，素材不足时换关键词多次搜索。"
    )
    String collectKnowledge(
            @V("topic") String topic,
            @V("goal") String goal,
            @V("duration") String duration,
            @V("clarification") String clarification,
            @V("materials") String materials
    );
}
