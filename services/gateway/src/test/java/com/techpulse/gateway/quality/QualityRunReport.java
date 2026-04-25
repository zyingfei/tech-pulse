package com.techpulse.gateway.quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

public final class QualityRunReport {
    private static final ObjectMapper JSON =
            new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private QualityRunReport() {}

    public static void write(
            String suiteName,
            String owner,
            int tier,
            String command,
            Map<String, Object> metrics,
            List<Map<String, Object>> regressions,
            Path output)
            throws IOException {
        write(
                suiteName,
                owner,
                tier,
                command,
                metrics,
                regressions.isEmpty() ? "pass" : "fail",
                regressions,
                output);
    }

    public static void write(
            String suiteName,
            String owner,
            int tier,
            String command,
            Map<String, Object> metrics,
            String status,
            List<Map<String, Object>> regressions,
            Path output)
            throws IOException {
        Files.createDirectories(output.getParent());
        Map<String, Object> suite =
                Map.of(
                        "name", suiteName,
                        "owner", owner,
                        "tier", tier,
                        "command", command,
                        "status", status,
                        "metrics", metrics,
                        "regressions", regressions,
                        "artifacts",
                                List.of(
                                        Map.of(
                                                "path",
                                                output.toString(),
                                                "kind",
                                                "quality-run")));
        Map<String, Object> report =
                Map.of(
                        "schemaVersion", "quality-run/v1",
                        "runId", runId(suiteName),
                        "generatedAt",
                                OffsetDateTime.now(ZoneOffset.UTC)
                                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                        "artifactVersions", Map.of(),
                        "suites", List.of(suite),
                        "regressions", regressions,
                        "decision",
                                Map.of(
                                        "verdict", "fail".equals(status) ? "reject" : "promote",
                                        "reasons",
                                                reasons(status, regressions)));
        JSON.writeValue(output.toFile(), report);
    }

    private static List<String> reasons(
            String status, List<Map<String, Object>> regressions) {
        if ("fail".equals(status)) {
            return List.of(regressions.size() + " regression(s) detected");
        }
        if ("warn".equals(status)) {
            return regressions.isEmpty()
                    ? List.of("suite completed with warnings")
                    : List.of(regressions.size() + " warning(s) detected");
        }
        return regressions.isEmpty()
                ? List.of("all suites passed")
                : List.of(regressions.size() + " non-blocking warning(s) recorded");
    }

    public static Path reportPath(String fileName) {
        return repoRoot().resolve("build").resolve("quality-reports").resolve(fileName);
    }

    public static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("quality").resolve("registry.yaml"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Could not locate repository root from user.dir");
    }

    private static String runId(String suiteName) {
        return suiteName
                + "-"
                + OffsetDateTime.now(ZoneOffset.UTC)
                        .format(DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'"));
    }
}
