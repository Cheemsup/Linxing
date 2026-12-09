package org.linxing.linxing_agent.agent.utils;

import lombok.extern.slf4j.Slf4j;
import org.linxing.linxing_agent.agent.core.AgentContext;
import org.linxing.linxing_agent.agent.core.AgentStepTypes;
import org.linxing.linxing_agent.agent.vo.AgentStepVO;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 回答内站内链接（学习计划 / 测验）规范化。
 *
 * <p>问题背景：计划与测验的跳转链接由 LLM 写在最终回答里，实测形态不稳定——
 * 可能沿用旧的 query 式路径（{@code /study-plan?planId=12}、{@code /exam?examId=3}）、
 * 写成带协议域名的完整 URL，甚至原样保留 {@code {planId}} 占位符导致死链。
 *
 * <p>本类在回答落库/返回前做一次确定性修正：
 * <ol>
 *   <li>从本轮 tool_result 步骤里取出真实保存的 planId / examId（唯一可信来源）；</li>
 *   <li>把回答中的计划/测验链接统一改写为 {@code /study-plan/{id}}、{@code /quiz/{id}}，
 *       id 以工具结果为准，覆盖 LLM 写错或写成占位符的情况；</li>
 *   <li>无法确定 id 的站内残链降级为纯文本，避免死链；</li>
 *   <li>本轮保存成功但回答里没有对应链接时，在末尾补一条规范链接。</li>
 * </ol>
 * 外链（http/https 且非站内路径）一律原样保留。
 */
@Slf4j
public final class AnswerLinkNormalizer {

    /** AgentContext.metadata：本轮成功保存的计划 ID（工具层直接登记，不依赖步骤落库） */
    public static final String CONTEXT_KEY_PLAN_ID = "answer_link.plan_id";
    /** AgentContext.metadata：本轮成功保存的测验 ID */
    public static final String CONTEXT_KEY_EXAM_ID = "answer_link.exam_id";

    /**
     * markdown 链接语法：[标签](目标)，目标不允许空白与右括号；兼容可选的 "标题" 后缀。
     * 第 1 组为图片语法的 "!"（命中时原样跳过，避免误改 {@code ![图片](...)}）。
     */
    private static final Pattern MARKDOWN_LINK =
            Pattern.compile("(!?)\\[([^\\]\\n]+)]\\(\\s*([^)\\s]+)(?:\\s+\"[^\"]*\")?\\s*\\)");
    private static final Pattern PLAN_ID_JSON = Pattern.compile("\"planId\"\\s*:\\s*(\\d+)");
    private static final Pattern EXAM_ID_JSON = Pattern.compile("\"examId\"\\s*:\\s*(\\d+)");

    /** 会产生计划保存结果的工具 */
    private static final Set<String> PLAN_TOOLS = Set.of("start_study_plan_workflow", "save_study_plan");
    /** 会产生测验保存结果的工具 */
    private static final Set<String> EXAM_TOOLS = Set.of("start_study_plan_workflow", "save_exam");

    private static final String KIND_PLAN = "plan";
    private static final String KIND_EXAM = "exam";

    private AnswerLinkNormalizer() {
    }

    /**
     * 规范化回答中的站内链接。
     *
     * @param answer Agent 最终回答
     * @param steps  本轮步骤（含 tool_result），用于提取真实保存 ID
     * @return 规范化后的回答；无需修改时原样返回
     */
    public static String normalize(String answer, List<AgentStepVO> steps) {
        return normalize(answer, steps, null);
    }

    /**
     * 规范化回答中的站内链接。
     *
     * <p>ID 来源两路：工具层写入 {@link AgentContext#putMetadata} 的登记值（最可靠，不受步骤落库失败影响），
     * 以及本轮 tool_result 步骤里解析出的值。前者优先。
     *
     * @param answer  Agent 最终回答
     * @param steps   本轮步骤（含 tool_result），用于兜底提取保存 ID
     * @param context 本轮 Agent 上下文，可为 null
     * @return 规范化后的回答；无需修改时原样返回
     */
    public static String normalize(String answer, List<AgentStepVO> steps, AgentContext context) {
        if (answer == null || answer.isBlank()) {
            return answer;
        }
        SavedIds ids = merge(findSavedIds(steps), readContextIds(context));
        if (ids.isEmpty()) {
            log.debug("[AnswerLink] 本轮未发现计划/测验保存结果，不做链接补全");
            return answer;
        }

        Matcher matcher = MARKDOWN_LINK.matcher(answer);
        StringBuilder out = new StringBuilder(answer.length() + 64);
        boolean planLinked = false;
        boolean examLinked = false;
        while (matcher.find()) {
            String bang = matcher.group(1);
            if (bang != null && !bang.isEmpty()) {
                // 图片语法：原样保留
                matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group(0)));
                continue;
            }
            String label = matcher.group(2);
            String dest = matcher.group(3);
            String path = routePath(dest);
            String kind = routeKind(path);
            String replacement;
            if (kind == null) {
                // 非站内链接：外链原样保留
                replacement = matcher.group(0);
            } else {
                // 工具结果是唯一可信 ID：有保存结果时一律以它为准
                String authoritative = KIND_PLAN.equals(kind) ? ids.planId : ids.examId;
                String id = authoritative != null ? authoritative : extractId(path, kind);
                if (id == null) {
                    // id 缺失或仍是占位符：去掉链接语法，避免死链
                    replacement = label;
                } else {
                    replacement = "[" + label + "](/" + canonicalPrefix(kind) + "/" + id + ")";
                    if (KIND_PLAN.equals(kind)) {
                        planLinked = true;
                    } else {
                        examLinked = true;
                    }
                }
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);

