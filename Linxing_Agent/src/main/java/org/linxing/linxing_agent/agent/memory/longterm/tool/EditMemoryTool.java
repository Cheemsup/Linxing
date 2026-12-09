package org.linxing.linxing_agent.agent.memory.longterm.tool;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.linxing.linxing_agent.agent.core.AgentContext;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryAccessException;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryFileWriter;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryWorkspace;
import org.linxing.linxing_agent.agent.memory.longterm.worker.CurrentTopicRegistry;
import org.linxing.linxing_agent.agent.tool.Tool;
import org.linxing.linxing_agent.agent.tool.ToolCallRequest;
import org.linxing.linxing_agent.agent.tool.ToolCallResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.stream.Collectors;

/**
 * 局部编辑/新建长期记忆 Markdown（str_replace 语义）。
 *
 * <p>替代已废弃的 {@code write_memory}：模型只需给出 {@code old_string}/{@code new_string}，
 * 不再回传整篇内容。{@code old_string} 缺省表示新建文件（目标必须不存在），
 * 因此本工具同时承担"创建"与"编辑"两种入口。
 *
 * <p>写路径走 {@link MemoryFileWriter#editIfUnchanged}：per-file 锁 + mtime/size CAS + 原子写；
 * 新建 {@code Learning/Current/} 下主题文件后触发超额归档检查（决策 4）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EditMemoryTool implements Tool {

    private static final String NAME = "edit_memory";
    private static final String BRIEF = "精确替换或新建长期记忆文件";
    private static final String DISPLAY_LABEL = "编辑长期记忆";
    private static final String WHEN_TO_USE = "需要修改已有记忆文件局部内容，或新建记忆文件时使用";
    private static final String DESCRIPTION = "对长期记忆 Markdown 做精确局部替换：把 old_string 匹配到的内容替换为 new_string，不整体重写文件。"
            + "修改已有文件前应先调用 read_memory，old_string 必须从返回内容原样复制"
            + "（不要包含返回末尾的 <!-- meta: mtime=..., size=... --> 注释），并尽量包含足够上下文以保证唯一匹配。"
            + "默认要求 old_string 唯一；出现多次时请补充上下文，或设置 replace_all=true。"
            + "会按需兼容 CRLF/LF 行尾差异。"
            + "新建文件时省略 old_string，把完整内容放入 new_string（目标文件必须不存在）。"
            + "编辑 Learning/Current/ 下非 _ 前缀主题文件时，服务端会自动刷新 frontmatter 的 updated_at，请勿手动修改该字段。"
            + "可回传 read_memory 的 baseline_mtime/baseline_size 做 CAS 冲突检测。";
    /** Current 主题目录前缀：新建此目录下文件后触发超额归档检查 */
    private static final String CURRENT_DIR = "Learning/Current/";
    /** 歧义提示最多列出的行号数，避免错误信息过长 */
    private static final int MAX_LINE_HINTS = 20;

    private final MemoryWorkspace memoryWorkspace;
    private final MemoryFileWriter memoryFileWriter;
    private final CurrentTopicRegistry currentTopicRegistry;
    private final ObjectMapper objectMapper;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public String brief() {
        return BRIEF;
    }

    @Override
    public String whenToUse() {
        return WHEN_TO_USE;
    }

    @Override
    public String displayLabel() {
        return DISPLAY_LABEL;
    }

    /**
     * 注册为主 Agent 工具：用户在对话中显式要求改长期记忆时由 Agent 调用。
     */
    @Override
    public boolean shouldRegisterToMainAgent() {
        return true;
    }

    @Override
    public JsonObjectSchema spec() {
        return JsonObjectSchema.builder()
                .addProperty("path",
                        JsonStringSchema.builder()
                                .description("Memory 文件相对路径，如 Agent.md、Learning/Current/Java.md")
                                .build())
                .addProperty("old_string",
                        JsonStringSchema.builder()
                                .description("要替换的原文片段，必须从 read_memory 结果原样复制（不含末尾 meta 注释），默认需在文件中唯一；"
                                        + "省略或传空串表示新建文件（目标必须不存在）")
                                .build())
                .addProperty("new_string",
                        JsonStringSchema.builder()
                                .description("替换后的新文本；新建时为全文；如需删除匹配内容请显式传入空字符串")
                                .build())
                .addProperty("replace_all",
                        JsonBooleanSchema.builder()
                                .description("可选，默认 false。true 时替换全部匹配；false 时匹配必须唯一")
                                .build())
                .addProperty("baseline_mtime",
                        JsonStringSchema.builder()
                                .description("可选但推荐：read_memory 返回的文件 mtime（毫秒），用于 CAS 冲突检测")
                                .build())
                .addProperty("baseline_size",
                        JsonStringSchema.builder()
                                .description("可选但推荐：read_memory 返回的文件 size（字节），用于 CAS 冲突检测")
                                .build())
                .required("path", "new_string")
                .build();
    }

    @Override
    public ToolCallResult execute(ToolCallRequest request, AgentContext context) {
        Integer userId = context.getUserId();
        EditArgs args;
        try {
            args = objectMapper.readValue(request.getArguments(), EditArgs.class);
        } catch (Exception e) {
            return ToolCallResult.failure(request.getToolCallId(), NAME, "参数解析失败: " + e.getMessage());
        }
        if (args.getPath() == null || args.getPath().isBlank()) {
            return ToolCallResult.failure(request.getToolCallId(), NAME, "path 不能为空");
        }
        if (args.getNewString() == null) {
            // 显式空串表示删除匹配内容；null 多半是漏传，宁可报错也不静默清空
            return ToolCallResult.failure(request.getToolCallId(), NAME,
                    "new_string 不能为空（如需删除匹配内容，请显式传入空字符串）");
        }
        // 基线必须成对提供：只给一半说明模型状态不一致，直接拒绝比静默降级更安全
        boolean hasMtime = args.getBaselineMtime() != null;
        boolean hasSize = args.getBaselineSize() != null;
        if (hasMtime != hasSize) {
            return ToolCallResult.failure(request.getToolCallId(), NAME,
                    "baseline_mtime 与 baseline_size 必须同时提供，或同时省略");
        }
        MemoryFileWriter.FileBaseline baseline = hasMtime
                ? new MemoryFileWriter.FileBaseline(args.getBaselineMtime(), args.getBaselineSize())
                : null;
        String oldString = args.getOldString() == null ? "" : args.getOldString();
        boolean replaceAll = Boolean.TRUE.equals(args.getReplaceAll());
        boolean create = oldString.isEmpty();
        try {
            memoryWorkspace.initUserWorkspaceIfAbsent(userId);
            MemoryFileWriter.EditResult result = memoryFileWriter.editIfUnchanged(
                    userId, args.getPath(), oldString, args.getNewString(), replaceAll, baseline);
            // 新建 Learning/Current/ 下主题文件后，检查是否超出 3 个主题上限
            if (create && result instanceof MemoryFileWriter.EditResult.Success
                    && args.getPath().startsWith(CURRENT_DIR)) {
                currentTopicRegistry.checkAndEvictIfOverQuota(userId);
            }
            return mapResult(request, args.getPath(), result);
        } catch (MemoryAccessException e) {
            log.warn("[EditMemoryTool] 编辑记忆失败 userId={} path={}: {}", userId, args.getPath(), e.getMessage());
            return ToolCallResult.failure(request.getToolCallId(), NAME, "编辑长期记忆失败: " + e.getMessage());
        }
    }

    /**
     * 把编辑结果映射为面向 LLM 的中文提示。
     * <p>成功时回传写后基线，模型可在同一轮继续编辑而无需重新 read_memory。
     */
    private ToolCallResult mapResult(ToolCallRequest request, String path,
                                     MemoryFileWriter.EditResult result) {
        String callId = request.getToolCallId();
        if (result instanceof MemoryFileWriter.EditResult.Success s) {
            StringBuilder sb = new StringBuilder();
            if (s.created()) {
                sb.append("已创建：").append(path);
            } else {
                sb.append("已编辑：").append(path)
                        .append("；替换 ").append(s.replacements()).append(" 处");
                if (s.replacements() > 1) {
                    sb.append("（replace_all=true，首个匹配在第 ").append(s.firstLine()).append(" 行）");
                } else {
                    sb.append("（第 ").append(s.firstLine()).append(" 行）");
                }
            }
            if (s.updatedAtRefreshed()) {
                sb.append("；updated_at 已刷新为 ").append(s.updatedAtValue());
            }
            if (s.lineEndingNormalized()) {
                sb.append("；已兼容 CRLF/LF 行尾差异");
            }
            sb.append("。新基线：baseline_mtime=").append(s.newBaseline().lastModifiedMillis())
                    .append(", baseline_size=").append(s.newBaseline().size());
            return ToolCallResult.success(callId, NAME, sb.toString());
        }
        if (result instanceof MemoryFileWriter.EditResult.NoChange nc) {
            // 视为成功：模型重复提交同一替换时不应触发重试循环
            return ToolCallResult.success(callId, NAME,
                    "未做修改：old_string 与 new_string 相同；文件保持原样。新基线：baseline_mtime="
                            + nc.currentBaseline().lastModifiedMillis()
                            + ", baseline_size=" + nc.currentBaseline().size());
        }
        if (result instanceof MemoryFileWriter.EditResult.NoMatch nm) {
            String hint = nm.lineEndingFallbackTried() ? "（已尝试兼容 CRLF/LF 行尾差异。）" : "";
            return ToolCallResult.failure(callId, NAME,
                    "未找到 old_string，文件未修改。请先 read_memory 获取最新内容，并原样复制目标片段"
                            + "（不要包含返回末尾的 <!-- meta: ... --> 注释）。" + hint);
        }
        if (result instanceof MemoryFileWriter.EditResult.Ambiguous am) {
            int shown = Math.min(MAX_LINE_HINTS, am.lineNumbers().size());
            String lines = am.lineNumbers().stream()
                    .limit(shown)
                    .map(String::valueOf)
                    .collect(Collectors.joining("、"));
            String suffix = am.occurrences() > shown ? " 等" : "";
            return ToolCallResult.failure(callId, NAME,
                    "old_string 在文件中出现 " + am.occurrences() + " 次（第 " + lines + suffix
                            + " 行），请提供更长上下文使其唯一，或设置 replace_all=true。文件未修改。");
        }
        if (result instanceof MemoryFileWriter.EditResult.Conflict) {
            return ToolCallResult.failure(callId, NAME,
                    "编辑放弃：文件在读取后被改动（CAS 冲突，用户优先）。请重新 read_memory 后再编辑。");
        }
        if (result instanceof MemoryFileWriter.EditResult.FileMissing) {
            return ToolCallResult.failure(callId, NAME,
                    "文件不存在：" + path + "。新建文件请省略 old_string，并把完整内容放入 new_string。");
        }
        if (result instanceof MemoryFileWriter.EditResult.FileExists) {
            return ToolCallResult.failure(callId, NAME,
                    "文件已存在：" + path + "。修改已有文件必须提供 old_string；新建请换一个不存在的文件名。");
        }
        if (result instanceof MemoryFileWriter.EditResult.NotAFile) {
            return ToolCallResult.failure(callId, NAME, "目标不是普通文件：" + path);
        }
        if (result instanceof MemoryFileWriter.EditResult.Skipped skipped) {
            return ToolCallResult.failure(callId, NAME, "编辑跳过：" + skipped.reason());
        }
        return ToolCallResult.failure(callId, NAME, "未知编辑结果");
    }

    /**
     * edit_memory 工具参数。
     * <p>{@code @JsonProperty} 显式绑定 spec 的 snake_case 键名（Jackson 默认按字段名 camelCase 匹配，
     * 只加 {@code @JsonAlias} 无法识别 {@code new_string}）；{@code @JsonAlias} 再兼容模型常见的驼峰漂移；
     * {@code ignoreUnknown} 避免模型多传无关键导致整次调用失败。
     */
    @lombok.Data
    @lombok.NoArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class EditArgs {
        @JsonProperty("path")
        @JsonAlias({"name"})
        private String path;
        @JsonProperty("old_string")
        @JsonAlias({"oldString", "old"})
        private String oldString;
        @JsonProperty("new_string")
        @JsonAlias({"newString", "new", "replacement", "content"})
        private String newString;
        @JsonProperty("replace_all")
        @JsonAlias({"replaceAll"})
        private Boolean replaceAll;
        @JsonProperty("baseline_mtime")
        @JsonAlias({"mtime"})
        private Long baselineMtime;
        @JsonProperty("baseline_size")
        @JsonAlias({"size"})
        private Long baselineSize;
    }
}
