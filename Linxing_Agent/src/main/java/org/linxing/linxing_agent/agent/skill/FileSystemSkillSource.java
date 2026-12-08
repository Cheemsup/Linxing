package org.linxing.linxing_agent.agent.skill;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * 基于文件系统的技能来源：{@code agent.skills.path} 配置目录，
 * 或开发态下可解析为真实目录的 classpath。
 */
public class FileSystemSkillSource implements SkillSource {

    private static final String SKILL_FILE_SUFFIX = ".md";

    private final Path root;

    public FileSystemSkillSource(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public String describe() {
        return "filesystem:" + root;
    }

    @Override
    public List<String> listSkillFiles() throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(SKILL_FILE_SUFFIX))
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    @Override
    public List<String> listSubDirFiles(String skillDirRelative, String subDirName) throws IOException {
        Path subDir = resolveInside(join(skillDirRelative, subDirName));
        if (subDir == null || !Files.isDirectory(subDir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(subDir)) {
            return stream.filter(Files::isRegularFile)
                    .map(p -> subDirName + "/" + p.getFileName())
                    .sorted()
                    .toList();
        }
    }

    @Override
    public String readText(String relativePath) throws IOException {
        Path file = resolveInside(relativePath);
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /** 拼接相对路径，任一侧为空时直接返回另一侧 */
    private static String join(String left, String right) {
        return left == null || left.isBlank() ? right : left + "/" + right;
    }

    /** 解析并拒绝越出根目录的路径（防 ../ 穿越） */
    private Path resolveInside(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return null;
        }
        Path resolved = root.resolve(relativePath).normalize();
        return resolved.startsWith(root) ? resolved : null;
    }
}
