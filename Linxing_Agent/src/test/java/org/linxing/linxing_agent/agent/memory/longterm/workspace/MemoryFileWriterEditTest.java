package org.linxing.linxing_agent.agent.memory.longterm.workspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MemoryFileWriter#editIfUnchanged} 行为单测。
 *
 * <p>覆盖精确匹配、歧义、批量替换、创建分支、CAS、CRLF 兜底与 updated_at 刷新。
 * 不启动 Spring：手工装配 Workspace/Writer，文件直接落到 {@link TempDir}。
 */
@DisplayName("MemoryFileWriter：匹配替换与创建")
class MemoryFileWriterEditTest {

    private static final Integer USER_ID = 9992;

    @TempDir
    Path tempDir;

    private MemoryWorkspace workspace;
    private MemoryFileWriter writer;

    @BeforeEach
    void setUp() {
        MemoryWorkspaceProperties props = new MemoryWorkspaceProperties();
        props.setRootDir(tempDir.toString());
        MemoryTemplates templates = new MemoryTemplates();
        templates.load();
        workspace = new MemoryWorkspace(props, templates);
        writer = new MemoryFileWriter(workspace);
        workspace.initUserWorkspaceIfAbsent(USER_ID);
    }

    private void seed(String relativePath, String content) throws IOException {
        Path target = workspace.resolve(USER_ID, relativePath);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }

    private String read(String relativePath) throws IOException {
        return Files.readString(workspace.resolve(USER_ID, relativePath));
    }

    private MemoryFileWriter.EditResult edit(String path, String oldText, String newText, boolean replaceAll) {
        return writer.editIfUnchanged(USER_ID, path, oldText, newText, replaceAll, null);
    }

