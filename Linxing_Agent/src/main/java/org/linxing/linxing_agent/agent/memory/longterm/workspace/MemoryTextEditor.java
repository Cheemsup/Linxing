package org.linxing.linxing_agent.agent.memory.longterm.workspace;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 长期记忆 Markdown 的纯文本编辑工具：匹配定位、字面量替换、行尾归一、frontmatter 时间戳刷新。
 *
 * <p>本类不做 IO、不依赖 Spring，所有方法均按不可变语义返回新字符串，便于独立单测。
 * 匹配一律使用 {@link String#indexOf}/{@link String#replace} 字面量语义，禁止正则，
 * 避免 {@code old_string}/{@code new_string} 中的 {@code $}、{@code \} 被当成正则替换语法。
 *
 * <p>frontmatter 约定：{@code Learning/Current/_template.md} 在 {@code ---} 前先有一段
 * {@code <!-- ... -->} 说明注释，主题文件从该模板复制后同样如此，因此探测时必须跳过
 * BOM、空行与 HTML 注释块，不能假设 {@code ---} 位于文件第一个字节。
 */
final class MemoryTextEditor {

    /** Current 主题目录（相对用户根，带尾斜杠） */
    private static final String CURRENT_DIR = "Learning/Current/";
    private static final String UPDATED_AT_KEY = "updated_at";
    /** frontmatter 扫描行数上限，防御异常文件 */
    private static final int FRONTMATTER_SCAN_LIMIT = 200;

    private MemoryTextEditor() {
    }

    /**
     * 单次匹配：{@code index} 为字符偏移，{@code line} 为 1-based 行号。
     */
    record Match(int index, int line) {
    }

    /**
     * 匹配结果集合（非重叠，按出现位置升序）。
     */
    record MatchResult(List<Match> matches) {
        int count() {
            return matches.size();
        }

        /**
         * 取前 {@code limit} 个匹配的行号，用于错误提示。
         */
        List<Integer> firstLines(int limit) {
            int size = Math.min(limit, matches.size());
            List<Integer> lines = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                lines.add(matches.get(i).line());
            }
            return lines;
        }
    }

    /**
     * frontmatter 正文区间 {@code [start, end)}，不含首尾 {@code ---} 行。
     */
    record Frontmatter(int start, int end) {
    }

    /**
     * {@code updated_at} 刷新结果；{@code value} 仅在 {@code refreshed=true} 时非空。
     */
    record UpdatedAtRefresh(String content, boolean refreshed, String value) {
    }

    /**
     * 查找 {@code oldString} 的全部非重叠出现位置，并计算 1-based 行号。
     * <p>{@code oldString} 为空时返回空结果（空串会让 {@code indexOf} 永远命中 0，必须提前拦截）。
     */
    static MatchResult findMatches(String content, String oldString) {
        if (content == null || oldString == null || oldString.isEmpty()) {
            return new MatchResult(List.of());
        }
        List<Match> matches = new ArrayList<>();
        int from = 0;
        int scanned = 0;
        int line = 1;
        while (true) {
            int idx = content.indexOf(oldString, from);
            if (idx < 0) {
                break;
            }
            // 行号增量只向前累计，整体 O(n)
            for (int i = scanned; i < idx; i++) {
                if (content.charAt(i) == '\n') {
                    line++;
                }
            }
            scanned = idx;
            matches.add(new Match(idx, line));
            from = idx + oldString.length();
        }
        return new MatchResult(List.copyOf(matches));
    }

    /**
     * 在已定位的唯一匹配处做字面量替换。
     */
    static String replaceFirstAt(String content, Match match, String oldString, String newString) {
        return content.substring(0, match.index())
                + newString
                + content.substring(match.index() + oldString.length());
    }

    /**
     * 字面量替换全部非重叠匹配（{@link String#replace(CharSequence, CharSequence)} 不走正则）。
     */
    static String replaceAllLiteral(String content, String oldString, String newString) {
        return content.replace(oldString, newString);
    }

    /**
     * 把 CRLF 与孤立 CR 统一为 LF。
     */
    static String normalizeToLf(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * 是否包含 CRLF。
     */
    static boolean hasCrlf(String text) {
        return text != null && text.contains("\r\n");
    }

    /**
     * 定位 YAML frontmatter 正文区间。
     *
     * <p>依次跳过 UTF-8 BOM、空行、{@code <!-- ... -->} 注释块，首个有效行必须是 {@code ---}，
     * 再向下寻找闭合的 {@code ---}/{@code ...}。找不到或首行不是分隔符时返回 {@code null}。
     */
    static Frontmatter findFrontmatter(String content) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        int length = content.length();
        // 跳过 UTF-8 BOM（U+FEFF）
        int pos = content.charAt(0) == 0xFEFF ? 1 : 0;
        int scannedLines = 0;
        while (pos < length && scannedLines < FRONTMATTER_SCAN_LIMIT) {
            int lineEnd = indexOfLineEnd(content, pos);
            String line = stripTrailingCr(content.substring(pos, lineEnd));
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                pos = nextLineStart(lineEnd, length);
                scannedLines++;
                continue;
            }
            if (trimmed.startsWith("<!--")) {
                int commentEnd = content.indexOf("-->", pos);
                if (commentEnd < 0) {
                    return null;
                }
                // 跳到注释结束所在行的下一行，忽略该行剩余内容
                int commentLineEnd = indexOfLineEnd(content, commentEnd + 3);
                pos = nextLineStart(commentLineEnd, length);
                scannedLines++;
                continue;
            }
            if (!trimmed.equals("---")) {
                return null;
            }
            int bodyStart = nextLineStart(lineEnd, length);
            int scan = bodyStart;
            int innerLines = 0;
            while (scan < length && innerLines < FRONTMATTER_SCAN_LIMIT) {
                int end = indexOfLineEnd(content, scan);
                String inner = stripTrailingCr(content.substring(scan, end)).trim();
                if (inner.equals("---") || inner.equals("...")) {
                    return new Frontmatter(bodyStart, scan);
                }
                scan = nextLineStart(end, length);
                innerLines++;
            }
            return null;
        }
        return null;
    }

    /**
     * 刷新 frontmatter 中的 {@code updated_at} 值。
     *
     * <p>只替换行首无缩进的 {@code updated_at:} 行，保留原行尾符；没有 frontmatter 或没有该键时
     * 原样返回，绝不插入字段或重建结构。YAML 重复键属非法结构，只替换第一处。
     */
    static UpdatedAtRefresh refreshUpdatedAt(String content, OffsetDateTime now) {
        Frontmatter frontmatter = findFrontmatter(content);
        if (frontmatter == null) {
            return new UpdatedAtRefresh(content, false, null);
        }
        String value = now.truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        int scan = frontmatter.start();
        while (scan < frontmatter.end()) {
            int lineEnd = indexOfLineEnd(content, scan);
            int end = Math.min(lineEnd, frontmatter.end());
            int contentEnd = end;
            if (contentEnd > scan && content.charAt(contentEnd - 1) == '\r') {
                contentEnd--;
            }
            String line = content.substring(scan, contentEnd);
            // 只认行首无缩进的键，避免误改嵌套 YAML
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0))) {
                int colon = line.indexOf(':');
                if (colon > 0 && UPDATED_AT_KEY.equals(line.substring(0, colon).trim())) {
                    String newLine = UPDATED_AT_KEY + ": " + value;
                    // 从 contentEnd 起拼接，保留原 "\r\n"/"\n" 行尾
                    String newContent = content.substring(0, scan)
                            + newLine
                            + content.substring(contentEnd);
                    return new UpdatedAtRefresh(newContent, true, value);
                }
            }
            scan = nextLineStart(lineEnd, content.length());
        }
        return new UpdatedAtRefresh(content, false, null);
    }

    /**
     * 是否为真实 Current 主题文件：{@code Learning/Current/} 下、{@code .md} 后缀、文件名不以 {@code _} 开头。
     * <p>先归一 Windows 反斜杠，避免 {@code Learning\Current\Java.md} 漏判。
     */
    static boolean isCurrentTopicFile(String relativePath) {
        if (relativePath == null) {
            return false;
        }
        String path = relativePath.replace('\\', '/');
        if (!path.startsWith(CURRENT_DIR) || !path.endsWith(".md")) {
            return false;
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        return !name.startsWith("_");
    }

    /**
     * 行数统计：末尾换行不额外计一行，空内容为 0。
     */
    static int countLines(String content) {
        if (content == null || content.isEmpty()) {
            return 0;
        }
        int lines = 0;
        for (int i = 0; i < content.length(); i++) {
            if (content.charAt(i) == '\n') {
                lines++;
            }
        }
        return content.charAt(content.length() - 1) == '\n' ? lines : lines + 1;
    }

    /** 返回 '\n' 的下标；没有则返回内容长度 */
    private static int indexOfLineEnd(String content, int from) {
        int idx = content.indexOf('\n', from);
        return idx >= 0 ? idx : content.length();
    }

    /** 由行尾下标得到下一行起始下标 */
    private static int nextLineStart(int lineEnd, int length) {
        return lineEnd < length ? lineEnd + 1 : length;
    }

    /** 去掉行尾孤立的 '\r'（'\n' 已由 substring 排除） */
    private static String stripTrailingCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }
}
