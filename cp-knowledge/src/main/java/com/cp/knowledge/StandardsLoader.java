package com.cp.knowledge;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class StandardsLoader {
    private static final Logger LOGGER = System.getLogger(StandardsLoader.class.getName());
    private static final Pattern HEADING = Pattern.compile("^##\\h+(\\S+)(?:\\h+.*)?$");
    private final Path directory;

    public StandardsLoader() {
        this(Path.of("data", "standards"));
    }

    public StandardsLoader(Path directory) {
        this.directory = directory;
    }

    public List<ClauseChunk> load() {
        if (Files.notExists(directory)) {
            return List.of();
        }

        Map<String, ClauseChunk> chunks = new LinkedHashMap<>();
        try (var files = Files.list(directory)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".md"))
                    .filter(path -> !path.getFileName().toString().startsWith("_"))
                    .sorted()
                    .forEach(path -> loadFile(path, chunks));
        } catch (IOException | UncheckedIOException exception) {
            LOGGER.log(Level.WARNING, "无法读取标准目录 " + directory, exception);
        }
        return List.copyOf(chunks.values());
    }

    private static void loadFile(Path path, Map<String, ClauseChunk> chunks) {
        try {
            List<String> lines = Files.readAllLines(path);
            int headerEnd = headerEnd(lines);
            if (headerEnd < 0) {
                LOGGER.log(Level.WARNING, "缺少 YAML 头，跳过文件 {0}", path);
                return;
            }

            Map<String, String> meta = readMetadata(lines.subList(1, headerEnd));
            String std = meta.getOrDefault("std", "");
            if (std.isBlank()) {
                LOGGER.log(Level.WARNING, "缺少标准号，跳过文件 {0}", path);
                return;
            }

            String clause = null;
            int bodyStart = headerEnd + 1;
            for (int index = bodyStart; index < lines.size(); index++) {
                var heading = HEADING.matcher(lines.get(index));
                if (heading.matches()) {
                    addChunk(path, chunks, std, clause, lines.subList(bodyStart, index), meta);
                    clause = heading.group(1);
                    bodyStart = index + 1;
                }
            }
            addChunk(path, chunks, std, clause, lines.subList(bodyStart, lines.size()), meta);
        } catch (IOException | YAMLException exception) {
            LOGGER.log(Level.WARNING, "无法读取条款文件 " + path, exception);
        }
    }

    private static int headerEnd(List<String> lines) {
        if (lines.isEmpty() || !lines.get(0).replaceFirst("^\uFEFF", "").strip().equals("---")) {
            return -1;
        }
        for (int index = 1; index < lines.size(); index++) {
            if (lines.get(index).strip().equals("---")) {
                return index;
            }
        }
        return -1;
    }

    private static Map<String, String> readMetadata(List<String> lines) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Object header = yaml.load(String.join("\n", lines));
        Map<String, String> meta = new LinkedHashMap<>();
        if (header instanceof Map<?, ?> values) {
            values.forEach((key, value) -> {
                if (key instanceof String name && (value instanceof String
                        || value instanceof Number || value instanceof Boolean)) {
                    meta.put(name, value.toString().strip());
                }
            });
        }
        meta.put("verified", Boolean.toString(Boolean.parseBoolean(meta.get("verified"))));
        return Map.copyOf(meta);
    }

    private static void addChunk(Path path, Map<String, ClauseChunk> chunks, String std, String clause,
                                 List<String> lines, Map<String, String> meta) {
        if (clause == null || lines.isEmpty()) {
            return;
        }
        String section = lines.get(0).strip();
        String text = String.join("\n", lines.subList(1, lines.size())).strip();
        // 单行条款本身就是引用正文。
        if (text.isEmpty()) {
            text = section;
        }
        if (text.isEmpty()) {
            return;
        }
        String id = std + "#" + clause;
        if (chunks.putIfAbsent(id, new ClauseChunk(id, std, clause, section, text, meta)) != null) {
            LOGGER.log(Level.WARNING, "发现重复条款 {0}，跳过文件 {1} 中的重复项", id, path);
        }
    }
}
