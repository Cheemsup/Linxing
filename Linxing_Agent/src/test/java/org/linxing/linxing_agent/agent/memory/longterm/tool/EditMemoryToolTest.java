package org.linxing.linxing_agent.agent.memory.longterm.tool;

import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.linxing.linxing_agent.agent.core.AgentContext;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryFileWriter;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryTemplates;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryWorkspace;
import org.linxing.linxing_agent.agent.memory.longterm.workspace.MemoryWorkspaceProperties;
import org.linxing.linxing_agent.agent.memory.longterm.worker.CurrentTopicRegistry;
import org.linxing.linxing_agent.agent.tool.ToolCallRequest;
import org.linxing.linxing_agent.agent.tool.ToolCallResult;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EditMemoryTool} 参数校验、结果映射与创建分支单测。
 *
 * <p>不启动 Spring：手工装配 Workspace/Writer，Mockito mock {@link AgentContext} 与
 * {@link CurrentTopicRegistry}；模板由真实 classpath 资源加载。
 */
@DisplayName("EditMemoryTool：匹配替换、创建与错误提示")
class EditMemoryToolTest {

    private static final Integer USER_ID = 9993;
    private static final String TOOL_CALL_ID = "call_edit";

    @TempDir
    Path tempDir;

    private MemoryWorkspace workspace;
    private CurrentTopicRegistry currentTopicRegistry;
    private EditMemoryTool tool;

    @BeforeEach
    void setUp() {
        MemoryWorkspaceProperties props = new MemoryWorkspaceProperties();
        props.setRootDir(tempDir.toString());
        MemoryTemplates templates = new MemoryTemplates();
        templates.load();
        workspace = new MemoryWorkspace(props, templates);
        workspace.initUserWorkspaceIfAbsent(USER_ID);
        currentTopicRegistry = mock(CurrentTopicRegistry.class);
        tool = new EditMemoryTool(workspace, new MemoryFileWriter(workspace),
                currentTopicRegistry, new ObjectMapper());
    }

    private void seed(String relativePath, String content) throws IOException {
        Path target = workspace.resolve(USER_ID, relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }

    private String read(String relativePath) throws IOException {
        return Files.readString(workspace.resolve(USER_ID, relativePath));
    }

    private ToolCallResult run(String arguments) {
        AgentContext ctx = mock(AgentContext.class);
        when(ctx.getUserId()).thenReturn(USER_ID);
        ToolCallRequest req = ToolCallRequest.builder()
                .toolCallId(TOOL_CALL_ID)
                .toolName("edit_memory")
                .arguments(arguments)
                .build();
        return tool.execute(req, ctx);
    }

    @Test
    @DisplayName("规范参数：唯一替换成功并回传新基线")
    void shouldEditWithCanonicalArgs() throws IOException {
        seed("Agent.md", "# Agent\n\nold\n");

        ToolCallResult result = run("{\"path\":\"Agent.md\",\"old_string\":\"old\",\"new_string\":\"new\"}");

        assertTrue(result.isSuccess(), "应成功，实际: " + result.getError());
        assertTrue(result.getResult().contains("已编辑：Agent.md"));
        assertTrue(result.getResult().contains("替换 1 处"));
        assertTrue(result.getResult().contains("baseline_mtime="));
        assertTrue(result.getResult().contains("baseline_size="));
        assertEquals("# Agent\n\nnew\n", read("Agent.md"));
    }

    @Test
    @DisplayName("别名键：name/oldString/newString/replaceAll/mtime/size 全部生效")
    void shouldAcceptAliasKeys() throws IOException {
        seed("Agent.md", "dup\ndup\n");
        String mtime = String.valueOf(Files.getLastModifiedTime(workspace.resolve(USER_ID, "Agent.md")).toMillis());
        String size = String.valueOf(Files.size(workspace.resolve(USER_ID, "Agent.md")));

        ToolCallResult result = run("{\"name\":\"Agent.md\",\"oldString\":\"dup\",\"newString\":\"X\","
                + "\"replaceAll\":true,\"mtime\":" + mtime + ",\"size\":" + size + "}");

        assertTrue(result.isSuccess(), "应成功，实际: " + result.getError());
        assertTrue(result.getResult().contains("替换 2 处"));
        assertEquals("X\nX\n", read("Agent.md"));
    }

    @Test
    @DisplayName("新建：省略 old_string 时写全文并触发主题超额检查")
    void shouldCreateAndCheckTopicQuota() throws IOException {
        ToolCallResult result = run("{\"path\":\"Learning/Current/Java.md\",\"new_string\":\"# Java\\n\"}");

        assertTrue(result.isSuccess(), "应成功，实际: " + result.getError());
        assertTrue(result.getResult().contains("已创建：Learning/Current/Java.md"));
        assertEquals("# Java\n", read("Learning/Current/Java.md"));
        verify(currentTopicRegistry).checkAndEvictIfOverQuota(USER_ID);
    }

    @Test
    @DisplayName("新建但文件已存在：失败并提示提供 old_string")
    void shouldFailWhenCreatingExistingFile() throws IOException {
        seed("Agent.md", "# Agent\n");

        ToolCallResult result = run("{\"path\":\"Agent.md\",\"new_string\":\"x\"}");

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("文件已存在"));
        assertEquals("# Agent\n", read("Agent.md"));
    }

