package org.linxing.linxing_agent.agent.memory.longterm.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MemoryTextEditor} 纯文本逻辑单测。
 *
 * <p>覆盖匹配行号/非重叠语义、CRLF 归一、模板前置注释下的 frontmatter 探测、updated_at 刷新。
 */
@DisplayName("MemoryTextEditor：匹配、frontmatter 与时间戳刷新")
class MemoryTextEditorTest {

    private static final OffsetDateTime FIXED_NOW =
            OffsetDateTime.parse("2026-12-09T12:00:00+08:00");

    @Test
    @DisplayName("匹配行号：1-based，按出现顺序")
    void shouldReportOneBasedLines() {
        MemoryTextEditor.MatchResult result =
                MemoryTextEditor.findMatches("a\ndup\nb\ndup\n", "dup");
        assertEquals(2, result.count());
        assertEquals(2, result.matches().get(0).line());
        assertEquals(4, result.matches().get(1).line());
    }

    @Test
    @DisplayName("非重叠计数：aaa 中 aa 只算 1 处")
    void shouldCountNonOverlappingMatches() {
        MemoryTextEditor.MatchResult result = MemoryTextEditor.findMatches("aaa", "aa");
        assertEquals(1, result.count());
    }

    @Test
    @DisplayName("空 old_string：不匹配，避免 indexOf 死循环")
    void shouldNotMatchEmptyOldString() {
        assertEquals(0, MemoryTextEditor.findMatches("abc", "").count());
    }

    @Test
    @DisplayName("字面量替换：$ 与反斜杠不按正则解释")
    void shouldReplaceLiterally() {
        String content = "x";
        String replaced = MemoryTextEditor.replaceAllLiteral(content, "x", "$1\\");
        assertEquals("$1\\", replaced);
    }

    @Test
    @DisplayName("CRLF 归一：CRLF 与孤立 CR 都转为 LF")
    void shouldNormalizeToLf() {
        assertEquals("a\nb\nc\n", MemoryTextEditor.normalizeToLf("a\r\nb\rc\n"));
        assertTrue(MemoryTextEditor.hasCrlf("a\r\nb"));
        assertFalse(MemoryTextEditor.hasCrlf("a\nb"));
    }

    @Test
    @DisplayName("frontmatter：文件开头直接是 ---")
    void shouldFindFrontmatterAtStart() {
        MemoryTextEditor.Frontmatter fm =
                MemoryTextEditor.findFrontmatter("---\nstarted_at: x\n---\n# T\n");
        assertNotNull(fm);
        assertEquals("started_at: x\n", "---\nstarted_at: x\n---\n# T\n".substring(fm.start(), fm.end()));
    }

    @Test
    @DisplayName("frontmatter：跳过模板前置 HTML 注释与空行")
    void shouldSkipLeadingHtmlComment() {
        String content = "<!-- 结构样板\n第二行说明 -->\n\n---\nstarted_at: x\nupdated_at: y\n---\n# T\n";
        assertNotNull(MemoryTextEditor.findFrontmatter(content));
    }

    @Test
    @DisplayName("frontmatter：标题后的水平分割线不算 frontmatter")
    void shouldRejectHorizontalRuleAfterHeading() {
        assertNull(MemoryTextEditor.findFrontmatter("# Title\n\n---\nkey: v\n---\n"));
    }

    @Test
    @DisplayName("updated_at 刷新：只改目标行，保留 started_at 与行尾")
    void shouldRefreshOnlyUpdatedAt() {
        String content = "---\nstarted_at: 2026-08-06T10:15:00+08:00\n"
                + "updated_at: 2020-01-01T00:00:00+08:00\n---\n# T\n";
        MemoryTextEditor.UpdatedAtRefresh result =
                MemoryTextEditor.refreshUpdatedAt(content, FIXED_NOW);
        assertTrue(result.refreshed());
        assertEquals("2026-12-09T12:00:00+08:00", result.value());
        assertTrue(result.content().contains("started_at: 2026-08-06T10:15:00+08:00"));
        assertTrue(result.content().contains("updated_at: 2026-12-09T12:00:00+08:00"));
        assertFalse(result.content().contains("2020-01-01T00:00:00"));
    }

    @Test
    @DisplayName("updated_at 刷新：CRLF 行尾保持不变")
    void shouldPreserveCrlfWhenRefreshing() {
        String content = "---\r\nstarted_at: x\r\nupdated_at: old\r\n---\r\n# T\r\n";
        MemoryTextEditor.UpdatedAtRefresh result =
                MemoryTextEditor.refreshUpdatedAt(content, FIXED_NOW);
        assertTrue(result.refreshed());
        assertTrue(result.content().contains("updated_at: 2026-12-09T12:00:00+08:00\r\n"));
    }

    @Test
    @DisplayName("updated_at 刷新：无 frontmatter 或键缺失时不插入")
    void shouldNotInsertUpdatedAt() {
        String noFrontmatter = "# T\n\nupdated_at: old\n";
        assertFalse(MemoryTextEditor.refreshUpdatedAt(noFrontmatter, FIXED_NOW).refreshed());

        String noKey = "---\nstarted_at: x\n---\n# T\n";
        MemoryTextEditor.UpdatedAtRefresh result =
                MemoryTextEditor.refreshUpdatedAt(noKey, FIXED_NOW);
        assertFalse(result.refreshed());
        assertEquals(noKey, result.content());
    }

    @Test
    @DisplayName("updated_at 刷新：忽略缩进的嵌套键")
    void shouldIgnoreIndentedUpdatedAt() {
        String content = "---\nmeta:\n  updated_at: old\n---\n# T\n";
        assertFalse(MemoryTextEditor.refreshUpdatedAt(content, FIXED_NOW).refreshed());
    }

    @Test
    @DisplayName("Current 主题文件判定：正反例与 Windows 路径")
    void shouldClassifyCurrentTopicFile() {
        assertTrue(MemoryTextEditor.isCurrentTopicFile("Learning/Current/Java.md"));
        assertTrue(MemoryTextEditor.isCurrentTopicFile("Learning\\Current\\Java.md"));
        assertFalse(MemoryTextEditor.isCurrentTopicFile("Learning/Current/_template.md"));
        assertFalse(MemoryTextEditor.isCurrentTopicFile("Learning/Current.md"));
        assertFalse(MemoryTextEditor.isCurrentTopicFile("History/2026-12/Java.md"));
        assertFalse(MemoryTextEditor.isCurrentTopicFile(null));
    }

    @Test
    @DisplayName("行数统计：末尾换行不额外计数")
    void shouldCountLines() {
        assertEquals(0, MemoryTextEditor.countLines(""));
        assertEquals(1, MemoryTextEditor.countLines("a"));
        assertEquals(1, MemoryTextEditor.countLines("a\n"));
        assertEquals(2, MemoryTextEditor.countLines("a\nb\n"));
    }
}