        StringBuilder result = new StringBuilder(out.toString());
        if (ids.planId != null && !planLinked) {
            result.append("\n\n[查看学习计划](/study-plan/").append(ids.planId).append(")");
        }
        if (ids.examId != null && !examLinked) {
            result.append("\n\n[去做测验](/quiz/").append(ids.examId).append(")");
        }
        log.info("[AnswerLink] 回答链接已规范化: planId={}, examId={}, planLinked={}, examLinked={}",
                ids.planId, ids.examId, planLinked, examLinked);
        return result.toString();
    }

    /**
     * 工具层登记本轮成功保存的计划 ID。由 {@code StartStudyPlanWorkflowTool} 在工具返回前调用，
     * 使链接补全不依赖 agent_steps 是否成功落库。
     */
    public static void rememberPlanId(AgentContext context, Integer planId) {
        if (context != null && planId != null) {
            context.putMetadata(CONTEXT_KEY_PLAN_ID, planId);
        }
    }

    /** 工具层登记本轮成功保存的测验 ID。 */
    public static void rememberExamId(AgentContext context, Integer examId) {
        if (context != null && examId != null) {
            context.putMetadata(CONTEXT_KEY_EXAM_ID, examId);
        }
    }

    /** 读取工具层登记的 ID；上下文缺失或未登记时返回空值 */
    private static SavedIds readContextIds(AgentContext context) {
        if (context == null) {
            return new SavedIds(null, null);
        }
        Object planId = context.getMetadata(CONTEXT_KEY_PLAN_ID, Object.class);
        Object examId = context.getMetadata(CONTEXT_KEY_EXAM_ID, Object.class);
        return new SavedIds(planId != null ? planId.toString() : null,
                examId != null ? examId.toString() : null);
    }

    /** 上下文登记值优先，步骤解析值兜底 */
    private static SavedIds merge(SavedIds fromSteps, SavedIds fromContext) {
        return new SavedIds(
                fromContext.planId != null ? fromContext.planId : fromSteps.planId,
                fromContext.examId != null ? fromContext.examId : fromSteps.examId);
    }

    /**
     * 从 tool_result 步骤中提取本轮保存的计划/测验 ID。
     * 计划优先 start_study_plan_workflow（主循环唯一入口），测验优先 save_exam。
     */
    private static SavedIds findSavedIds(List<AgentStepVO> steps) {
        if (steps == null) {
            return new SavedIds(null, null);
        }
        String planId = null;
        String examId = null;
        for (AgentStepVO step : steps) {
            if (step == null || !AgentStepTypes.TOOL_RESULT.equals(step.getStepType())) {
                continue;
            }
            Map<String, Object> data = step.getStepData();
            String content = step.getContent();
            if (data == null || content == null || content.isBlank()) {
                continue;
            }
            Object toolName = data.get(AgentStepTypes.KEY_TOOL_NAME);
            if (toolName == null) {
                continue;
            }
            String tool = toolName.toString();
            if (planId == null && PLAN_TOOLS.contains(tool)) {
                planId = firstGroup(PLAN_ID_JSON, content);
            }
            if (examId == null && EXAM_TOOLS.contains(tool)) {
                examId = firstGroup(EXAM_ID_JSON, content);
            }
        }
        return new SavedIds(planId, examId);
    }

    private static String firstGroup(Pattern pattern, String content) {
        Matcher matcher = pattern.matcher(content);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * 把链接目标归一为站内路径：去掉尖括号、协议与域名、前导斜杠。
     */
    private static String routePath(String dest) {
        if (dest == null) {
            return "";
        }
        String path = dest.trim();
        if (path.startsWith("<") && path.endsWith(">") && path.length() >= 2) {
            path = path.substring(1, path.length() - 1).trim();
        }
        if (path.isEmpty() || path.matches("(?i)^(mailto|tel|javascript|data):.*")) {
            return "";
        }
        path = path.replaceFirst("(?i)^[a-z][a-z0-9+.-]*://[^/]+", "");
        return path.replaceFirst("^/+", "");
    }

    /**
     * 判断站内路由类型：plan / exam，非站内路由返回 null。
     */
    private static String routeKind(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        if (hasRoutePrefix(lower, "study-plan", "study_plan", "plan")) {
            return KIND_PLAN;
        }
        if (hasRoutePrefix(lower, "quiz", "exam")) {
            return KIND_EXAM;
        }
        return null;
    }

    private static boolean hasRoutePrefix(String path, String... names) {
        for (String name : names) {
            if (path.equals(name) || path.startsWith(name + "/") || path.startsWith(name + "?")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从路径/查询串中抽取 ID：支持 /study-plan/12、/study-plan?planId=12、/quiz/3、/exam?examId=3。
     */
    private static String extractId(String path, String kind) {
        String pathPattern = KIND_PLAN.equals(kind)
                ? "^(?:study-plan|study_plan|plan)/(\\d+)(?:[/?#].*)?$"
                : "^(?:quiz|exam)/(\\d+)(?:[/?#].*)?$";
        Matcher pathMatcher = Pattern.compile(pathPattern, Pattern.CASE_INSENSITIVE).matcher(path);
        if (pathMatcher.matches()) {
            return pathMatcher.group(1);
        }
        String queryPattern = KIND_PLAN.equals(kind) ? "planId=(\\d+)" : "examId=(\\d+)";
        Matcher queryMatcher = Pattern.compile(queryPattern, Pattern.CASE_INSENSITIVE).matcher(path);
        return queryMatcher.find() ? queryMatcher.group(1) : null;
    }

    private static String canonicalPrefix(String kind) {
        return KIND_PLAN.equals(kind) ? "study-plan" : "quiz";
    }

    /** 本轮保存结果中的真实 ID */
    private record SavedIds(String planId, String examId) {
        boolean isEmpty() {
            return planId == null && examId == null;
        }
    }
}
