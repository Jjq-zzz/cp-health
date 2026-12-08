package com.cp.business.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据文件路径解析。
 *
 * <p>配置里写的是相对路径（data/params.json），但运行方式不同，工作目录也不同：
 * <ul>
 *   <li>{@code java -jar cp-business/target/xxx.jar} 在仓库根目录启动；</li>
 *   <li>{@code mvn -pl cp-business spring-boot:run} 以模块目录为工作目录；</li>
 *   <li>IDE 里直接点运行，工作目录又可能是别的地方。</li>
 * </ul>
 *
 * <p>只按 user.dir 拼相对路径，换个启动方式就会报"找不到文件"，而且错误信息里只有一个路径，
 * 很难看出是工作目录的问题。这里改为：从当前工作目录逐级向上查找，命中即用，
 * 并在日志里打印最终解析出的绝对路径；都找不到时，把尝试过的路径全部列出来。
 *
 * <p>部署时建议用 {@code CP_DATA_DIR} 或绝对路径显式指定，避免依赖向上查找。
 */
final class DataPaths {
    private static final Logger LOGGER = LoggerFactory.getLogger(DataPaths.class);
    private static final int MAX_DEPTH = 6;

    private DataPaths() {
    }

    /** 解析一个必须存在的文件。 */
    static Path resolveFile(String configured) {
        return resolve(configured, false);
    }

    /** 解析一个必须存在的目录。 */
    static Path resolveDirectory(String configured) {
        return resolve(configured, true);
    }

    private static Path resolve(String configured, boolean directory) {
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("数据路径未配置");
        }
        Path candidate = Path.of(configured);
        List<Path> tried = new ArrayList<>();
        if (candidate.isAbsolute()) {
            tried.add(candidate);
            if (matches(candidate, directory)) {
                return candidate;
            }
        } else {
            Path base = Path.of("").toAbsolutePath();
            for (int depth = 0; base != null && depth < MAX_DEPTH; depth++) {
                Path resolved = base.resolve(configured).normalize();
                tried.add(resolved);
                if (matches(resolved, directory)) {
                    LOGGER.info("数据路径 {} 解析为 {}", configured, resolved);
                    return resolved;
                }
                base = base.getParent();
            }
        }
        throw new IllegalStateException(("找不到%s %s，已尝试：%s。"
                + "可在启动参数中指定绝对路径，或设置环境变量 CP_DATA_DIR 指向仓库的 data 目录。")
                .formatted(directory ? "数据目录" : "数据文件", configured, tried));
    }

    private static boolean matches(Path path, boolean directory) {
        return directory ? Files.isDirectory(path) : Files.isRegularFile(path);
    }
}
