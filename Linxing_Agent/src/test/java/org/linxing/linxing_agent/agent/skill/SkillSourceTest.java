package org.linxing.linxing_agent.agent.skill;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 技能加载单测：验证文件系统来源与 classpath 来源行为一致。
 *
 * <p>回归目标：历史上 {@code SkillRegistry} 用 {@code Resource.getFile()} 定位技能目录，
 * 在 Spring Boot fat jar 内必然失败并静默回退到不存在的相对路径，导致技能全部丢失且不报错。
 * 现在两种来源都必须能扫描出同一批技能、解析出同样的资源清单。
 */
class SkillSourceTest {

    private final SkillLoader loader = new SkillLoader();

    /** 测试运行在 target/classes 上，资源目录可解析为真实目录 */
    private static SkillSource filesystemSource() throws Exception {
        File dir = new ClassPathResource(SkillSources.CLASSPATH_PREFIX).getFile();
        return new FileSystemSkillSource(dir.toPath());
    }

    private static SkillSource classpathSource() {
        return new ClasspathSkillSource(SkillSources.CLASSPATH_PREFIX);
    }

    @Test
    @DisplayName("两种来源扫描出的技能集合一致，且包含 exam 与 study-plan")
    void bothSources_shouldScanSameSkills() throws Exception {
        List<SkillMetadata> fs = loader.scanAllMetadata(filesystemSource());
        List<SkillMetadata> cp = loader.scanAllMetadata(classpathSource());

        assertThat(fs).extracting(SkillMetadata::getName)
                .containsExactlyInAnyOrder("exam", "study_plan");
        assertThat(cp).extracting(SkillMetadata::getName)
                .containsExactlyInAnyOrder("exam", "study_plan");
        assertThat(cp).extracting(SkillMetadata::getSkillRelativePath)
                .isEqualTo(fs.stream().map(SkillMetadata::getSkillRelativePath).toList());
    }

    @Test
    @DisplayName("技能元数据：display_name 与 tool_names 正确解析")
    void metadata_shouldParseFrontmatterFields() throws Exception {
        SkillMetadata exam = findByName(loader.scanAllMetadata(classpathSource()), "exam");

        assertThat(exam.getDisplayName()).isEqualTo("知识测验出题");
        assertThat(exam.getToolNames()).contains("search_knowledge_base", "web_search", "save_exam");
        assertThat(exam.getSkillRelativePath()).isEqualTo("exam/exam.md");
        assertThat(exam.getSkillDirRelative()).isEqualTo("exam");
    }

    @Test
    @DisplayName("Phase 2：正文不含 frontmatter，且列出 references 资源")
    void loadInstructions_shouldExtractBodyAndListResources() throws Exception {
        SkillMetadata exam = findByName(loader.scanAllMetadata(classpathSource()), "exam");

        SkillInstructions instructions = loader.loadInstructions(exam, classpathSource());

        // frontmatter 已被剥离，正文从标题开始（正文内部仍可能含 Markdown 分隔线）
        assertThat(instructions.getInstructions()).startsWith("# 知识测验技能");
        assertThat(instructions.getInstructions()).doesNotContain("name: exam");
        assertThat(instructions.getResourcePaths()).contains("references/question-types.md");
    }

    @Test
    @DisplayName("Phase 3：按相对技能目录的路径读取资源文件")
    void loadResource_shouldReadReferenceFile() throws Exception {
        SkillMetadata exam = findByName(loader.scanAllMetadata(classpathSource()), "exam");

        String content = loader.loadResource(exam, "references/question-types.md", classpathSource());

        assertThat(content).isNotNull();
        assertThat(content).isNotBlank();
    }

    @Test
    @DisplayName("越界路径读取返回 null（防 ../ 穿越）")
    void loadResource_shouldRejectTraversal() throws Exception {
        SkillMetadata exam = findByName(loader.scanAllMetadata(classpathSource()), "exam");

        assertThat(loader.loadResource(exam, "../../pom.xml", classpathSource())).isNull();
    }

    private static SkillMetadata findByName(List<SkillMetadata> list, String name) {
        return list.stream()
                .filter(m -> name.equals(m.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到技能: " + name));
    }
}
