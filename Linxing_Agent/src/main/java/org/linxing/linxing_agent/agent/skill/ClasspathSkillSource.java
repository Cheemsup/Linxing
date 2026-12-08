package org.linxing.linxing_agent.agent.skill;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 基于 classpath 的技能来源，用于 Spring Boot fat jar 内
 * （{@code BOOT-INF/classes/skills}）读取技能文件。
 *
 * <p>fat jar 内的资源无法通过 {@code Resource.getFile()} 转为磁盘路径，
 * 只能用 {@link PathMatchingResourcePatternResolver} 枚举、用资源流读取。
 */
@Slf4j
public class ClasspathSkillSource implements SkillSource {

    private static final String SKILL_FILE_SUFFIX = ".md";

    private final String prefix;
    private final PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();

    /** 技能根目录的资源 URL，用于把条目 URL 反推成相对路径；解析失败为 null */
    private volatile String rootUrl;
    private volatile boolean rootUrlResolved = false;

    public ClasspathSkillSource(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public String describe() {
        return "classpath:" + prefix;
    }

    @Override
    public List<String> listSkillFiles() throws IOException {
        Resource[] resources = resolver.getResources(
                "classpath*:" + prefix + "/**/*" + SKILL_FILE_SUFFIX);
        List<String> result = new ArrayList<>(resources.length);
        for (Resource resource : resources) {
            String relative = relative(resource);
            if (relative != null) {
                result.add(relative);
            }
        }
        Collections.sort(result);
        return result;
    }

    @Override
    public List<String> listSubDirFiles(String skillDirRelative, String subDirName) throws IOException {
        String pattern = skillDirRelative == null || skillDirRelative.isBlank()
                ? prefix + "/" + subDirName + "/*"
                : prefix + "/" + skillDirRelative + "/" + subDirName + "/*";
        Resource[] resources = resolver.getResources("classpath*:" + pattern);
        String skillDirPrefix = skillDirRelative == null || skillDirRelative.isBlank()
                ? ""
                : skillDirRelative + "/";

        List<String> result = new ArrayList<>(resources.length);
        for (Resource resource : resources) {
            String full = relative(resource);
            // 只保留文件：跳过同名子目录（目录 URL 以 / 结尾），并剥掉技能目录前缀
            if (full == null || full.endsWith("/") || !full.startsWith(skillDirPrefix)) {
                continue;
            }
            result.add(full.substring(skillDirPrefix.length()));
        }
        Collections.sort(result);
        return result;
    }

    @Override
    public String readText(String relativePath) {
        if (relativePath == null || relativePath.isBlank() || relativePath.contains("..")) {
            return null;
        }
        ClassPathResource resource = new ClassPathResource(prefix + "/" + relativePath);
        if (!resource.exists()) {
            return null;
        }
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("[ClasspathSkillSource] 读取技能资源失败: {}", relativePath, e);
            return null;
        }
    }

    /**
     * 由资源 URL 反推相对技能根目录的路径。
     * <p>jar 内形如 {@code jar:file:/app.jar!/BOOT-INF/classes/skills/exam/exam.md}，
     * 开发态形如 {@code file:/.../target/classes/skills/exam/exam.md}。
     */
    private String relative(Resource resource) {
        String url;
        try {
            url = resource.getURL().toString();
        } catch (IOException e) {
            log.warn("[ClasspathSkillSource] 解析资源 URL 失败: {}", resource.getDescription(), e);
            return null;
        }
        String base = rootUrl();
        if (base != null && url.startsWith(base + "/")) {
            return url.substring(base.length() + 1);
        }
        // 兜底：按 "/{prefix}/" 截断；取最后一次出现，避开 jar 路径中同名的目录
        int index = url.lastIndexOf("/" + prefix + "/");
        if (index < 0) {
            log.warn("[ClasspathSkillSource] 无法从 URL 推导相对路径: {}", url);
            return null;
        }
        return url.substring(index + prefix.length() + 2);
    }

    /** 技能根目录的资源 URL（缓存；解析失败只尝试一次，避免每次扫描重复抛异常） */
    private String rootUrl() {
        if (!rootUrlResolved) {
            synchronized (this) {
                if (!rootUrlResolved) {
                    try {
                        rootUrl = resolver.getResource("classpath:" + prefix).getURL().toString();
                    } catch (IOException e) {
                        log.debug("[ClasspathSkillSource] 无法解析技能根目录 URL，回退到按前缀截断: {}", e.getMessage());
                        rootUrl = null;
                    }
                    rootUrlResolved = true;
                }
            }
        }
        return rootUrl;
    }
}
