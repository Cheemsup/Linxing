package org.linxing.linxing_agent.agent.memory.longterm.workspace;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 长期记忆文件统一写入器：CAS 冲突检测 + 原子写 + 旧版备份。
 *
 * <p>所有业务写路径（主 Agent {@code edit_memory} / cron 合并 / 用户 HTTP 编辑）均收口到本类，
 * 解决用户与 Agent 并发改写同一 md 文件时的丢更新问题。主 Agent 的记忆写入口已由整体覆盖
 * 改为 {@link #editIfUnchanged} 的"匹配 + 替换"语义，{@link #writeIfUnchanged} 仅留作历史调用。
 *
 * <p><b>CAS 策略（仅 Agent 写路径）</b>：Agent 写入前先 {@link #readBaseline} 记录 mtime+size 基线，
 * 落盘前在锁内再读一次基线比对，不符即冲突——直接放弃 Agent 本次写（用户赢，不写 sidecar，不自动合并）。
 * 成功覆盖前旧版直接丢弃（不保留历史版本），落盘用 temp+rename 原子写。
 *
 * <p><b>用户写路径</b>：{@link #writeForce} 跳过 CAS（用户优先级更高），但走同一原子写（旧版同样直接丢弃）。
 *
 * <p><b>并发控制</b>：per-file {@link ReentrantLock}（{@code ConcurrentHashMap<Path, ReentrantLock>}）
 * 包住"读基线→CAS→原子写"临界区，防 LLM 自相残杀；用户写与 Agent 写同一文件时也互斥，
 * 但用户靠不 CAS 赢内容。
 *
 * <p>调研依据：Claude Code 无锁 LWW+git 兜底；mem0 无锁丢更新（反面教材）；
 * Linxing md 不入 git 无兜底，故比 Claude Code 多一层 CAS；用户用外部编辑器改文件不遵守应用锁，
 * 故悲观锁无效，只有磁盘 CAS（mtime+size）能感知。
 *
 * TODO：锁映射 {@link #locks} 无界增长（用户×文件数），当前增长缓慢；
 *      若 profile 显示增长再考虑 WeakHashMap 或 LRU 淘汰。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemoryFileWriter {

    private final MemoryWorkspace memoryWorkspace;

    /** per-file 锁，按绝对路径隔离 */
    private final ConcurrentHashMap<Path, ReentrantLock> locks = new ConcurrentHashMap<>();

    /**
     * CAS 基线：文件 mtime（毫秒）+ size（字节）。轻量，不做内容 hash。
     *
     * @param lastModifiedMillis 文件最后修改时间（{@link Files#getLastModifiedTime}）
     * @param size               文件字节大小
     */
    public record FileBaseline(long lastModifiedMillis, long size) {
        /**
         * 从磁盘文件读取当前基线。
         *
         * @param p 文件路径
         * @return 基线
         * @throws IOException 读取失败
         */
        public static FileBaseline of(Path p) throws IOException {
            return new FileBaseline(
                    Files.getLastModifiedTime(p).toMillis(),
                    Files.size(p));
        }
    }

    /**
     * 写入结果。
     */
    public sealed interface WriteResult {
        /** 写入成功 */
        record Success(Path target) implements WriteResult {}
        /** CAS 冲突：Agent 放弃本次写，用户赢 */
        record Conflict(Path target, FileBaseline expected, FileBaseline actual) implements WriteResult {}
        /** 跳过（如内容为空等无需写入场景） */
        record Skipped(Path target, String reason) implements WriteResult {}
    }

    /**
     * 局部编辑/创建结果。
     *
     * <p>与 {@link WriteResult} 分开：编辑需要回传替换处数、行号、是否创建、时间戳刷新与换行归一信息，
     * 便于工具层给出可操作的反馈。
     */
    public sealed interface EditResult {
        /**
         * 成功。
         *
         * @param replacements        本次替换处数（创建时为 0）
         * @param firstLine           首个匹配的 1-based 行号（创建时为 0）
         * @param created             是否为新建文件
         * @param updatedAtRefreshed  是否刷新了 frontmatter 的 updated_at
         * @param updatedAtValue      刷新后的时间戳（未刷新为 null）
         * @param lineEndingNormalized 是否走了 CRLF/LF 归一兜底
         * @param newBaseline         写后基线，供连续编辑复用、省一次 read
         */
        record Success(Path target, int replacements, int firstLine, boolean created,
                       boolean updatedAtRefreshed, String updatedAtValue,
                       boolean lineEndingNormalized, FileBaseline newBaseline) implements EditResult {}
        /** 新旧内容相同，未落盘 */
        record NoChange(Path target, FileBaseline currentBaseline) implements EditResult {}
        /** 未匹配到 old_string */
        record NoMatch(Path target, int fileLines, boolean lineEndingFallbackTried) implements EditResult {}
        /** 匹配到多处但未开启 replace_all */
        record Ambiguous(Path target, int occurrences, List<Integer> lineNumbers,
                         int fileLines, boolean lineEndingFallbackTried) implements EditResult {}
        /** CAS 冲突：读取后文件被改动，放弃本次写 */
        record Conflict(Path target, FileBaseline expected, FileBaseline actual) implements EditResult {}
        /** 编辑目标不存在 */
        record FileMissing(Path target) implements EditResult {}
        /** 新建目标已存在 */
        record FileExists(Path target) implements EditResult {}
        /** 目标不是普通文件 */
        record NotAFile(Path target) implements EditResult {}
        /** 跳过（如 old_string 为空等非法请求） */
        record Skipped(Path target, String reason) implements EditResult {}
    }

    /**
     * Agent CAS 写。baseline 为 null 表示"文件必须不存在"（新建）。
     * <p>基线不符 → 返回 {@link WriteResult.Conflict}，Agent 放弃（不写 sidecar，不合并）。
     * <p>成功 → 旧版直接丢弃（不保留历史版本），再 temp+rename 原子写。
     *
     * @param userId       用户 ID
     * @param relativePath 相对路径
     * @param baseline     Agent 读取时记录的基线（null 表示新建）
     * @param newContent   新内容
     * @return 写入结果
     * @deprecated 2026.12.09 起由 {@link #editIfUnchanged} 取代；主 Agent 已改用 edit_memory。
     *             本方法仅保留给已废弃的 {@code WriteMemoryTool} 与历史调用。
     */
    @Deprecated
    public WriteResult writeIfUnchanged(Integer userId, String relativePath,
                                        FileBaseline baseline, String newContent) {
        Path target = memoryWorkspace.resolve(userId, relativePath);
        ReentrantLock lock = locks.computeIfAbsent(target, k -> new ReentrantLock());
        lock.lock();
        try {
            boolean existed = Files.exists(target);
            // CAS 比对：当前磁盘基线 vs Agent 读取时基线
            if (baseline != null) {
                if (!existed) {
                    // Agent 以为文件存在，实际已被删——冲突，放弃
                    log.warn("[MemoryFileWriter] CAS 冲突：文件已不存在 userId={} path={}", userId, relativePath);
                    return new WriteResult.Conflict(target, baseline, null);
                }
                FileBaseline actual = FileBaseline.of(target);
                if (actual.lastModifiedMillis() != baseline.lastModifiedMillis()
                        || actual.size() != baseline.size()) {
                    log.warn("[MemoryFileWriter] CAS 冲突：基线不符 userId={} path={} expected={} actual={}",
                            userId, relativePath, baseline, actual);
                    return new WriteResult.Conflict(target, baseline, actual);
                }
            } else if (existed) {
                // Agent 以为新建，实际文件已存在——冲突，放弃
                log.warn("[MemoryFileWriter] CAS 冲突：期望新建但文件已存在 userId={} path={}", userId, relativePath);
                return new WriteResult.Conflict(target, null, FileBaseline.of(target));
            }
            atomicWrite(target, newContent == null ? "" : newContent);
            log.info("[MemoryFileWriter] CAS 写入成功 userId={} path={}", userId, relativePath);
            return new WriteResult.Success(target);
        } catch (MemoryAccessException e) {
            // resolve 抛出的沙盒越界等，直接透传
            throw e;
        } catch (IOException e) {
            throw new MemoryAccessException("CAS 写入失败：" + relativePath, e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 局部编辑或新建长期记忆文件（str_replace 语义）。
     *
     * <p><b>创建语义</b>：{@code oldString} 为空时表示新建，文件必须不存在，
     * {@code newString} 即全文；此时忽略 {@code baseline}（文件尚无可比对基线）。
     *
     * <p><b>编辑语义</b>：{@code baseline} 非空时按 mtime+size 做 CAS，不符即 {@link EditResult.Conflict}；
     * {@code baseline} 为 null 时不做 CAS，但文件必须存在——这与 {@link #writeIfUnchanged} 的
     * "null=新建"语义相反，调用方需注意。
     *
     * <p><b>匹配</b>：默认逐字精确匹配，要求唯一；仅当精确匹配为 0 时，才对 CRLF/LF 做归一兜底，
     * 并在写回时还原文件原有的行尾风格。{@code replaceAll=true} 时替换全部非重叠匹配。
     *
     * <p><b>时间戳</b>：{@code Learning/Current/} 下非 {@code _} 前缀的主题文件会在替换完成后
     * 自动刷新 frontmatter 的 {@code updated_at}（先替换后刷新，避免模型复制的旧时间戳失配）。
     *
     * <p>整个"读-匹配-写"在 per-file 锁内完成；写后返回新基线，供同一轮连续编辑复用。
     *
     * @param userId       用户 ID
     * @param relativePath 相对路径
     * @param oldString    要替换的原文（空/null 表示新建）
     * @param newString    替换后的新文本（新建时为全文；null 按空串处理）
     * @param replaceAll   是否替换全部匹配（false 时要求唯一）
     * @param baseline     读取时的基线；null 表示不校验（但文件必须存在）
     * @return 编辑结果
     */
    public EditResult editIfUnchanged(Integer userId, String relativePath,
                                      String oldString, String newString,
                                      boolean replaceAll, FileBaseline baseline) {
        Path target = memoryWorkspace.resolve(userId, relativePath);
        ReentrantLock lock = locks.computeIfAbsent(target, k -> new ReentrantLock());
        lock.lock();
        try {
            boolean existed = Files.exists(target);
            // oldString 为空 → 新建分支
            if (oldString == null || oldString.isEmpty()) {
                if (existed) {
                    return Files.isRegularFile(target)
                            ? new EditResult.FileExists(target)
                            : new EditResult.NotAFile(target);
                }
                String content = newString == null ? "" : newString;
                MemoryTextEditor.UpdatedAtRefresh refresh = refreshUpdatedAtIfTopic(relativePath, content);
                atomicWrite(target, refresh.content());
                log.info("[MemoryFileWriter] 新建记忆文件成功 userId={} path={}", userId, relativePath);
                return new EditResult.Success(target, 0, 0, true,
                        refresh.refreshed(), refresh.value(), false, FileBaseline.of(target));
            }
            // 编辑分支
            if (!existed) {
                return new EditResult.FileMissing(target);
            }
            if (!Files.isRegularFile(target)) {
                return new EditResult.NotAFile(target);
            }
            if (baseline != null) {
                FileBaseline actual = FileBaseline.of(target);
                if (actual.lastModifiedMillis() != baseline.lastModifiedMillis()
                        || actual.size() != baseline.size()) {
                    log.warn("[MemoryFileWriter] 编辑 CAS 冲突 userId={} path={} expected={} actual={}",
                            userId, relativePath, baseline, actual);
                    return new EditResult.Conflict(target, baseline, actual);
                }
            }
            String content = Files.readString(target);
            String newText = newString == null ? "" : newString;
            if (oldString.equals(newText)) {
                // 新旧相同：不落盘、不刷新时间戳，避免模型重试循环
                return new EditResult.NoChange(target, FileBaseline.of(target));
            }

            String workContent = content;
            String workOld = oldString;
            String workNew = newText;
            MemoryTextEditor.MatchResult matches = MemoryTextEditor.findMatches(workContent, workOld);
            boolean lineEndingFallbackTried = false;
            boolean lineEndingNormalized = false;
            // 仅精确匹配为 0 时才做 CRLF/LF 归一兜底
            if (matches.count() == 0 && (workContent.indexOf('\r') >= 0 || workOld.indexOf('\r') >= 0)) {
                lineEndingFallbackTried = true;
                String lfContent = MemoryTextEditor.normalizeToLf(workContent);
                String lfOld = MemoryTextEditor.normalizeToLf(workOld);
                String lfNew = MemoryTextEditor.normalizeToLf(workNew);
                MemoryTextEditor.MatchResult normalized = MemoryTextEditor.findMatches(lfContent, lfOld);
                if (normalized.count() > 0) {
                    workContent = lfContent;
                    workOld = lfOld;
                    workNew = lfNew;
                    matches = normalized;
                    lineEndingNormalized = true;
                }
            }

            int fileLines = MemoryTextEditor.countLines(workContent);
            if (matches.count() == 0) {
                return new EditResult.NoMatch(target, fileLines, lineEndingFallbackTried);
            }
            if (matches.count() > 1 && !replaceAll) {
                return new EditResult.Ambiguous(target, matches.count(), matches.firstLines(20),
                        fileLines, lineEndingFallbackTried);
            }

            int firstLine = matches.matches().get(0).line();
            String edited = replaceAll
                    ? MemoryTextEditor.replaceAllLiteral(workContent, workOld, workNew)
                    : MemoryTextEditor.replaceFirstAt(workContent, matches.matches().get(0), workOld, workNew);
            // 归一后写回原文件的 CRLF 风格，避免整篇行尾被改写
            if (lineEndingNormalized && MemoryTextEditor.hasCrlf(content)) {
                edited = edited.replace("\n", "\r\n");
            }
            // 先替换、后刷新（old_string 可能正好指向旧 updated_at 行，以服务端时间为准）
            MemoryTextEditor.UpdatedAtRefresh refresh = refreshUpdatedAtIfTopic(relativePath, edited);
            atomicWrite(target, refresh.content());
            int replacements = replaceAll ? matches.count() : 1;
            log.info("[MemoryFileWriter] 编辑记忆成功 userId={} path={} replacements={} created=false",
                    userId, relativePath, replacements);
            return new EditResult.Success(target, replacements, firstLine, false,
                    refresh.refreshed(), refresh.value(), lineEndingNormalized, FileBaseline.of(target));
        } catch (MemoryAccessException e) {
            throw e;
        } catch (IOException e) {
            throw new MemoryAccessException("编辑失败：" + relativePath, e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 仅对真实 Current 主题文件刷新 {@code updated_at}；其他路径原样返回。
     */
    private static MemoryTextEditor.UpdatedAtRefresh refreshUpdatedAtIfTopic(String relativePath, String content) {
        if (!MemoryTextEditor.isCurrentTopicFile(relativePath)) {
            return new MemoryTextEditor.UpdatedAtRefresh(content, false, null);
        }
        return MemoryTextEditor.refreshUpdatedAt(content, OffsetDateTime.now());
    }

    /**
     * 用户/系统强制写：跳过 CAS，但走同一原子写（旧版直接丢弃，不保留历史版本）。
     * <p>用户 HTTP 编辑优先级最高，不因 Agent 基线过期被拒；cron 合并等系统写入也走此路。
     *
     * @param userId       用户 ID
     * @param relativePath 相对路径
     * @param newContent   新内容
     * @return 写入结果
     */
    public WriteResult writeForce(Integer userId, String relativePath, String newContent) {
        Path target = memoryWorkspace.resolve(userId, relativePath);
        ReentrantLock lock = locks.computeIfAbsent(target, k -> new ReentrantLock());
        lock.lock();
        try {
            atomicWrite(target, newContent == null ? "" : newContent);
            log.info("[MemoryFileWriter] 强制写入成功 userId={} path={}", userId, relativePath);
            return new WriteResult.Success(target);
        } catch (MemoryAccessException e) {
            throw e;
        } catch (IOException e) {
            throw new MemoryAccessException("强制写入失败：" + relativePath, e);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 读取当前磁盘基线，供 Agent 调用 {@link #writeIfUnchanged} 时回传。
     * <p>文件不存在时返回 null（表示"新建"语义）。
     *
     * @param userId       用户 ID
     * @param relativePath 相对路径
     * @return 当前基线，文件不存在返回 null
     */
    public FileBaseline readBaseline(Integer userId, String relativePath) {
        Path target = memoryWorkspace.resolve(userId, relativePath);
        if (!Files.exists(target)) {
            return null;
        }
        try {
            return FileBaseline.of(target);
        } catch (IOException e) {
            throw new MemoryAccessException("读取基线失败：" + relativePath, e);
        }
    }

    /**
     * 原子写：临时文件与 target 同目录（同卷，Windows 上 ATOMIC_MOVE 才生效）→ 写内容 → move 覆盖。
     */
    private static void atomicWrite(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = Files.createTempFile(target.getParent(), ".tmp-", ".md");
        try {
            Files.writeString(tmp, content);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception e) {
            // 异常时清理临时文件，避免残留
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignore) {
                // 清理失败不影响主异常
            }
            throw e;
        }
    }
}
