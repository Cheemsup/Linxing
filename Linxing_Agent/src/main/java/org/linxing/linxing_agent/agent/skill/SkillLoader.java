package org.linxing.linxing_agent.agent.skill;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Skill 文件解析器。
 *
 * <p>只负责解析（frontmatter + Markdown 正文 + 资源清单），不关心文件来自磁盘还是 fat jar——
 * 具体读取统一交给 {@link SkillSource}，因此同一套逻辑在 IDE、{@code spring-boot:run}、
 * {@code java -jar} 三种形态下行为一致。
 */
@Slf4j
@Component
public class SkillLoader {

    private static final String FRONTMATTER_DELIMITER = "---";

    /** 技能目录下约定收集的资源子目录 */
    private static final List<String> RESOURCE_SUB_DIRS = List.of("references", "assets");

    private final Yaml yaml = new Yaml();

    /**
     * 递归扫描技能根目录下所有 .md 文件，解析 frontmatter 生成 Phase 1 元数据。
     *
     * @param source 技能文件来源
     * @return 所有技能的元数据列表
     */
    public List<SkillMetadata> scanAllMetadata(SkillSource source) {
        List<String> relativePaths;
        try {
            relativePaths = source.listSkillFiles();
        } catch (IOException e) {
            log.error("[SkillLoader] 扫描技能目录失败: {}", source.describe(), e);
            return List.of();
        }
        if (relativePaths.isEmpty()) {
            log.warn("[SkillLoader] 技能目录下未找到任何 .md 文件: {}", source.describe());
            return List.of();
        }

        List<SkillMetadata> result = new ArrayList<>();
        for (String relativePath : relativePaths) {
            try {
                String content = source.readText(relativePath);
                if (content == null) {
                    log.warn("[SkillLoader] 技能文件读取为空，跳过: {} ({})", relativePath, source.describe());
                    continue;
                }
                SkillMetadata metadata = parseMetadata(relativePath, content);
                if (metadata != null) {
                    result.add(metadata);
                    log.info("[SkillLoader] 加载技能元数据: [{}] from {}", metadata.getName(), relativePath);
                }
            } catch (Exception e) {
                log.error("[SkillLoader] 解析技能文件失败: {}", relativePath, e);
            }
        }
        return result;
    }

    /**
     * 解析单个技能文件的 frontmatter，生成 Phase 1 元数据。
     *
     * @param relativePath 相对技能根目录的路径（如 {@code exam/exam.md}）
     * @param content      文件全文
     */
    private SkillMetadata parseMetadata(String relativePath, String content) {
        Map<String, Object> frontmatter = parseFrontmatter(content);
        if (frontmatter == null) {
            log.debug("[SkillLoader] 文件缺少 frontmatter，跳过: {}", relativePath);
            return null;
        }

        String name = getString(frontmatter, "name");
        String description = getString(frontmatter, "description");
        String displayName = getString(frontmatter, "display_name");
        List<String> toolNames = getStringList(frontmatter, "tool_names");

        if (name == null || name.isBlank()) {
            log.warn("[SkillLoader] 文件缺少 name 字段: {}", relativePath);
            return null;
        }
        if (description == null || description.isBlank()) {
            log.warn("[SkillLoader] 文件缺少 description 字段: {}", relativePath);
            return null;
        }

        return SkillMetadata.builder()
                .name(name.trim())
                .description(description.trim())
                .displayName(displayName != null && !displayName.isBlank() ? displayName.trim() : name.trim())
                .toolNames(toolNames != null ? toolNames : List.of())
                .skillRelativePath(relativePath)
                .skillDirRelative(parentDir(relativePath))
                .build();
    }

    /**
     * 读取技能正文（Phase 2），并收集 references/ 与 assets/ 下的资源文件清单。
     */
    public SkillInstructions loadInstructions(SkillMetadata metadata, SkillSource source) {
        String content;
        try {
            content = source.readText(metadata.getSkillRelativePath());
        } catch (IOException e) {
            log.error("[SkillLoader] 读取技能文件失败: {} ({})",
                    metadata.getSkillRelativePath(), source.describe(), e);
            content = null;
        }
        if (content == null) {
            log.warn("[SkillLoader] 技能文件不存在: {} ({})",
                    metadata.getSkillRelativePath(), source.describe());
            return emptyInstructions(metadata);
        }

        return SkillInstructions.builder()
                .name(metadata.getName())
                .instructions(extractBody(content))
                .toolNames(metadata.getToolNames())
                .resourcePaths(scanResources(source, metadata.getSkillDirRelative()))
                .build();
    }