    @Test
    @DisplayName("唯一匹配：只改目标片段并返回写后基线")
    void shouldReplaceUniqueMatch() throws IOException {
        seed("Agent.md", "# Agent\n\nold\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "old", "new", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertEquals(1, success.replacements());
        assertEquals(3, success.firstLine());
        assertFalse(success.created());
        assertFalse(success.updatedAtRefreshed());
        assertFalse(success.lineEndingNormalized());
        assertEquals("# Agent\n\nnew\n", read("Agent.md"));
        assertEquals(MemoryFileWriter.FileBaseline.of(workspace.resolve(USER_ID, "Agent.md")),
                success.newBaseline());
    }

    @Test
    @DisplayName("无匹配：返回 NoMatch 且文件不变")
    void shouldReportNoMatch() throws IOException {
        seed("Agent.md", "a\nb\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "zzz", "x", false);

        MemoryFileWriter.EditResult.NoMatch noMatch =
                assertInstanceOf(MemoryFileWriter.EditResult.NoMatch.class, result);
        assertEquals(2, noMatch.fileLines());
        assertFalse(noMatch.lineEndingFallbackTried());
        assertEquals("a\nb\n", read("Agent.md"));
    }

    @Test
    @DisplayName("歧义：多处匹配且未开 replace_all，返回行号且不写盘")
    void shouldReportAmbiguous() throws IOException {
        seed("Agent.md", "dup\nx\ndup\ndup\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "dup", "X", false);

        MemoryFileWriter.EditResult.Ambiguous ambiguous =
                assertInstanceOf(MemoryFileWriter.EditResult.Ambiguous.class, result);
        assertEquals(3, ambiguous.occurrences());
        assertEquals(java.util.List.of(1, 3, 4), ambiguous.lineNumbers());
        assertEquals("dup\nx\ndup\ndup\n", read("Agent.md"));
    }

    @Test
    @DisplayName("replace_all：替换全部非重叠匹配")
    void shouldReplaceAllMatches() throws IOException {
        seed("Agent.md", "dup\nx\ndup\ndup\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "dup", "X", true);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertEquals(3, success.replacements());
        assertEquals("X\nx\nX\nX\n", read("Agent.md"));
    }

    @Test
    @DisplayName("replace_all 非重叠语义：aaa 中 aa 只替换 1 处")
    void shouldReplaceNonOverlappingOnly() throws IOException {
        seed("Agent.md", "aaa");

        MemoryFileWriter.EditResult result = edit("Agent.md", "aa", "X", true);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertEquals(1, success.replacements());
        assertEquals("Xa", read("Agent.md"));
    }

    @Test
    @DisplayName("空 old_string：走创建分支，文件已存在则 FileExists")
    void shouldCreateOnlyWhenAbsent() throws IOException {
        seed("Agent.md", "# Agent\n");

        MemoryFileWriter.EditResult exists = edit("Agent.md", "", "x", false);
        assertInstanceOf(MemoryFileWriter.EditResult.FileExists.class, exists);
    }

    @Test
    @DisplayName("创建：省略 old_string 时写入全文")
    void shouldCreateNewFile() throws IOException {
        MemoryFileWriter.EditResult result = edit("Learning/Current/Java.md", null, "# Java\n", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertTrue(success.created());
        assertEquals(0, success.replacements());
        assertEquals("# Java\n", read("Learning/Current/Java.md"));
    }

    @Test
    @DisplayName("编辑目标不存在：FileMissing")
    void shouldReportFileMissing() {
        MemoryFileWriter.EditResult result = edit("Learning/Current/Nope.md", "a", "b", false);
        assertInstanceOf(MemoryFileWriter.EditResult.FileMissing.class, result);
    }

    @Test
    @DisplayName("目标不是普通文件：NotAFile")
    void shouldReportNotAFile() throws IOException {
        Path dir = workspace.resolve(USER_ID, "Weird.md");
        Files.createDirectories(dir);

        MemoryFileWriter.EditResult result = edit("Weird.md", "a", "b", false);
        assertInstanceOf(MemoryFileWriter.EditResult.NotAFile.class, result);
    }

    @Test
    @DisplayName("CAS 冲突：基线过期时放弃写入")
    void shouldConflictOnStaleBaseline() throws IOException {
        seed("Agent.md", "abc");
        MemoryFileWriter.FileBaseline baseline = writer.readBaseline(USER_ID, "Agent.md");
        seed("Agent.md", "abcd");

        MemoryFileWriter.EditResult result =
                writer.editIfUnchanged(USER_ID, "Agent.md", "abc", "xyz", false, baseline);

        assertInstanceOf(MemoryFileWriter.EditResult.Conflict.class, result);
        assertEquals("abcd", read("Agent.md"));
    }

    @Test
    @DisplayName("baseline 为 null：不 CAS，但文件必须存在")
    void shouldEditWithoutBaseline() throws IOException {
        seed("Agent.md", "abc");

        MemoryFileWriter.EditResult result = edit("Agent.md", "abc", "xyz", false);

        assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertEquals("xyz", read("Agent.md"));
    }

    @Test
    @DisplayName("CRLF 兜底：LF 写法的 old_string 也能命中，写回仍为 CRLF")
    void shouldFallbackAcrossLineEndings() throws IOException {
        seed("Agent.md", "line1\r\nold\r\nline3\r\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "line1\nold", "line1\nnew", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertTrue(success.lineEndingNormalized());
        assertEquals("line1\r\nnew\r\nline3\r\n", read("Agent.md"));
    }

    @Test
    @DisplayName("LF 文件 + CRLF old_string：兜底命中，写回仍为 LF")
    void shouldKeepLfWhenFileUsesLf() throws IOException {
        seed("Agent.md", "line1\nold\nline3\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "line1\r\nold", "line1\r\nnew", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertTrue(success.lineEndingNormalized());
        assertEquals("line1\nnew\nline3\n", read("Agent.md"));
    }

    @Test
    @DisplayName("新旧相同：NoChange 且不写盘")
    void shouldReportNoChange() throws IOException {
        seed("Agent.md", "old\n");

        MemoryFileWriter.EditResult result = edit("Agent.md", "old", "old", false);

        assertInstanceOf(MemoryFileWriter.EditResult.NoChange.class, result);
        assertEquals("old\n", read("Agent.md"));
    }

    @Test
    @DisplayName("Current 主题文件：编辑后自动刷新 updated_at")
    void shouldRefreshUpdatedAtForTopic() throws IOException {
        String original = "<!-- template -->\n---\nstarted_at: 2026-08-06T10:15:00+08:00\n"
                + "updated_at: 2026-08-06T10:15:00+08:00\n---\n\nold\n";
        seed("Learning/Current/Java.md", original);

        MemoryFileWriter.EditResult result = edit("Learning/Current/Java.md", "old", "new", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertTrue(success.updatedAtRefreshed());
        assertTrue(success.updatedAtValue().matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[+-]\\d{2}:\\d{2}"));
        String after = read("Learning/Current/Java.md");
        assertTrue(after.contains("started_at: 2026-08-06T10:15:00+08:00"));
        assertTrue(after.contains("updated_at: " + success.updatedAtValue()));
        assertNotEquals(original, after);
    }

    @Test
    @DisplayName("缺少 frontmatter：不刷新、不插入")
    void shouldNotInsertFrontmatter() throws IOException {
        seed("Learning/Current/Java.md", "# Topic\n\nold\n");

        MemoryFileWriter.EditResult result = edit("Learning/Current/Java.md", "old", "new", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertFalse(success.updatedAtRefreshed());
        assertFalse(read("Learning/Current/Java.md").contains("---"));
    }

    @Test
    @DisplayName("frontmatter 无 updated_at：不插入字段")
    void shouldNotInsertMissingKey() throws IOException {
        String original = "---\nstarted_at: 2026-08-06T10:15:00+08:00\n---\n\nold\n";
        seed("Learning/Current/Java.md", original);

        MemoryFileWriter.EditResult result = edit("Learning/Current/Java.md", "old", "new", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertFalse(success.updatedAtRefreshed());
        assertFalse(read("Learning/Current/Java.md").contains("updated_at:"));
    }

    @Test
    @DisplayName("_template.md 与 History 均不刷新 updated_at")
    void shouldNotRefreshOutsideRealTopics() throws IOException {
        String template = "---\nstarted_at: x\nupdated_at: y\n---\n\nold\n";
        seed("Learning/Current/_template.md", template);
        seed("History/2026-11/Java.md", "---\nstarted_at: x\nupdated_at: y\n---\n\nold\n");

        MemoryFileWriter.EditResult.Success templateResult = assertInstanceOf(
                MemoryFileWriter.EditResult.Success.class,
                edit("Learning/Current/_template.md", "old", "new", false));
        MemoryFileWriter.EditResult.Success historyResult = assertInstanceOf(
                MemoryFileWriter.EditResult.Success.class,
                edit("History/2026-11/Java.md", "old", "new", false));

        assertFalse(templateResult.updatedAtRefreshed());
        assertFalse(historyResult.updatedAtRefreshed());
        assertTrue(read("Learning/Current/_template.md").contains("updated_at: y"));
    }

    @Test
    @DisplayName("old_string 指向 updated_at 行：最终值为服务端时间")
    void shouldOverrideTimestampEditedByAgent() throws IOException {
        seed("Learning/Current/Java.md",
                "---\nstarted_at: 2026-08-06T10:15:00+08:00\nupdated_at: 2026-08-06T10:15:00+08:00\n---\n\nold\n");

        MemoryFileWriter.EditResult result = edit("Learning/Current/Java.md",
                "updated_at: 2026-08-06T10:15:00+08:00",
                "updated_at: 1999-01-01T00:00:00+08:00", false);

        MemoryFileWriter.EditResult.Success success =
                assertInstanceOf(MemoryFileWriter.EditResult.Success.class, result);
        assertEquals(1, success.replacements());
        assertTrue(success.updatedAtRefreshed());
        assertFalse(read("Learning/Current/Java.md").contains("1999-01-01"));
    }
}
