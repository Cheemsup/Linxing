package org.linxing.linxing_agent.agent.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.linxing.linxing_agent.agent.core.AgentStepTypes;
import org.linxing.linxing_agent.agent.vo.AgentStepVO;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AnswerLinkNormalizer 的单元测试：回答中的计划/测验链接以 tool_result 真实 ID 为准规范化。
 */
class AnswerLinkNormalizerTest {

    private AgentStepVO toolResult(String toolName, String content) {
        Map<String, Object> stepData = new LinkedHashMap<>();
        stepData.put(AgentStepTypes.KEY_TOOL_NAME, toolName);
        return AgentStepVO.builder()
                .stepType(AgentStepTypes.TOOL_RESULT)
                .content(content)
                .stepData(stepData)
                .agentId("main")
                .build();
    }

    private List<AgentStepVO> workflowSteps(Integer planId, Integer examId) {
        StringBuilder content = new StringBuilder("{\"planSaved\":true,\"examSaved\":")
                .append(examId != null).append(",\"examTriggered\":").append(examId != null);
        if (planId != null) {
            content.append(",\"planId\":").append(planId);
        }
        if (examId != null) {
            content.append(",\"examId\":").append(examId);
        }
        content.append('}');
        return List.of(toolResult("start_study_plan_workflow", content.toString()));
    }

    @Test
    @DisplayName("旧 query 式计划链接改写为参数式并能跳转")
    void rewritesLegacyPlanLink() {
        String answer = "已生成《Rust 学习计划》，共 3 个阶段。[查看计划](/study-plan?planId=12)";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(12, null));

        assertTrue(normalized.contains("[查看计划](/study-plan/12)"), normalized);
        assertFalse(normalized.contains("?planId="), normalized);
    }

    @Test
    @DisplayName("完整 URL 形态的计划链接同样归一为站内路径")
    void rewritesAbsoluteUrl() {
        String answer = "已完成。[查看计划](http://localhost:8080/study-plan?planId=7#phase-2)";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(7, null));

        assertTrue(normalized.contains("[查看计划](/study-plan/7)"), normalized);
    }

    @Test
    @DisplayName("未替换的 {planId} 占位符按真实 ID 修正")
    void replacesPlaceholderWithRealId() {
        String answer = "已生成。[查看计划](/study-plan?planId={planId})";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(31, null));

        assertTrue(normalized.contains("[查看计划](/study-plan/31)"), normalized);
    }

    @Test
    @DisplayName("LLM 写错 ID 时以工具结果为唯一可信来源")
    void overridesWrongId() {
        String answer = "已生成。[查看计划](/study-plan/3)";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(45, null));

        assertTrue(normalized.contains("[查看计划](/study-plan/45)"), normalized);
    }

    @Test
    @DisplayName("回答缺少链接时在末尾补齐规范链接（计划 + 测验）")
    void appendsMissingLinks() {
        String answer = "已生成学习计划和关联测验。";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(9, 88));

        assertTrue(normalized.startsWith(answer), normalized);
        assertTrue(normalized.contains("[查看学习计划](/study-plan/9)"), normalized);
        assertTrue(normalized.contains("[去做测验](/quiz/88)"), normalized);
    }

    @Test
    @DisplayName("旧 /exam?examId= 链接改写为 /quiz/{id}")
    void rewritesLegacyExamLink() {
        String answer = "已生成关联测验（5 题），[去测验](/exam?examId=66)。";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(1, 66));

        assertTrue(normalized.contains("[去测验](/quiz/66)"), normalized);
        // 每个类型只保留一条链接（不再重复补齐）
        assertEquals(1, countOccurrences(normalized, "/quiz/66"), normalized);
    }

    @Test
    @DisplayName("外链与其他内容保持原样")
    void keepsExternalLinks() {
        String answer = "参考 [Rust 文档](https://doc.rust-lang.org/book/)，另见 [Exam Tips](https://example.com/exam-tips)。";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(2, 3));

        assertTrue(normalized.contains("[Rust 文档](https://doc.rust-lang.org/book/)"), normalized);
        assertTrue(normalized.contains("[Exam Tips](https://example.com/exam-tips)"), normalized);
    }

    @Test
    @DisplayName("带 markdown 标题后缀的链接同样归一")
    void rewritesLinkWithTitle() {
        String answer = "已生成。[查看计划](/study-plan?planId=12 \"阶段安排\")";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(12, null));

        assertTrue(normalized.contains("[查看计划](/study-plan/12)"), normalized);
    }

    @Test
    @DisplayName("图片语法 ![alt](src) 不被当作站内链接改写")
    void keepsImageSyntax() {
        String answer = "图示 ![阶段图](/study-plan/12.png)";
        String normalized = AnswerLinkNormalizer.normalize(answer, workflowSteps(12, null));

        assertTrue(normalized.contains("![阶段图](/study-plan/12.png)"), normalized);
    }

    @Test
    @DisplayName("工具层登记 ID 优先于步骤解析，且步骤缺失时仍能补链接")
    void contextIdsTakePrecedence() {
        org.linxing.linxing_agent.agent.core.AgentContext context =
                new org.linxing.linxing_agent.agent.core.AgentContext(1, 2, null, "生成计划");
        AnswerLinkNormalizer.rememberPlanId(context, 77);
        AnswerLinkNormalizer.rememberExamId(context, 88);

        String normalized = AnswerLinkNormalizer.normalize("计划与测验已生成。", List.of(), context);

        assertTrue(normalized.contains("[查看学习计划](/study-plan/77)"), normalized);
        assertTrue(normalized.contains("[去做测验](/quiz/88)"), normalized);
    }

    @Test
    @DisplayName("本轮没有保存结果时不改动回答")
    void noSavedIdsKeepsAnswer() {
        String answer = "计划已生成。[查看计划](/study-plan?planId=5)";
        String normalized = AnswerLinkNormalizer.normalize(answer, List.of());

        assertEquals(answer, normalized);
    }

    private int countOccurrences(String text, String token) {
        int count = 0;
        int from = 0;
        while ((from = text.indexOf(token, from)) >= 0) {
            count++;
            from += token.length();
        }
        return count;
    }
}