    /**
     * 加载技能的参考资源文件（Phase 3）。
     *
     * @param relativePath 相对**技能目录**的路径（如 {@code references/question-types.md}）
     * @return 资源文件内容，不存在或读取失败返回 null
     */
    public String loadResource(SkillMetadata metadata, String relativePath, SkillSource source) {
        if (relativePath == null || relativePath.isBlank() || relativePath.contains("..")) {
            log.warn("[SkillLoader] 非法资源路径: {}", relativePath);
            return null;
        }
        String fullPath = metadata.getSkillDirRelative().isBlank()
                ? relativePath
                : metadata.getSkillDirRelative() + "/" + relativePath;
        try {
            String content = source.readText(fullPath);
            if (content == null) {
                log.warn("[SkillLoader] 资源文件不存在: {} ({})", fullPath, source.describe());
            }
            return content;
        } catch (IOException e) {
            log.error("[SkillLoader] 读取资源文件失败: {} ({})", fullPath, source.describe(), e);
            return null;
        }
    }

    private SkillInstructions emptyInstructions(SkillMetadata metadata) {
        return SkillInstructions.builder()
                .name(metadata.getName())
                .instructions("")
                .toolNames(metadata.getToolNames())
                .resourcePaths(List.of())
                .build();
    }

    /**
     * 解析 YAML frontmatter（--- 之间的内容）
     */
    @SuppressWarnings("unchecked")
    Map<String, Object> parseFrontmatter(String content) {
        String trimmed = content.trim();
        if (!trimmed.startsWith(FRONTMATTER_DELIMITER)) {
            return null;
        }
        int end = trimmed.indexOf(FRONTMATTER_DELIMITER, FRONTMATTER_DELIMITER.length());
        if (end < 0) {
            return null;
        }
        String yamlContent = trimmed.substring(FRONTMATTER_DELIMITER.length(), end).trim();
        if (yamlContent.isBlank()) {
            return null;
        }
        return yaml.loadAs(yamlContent, Map.class);
    }

    /**
     * 提取 SKILL.md 的 Markdown 正文（frontmatter 之后的内容）
     */
    private String extractBody(String content) {
        String trimmed = content.trim();
        if (!trimmed.startsWith(FRONTMATTER_DELIMITER)) {
            return trimmed;
        }
        int end = trimmed.indexOf(FRONTMATTER_DELIMITER, FRONTMATTER_DELIMITER.length());
        if (end < 0) {
            return trimmed;
        }
        return trimmed.substring(end + FRONTMATTER_DELIMITER.length()).trim();
    }

    /**
     * 扫描技能目录下的 references/ 与 assets/ 子目录，收集相对技能目录的资源路径
     */
    private List<String> scanResources(SkillSource source, String skillDirRelative) {
        List<String> resources = new ArrayList<>();
        for (String subDir : RESOURCE_SUB_DIRS) {
            try {
                resources.addAll(source.listSubDirFiles(skillDirRelative, subDir));
            } catch (IOException e) {
                log.warn("[SkillLoader] 扫描资源目录失败: {}/{} ({})", skillDirRelative, subDir, source.describe(), e);
            }
        }
        return resources;
    }

    /** 相对路径的父目录；位于根目录时返回空串 */
    private static String parentDir(String relativePath) {
        int index = relativePath.lastIndexOf('/');
        return index < 0 ? "" : relativePath.substring(0, index);
    }

    private String getString(Map<String, Object> frontmatter, String key) {
        Object value = frontmatter.get(key);
        return value instanceof String ? (String) value : null;
    }

    private List<String> getStringList(Map<String, Object> frontmatter, String key) {
        Object value = frontmatter.get(key);
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                if (item instanceof String s) {
                    result.add(s);
                }
            }
            return result;
        }
        return null;
    }
}