    @Test
    @DisplayName("编辑目标不存在：失败并提示新建方式")
    void shouldFailWhenEditingMissingFile() {
        ToolCallResult result = run("{\"path\":\"Learning/Current/Nope.md\",\"old_string\":\"a\",\"new_string\":\"b\"}");

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("文件不存在"));
        assertTrue(result.getError().contains("省略 old_string"));
    }

    @Test
    @DisplayName("path 为空 / new_string 缺失 / baseline 只传一半：参数校验失败")
    void shouldValidateArguments() {
        ToolCallResult noPath = run("{\"new_string\":\"x\"}");
        assertEquals("path 不能为空", noPath.getError());

        ToolCallResult noNew = run("{\"path\":\"Agent.md\",\"old_string\":\"a\"}");
        assertTrue(noNew.getError().contains("new_string 不能为空"));

        ToolCallResult halfBaseline = run("{\"path\":\"Agent.md\",\"old_string\":\"a\",\"new_string\":\"b\","
                + "\"baseline_mtime\":1}");
        assertEquals("baseline_mtime 与 baseline_size 必须同时提供，或同时省略", halfBaseline.getError());
    }

    @Test
    @DisplayName("非法 JSON：返回参数解析失败")
    void shouldFailOnInvalidJson() {
        ToolCallResult result = run("not a json");
        assertFalse(result.isSuccess());
        assertTrue(result.getError().startsWith("参数解析失败"));
    }

    @Test
    @DisplayName("无匹配：失败并提示重新读取")
    void shouldFailOnNoMatch() throws IOException {
        seed("Agent.md", "abc\n");

        ToolCallResult result = run("{\"path\":\"Agent.md\",\"old_string\":\"zzz\",\"new_string\":\"x\"}");

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("未找到 old_string"));
        assertTrue(result.getError().contains("文件未修改"));
        assertEquals("abc\n", read("Agent.md"));
    }

    @Test
    @DisplayName("歧义：失败并给出行号")
    void shouldFailOnAmbiguous() throws IOException {
        seed("Agent.md", "dup\nx\ndup\n");

        ToolCallResult result = run("{\"path\":\"Agent.md\",\"old_string\":\"dup\",\"new_string\":\"X\"}");

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("出现 2 次"));
        assertTrue(result.getError().contains("第 1、3 行"));
        assertEquals("dup\nx\ndup\n", read("Agent.md"));
    }

    @Test
    @DisplayName("CAS 冲突：失败并提示重新读取")
    void shouldFailOnCasConflict() throws IOException {
        seed("Agent.md", "abc");
        long staleMtime = Files.getLastModifiedTime(workspace.resolve(USER_ID, "Agent.md")).toMillis();
        long staleSize = Files.size(workspace.resolve(USER_ID, "Agent.md"));
        seed("Agent.md", "abcd");

        ToolCallResult result = run("{\"path\":\"Agent.md\",\"old_string\":\"abc\",\"new_string\":\"xyz\","
                + "\"baseline_mtime\":" + staleMtime + ",\"baseline_size\":" + staleSize + "}");

        assertFalse(result.isSuccess());
        assertTrue(result.getError().contains("CAS 冲突"));
        assertEquals("abcd", read("Agent.md"));
    }

    @Test
    @DisplayName("新旧相同：按成功返回且提示未做修改")
    void shouldReportNoChangeAsSuccess() throws IOException {
        seed("Agent.md", "old\n");

        ToolCallResult result = run("{\"path\":\"Agent.md\",\"old_string\":\"old\",\"new_string\":\"old\"}");

        assertTrue(result.isSuccess(), "应成功，实际: " + result.getError());
        assertTrue(result.getResult().contains("未做修改"));
        assertTrue(result.getResult().contains("baseline_mtime="));
    }

    @Test
    @DisplayName("Current 主题文件：提示 updated_at 已刷新")
    void shouldReportUpdatedAtRefresh() throws IOException {
        seed("Learning/Current/Java.md",
                "---\nstarted_at: 2026-08-06T10:15:00+08:00\nupdated_at: 2026-08-06T10:15:00+08:00\n---\n\nold\n");

        ToolCallResult result = run("{\"path\":\"Learning/Current/Java.md\",\"old_string\":\"old\",\"new_string\":\"new\"}");

        assertTrue(result.isSuccess(), "应成功，实际: " + result.getError());
        assertTrue(result.getResult().contains("updated_at 已刷新为"));
    }

    @Test
    @DisplayName("工具契约：名称与 schema 必填项")
    void shouldExposeToolContract() {
        assertEquals("edit_memory", tool.name());
        assertTrue(tool.shouldRegisterToMainAgent());
        assertNotNull(tool.brief());
        assertNotNull(tool.whenToUse());
        assertNotNull(tool.displayLabel());

        JsonObjectSchema schema = tool.spec();
        assertNotNull(schema);
        String json = schema.toString();
        assertTrue(json.contains("old_string"));
        assertTrue(json.contains("new_string"));
        assertTrue(json.contains("replace_all"));
        assertTrue(json.contains("path"));
    }
}
