package tech.sugishun.hayate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Stable analysis settings do not inject Environment. Resolve files once, at factory creation. */
final class AnalysisFiles {
    private AnalysisFiles() {}

    static List<String> load(String setting, List<String> inline, String file) {
        if (file.isEmpty()) return inline;
        if (!inline.isEmpty()) throw new IllegalArgumentException("Specify either inline " + setting + " or its file");
        Path relative = Path.of(file);
        if (relative.isAbsolute() || relative.normalize().startsWith(".."))
            throw new IllegalArgumentException(setting + " requires a path relative to the config directory");
        String config = System.getProperty("es.path.conf");
        if (config == null) config = System.getenv("ES_PATH_CONF");
        if (config == null && System.getProperty("es.path.home") != null)
            config = Path.of(System.getProperty("es.path.home"), "config").toString();
        if (config == null || config.isBlank())
            throw new IllegalArgumentException("Set ES_PATH_CONF to use " + setting + " files");
        try {
            Path root = Path.of(config).toRealPath();
            Path source = root.resolve(relative.normalize()).toRealPath();
            if (!source.startsWith(root) || !Files.isRegularFile(source))
                throw new IllegalArgumentException("Invalid config file for " + setting);
            List<String> lines = Files.readAllLines(source);
            // The dictionary parser needs TSV delimiters, hashtag surfaces and original line numbers.
            if (setting.equals("user_dictionary_rules")) return lines;
            return lines.stream().map(line -> line.replaceFirst("^\uFEFF", "").strip())
                .filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot load " + setting + " file " + file, e);
        }
    }
}
