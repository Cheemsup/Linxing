package org.linxing.linxing_agent.agent.skill;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;

import java.io.File;
import java.nio.file.Path;

/**
 * 技能来源选择器：决定本次运行从哪里加载技能文件。
 *
 * <p>优先级：
 * <ol>
 *   <li>{@code agent.skills.path} 显式配置 → 该文件系统目录</li>
 *   <li>classpath 下的 {@code skills} 能解析为真实目录（IDE / {@code spring-boot:run} / 解压运行）→ 文件系统</li>
 *   <li>否则（fat jar 内）→ classpath 资源流读取</li>
 * </ol>
 */
@Slf4j
public final class SkillSources {

    /** classpath 下的技能根目录名 */
    public static final String CLASSPATH_PREFIX = "skills";

    private SkillSources() {
    }

    public static SkillSource resolve(String configuredPath) {
        if (configuredPath != null && !configuredPath.isBlank()) {
            return new FileSystemSkillSource(Path.of(configuredPath.trim()));
        }
        try {
            File dir = new ClassPathResource(CLASSPATH_PREFIX).getFile();
            if (dir.isDirectory()) {
                return new FileSystemSkillSource(dir.toPath());
            }
        } catch (Exception e) {
            // fat jar 内 getFile() 必然失败（资源在 BOOT-INF/classes 内），改走资源流读取
            log.debug("[SkillSources] classpath:{} 无法解析为文件目录，改用资源流读取: {}",
                    CLASSPATH_PREFIX, e.getMessage());
        }
        return new ClasspathSkillSource(CLASSPATH_PREFIX);
    }
}
