package org.linxing.linxing_agent.agent.skill;

import java.io.IOException;
import java.util.List;

/**
 * 技能文件来源抽象。
 *
 * <p>统一三种运行形态下的读取方式，上层只使用「相对技能根目录的路径」：
 * <ul>
 *   <li>外部目录：{@code agent.skills.path} 指定的文件系统目录（容器部署、自定义技能包）</li>
 *   <li>开发态：{@code target/classes/skills} 等可解析为真实目录的 classpath</li>
 *   <li>fat jar：{@code BOOT-INF/classes/skills}，无法用 {@code Resource.getFile()} 访问，只能按资源流读取</li>
 * </ul>
 *
 * <p>相对路径统一用 {@code /} 分隔，如 {@code exam/exam.md}。
 */
public interface SkillSource {

    /** 来源描述，仅用于启动日志与排障 */
    String describe();

    /**
     * 递归列出技能根目录下所有 .md 文件的相对路径（如 {@code exam/exam.md}）。
     */
    List<String> listSkillFiles() throws IOException;

    /**
     * 列出某个技能目录下指定子目录中的文件，返回相对**技能目录**的路径
     * （如 {@code references/question-types.md}）。
     *
     * @param skillDirRelative 技能所在目录相对技能根目录的路径，根目录下的技能传空串
     * @param subDirName       子目录名，如 {@code references} / {@code assets}
     */
    List<String> listSubDirFiles(String skillDirRelative, String subDirName) throws IOException;

    /**
     * 按相对技能根目录的路径读取文本。
     *
     * @return 文件不存在时返回 null
     */
    String readText(String relativePath) throws IOException;
}
