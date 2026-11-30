package io.github.dimazigel.yfinance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records one Yahoo answer as {@code <case>.<status>.json}, or {@code .html} when the body is not JSON
 * (an HTML page, or plain text such as the misroute's {@code Not Found}), the way
 * {@code testsupport.Captures} reads it back. The body is written byte for byte as it came off the
 * wire (no re-printing), and every other {@code <case>.*} file is deleted first, so a re-capture that
 * changes the status never leaves two files for one case. Shared by the chart, option (C8) and
 * quoteSummary (C9) captures.
 */
final class CaptureFiles {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private CaptureFiles() {}

    /** The status and wire body of one answer. */
    record Answer(int status, byte[] body) {

        /** Whether the body parses as JSON; anything else is recorded as {@code .html}. */
        boolean isJson() {
            try {
                JSON.readTree(body);
                return true;
            } catch (JacksonException e) {
                return false;
            }
        }
    }

    /** Sends {@code request} through {@code client} and returns its status and raw body. */
    static Answer fetch(OkHttpClient client, Request request) throws IOException {
        try (var response = client.newCall(request).execute()) {
            return new Answer(response.code(), response.body().bytes());
        }
    }

    /** Writes {@code answer} as {@code dir/<caseId>.<status>.<ext>} and returns the file. */
    static Path write(Path dir, String caseId, Answer answer) throws IOException {
        Files.createDirectories(dir);
        List<Path> stale;
        try (Stream<Path> files = Files.list(dir)) {
            stale = files.filter(f -> f.getFileName().toString().startsWith(caseId + ".")).toList();
        }
        for (Path old : stale) {
            Files.delete(old);
        }
        Path file = dir.resolve(caseId + "." + answer.status() + (answer.isJson() ? ".json" : ".html"));
        Files.write(file, answer.body());
        return file;
    }

    /** The case ids {@code CAPTURE_ONLY} names, empty when it is unset. */
    static List<String> only() {
        String only = System.getenv("CAPTURE_ONLY");
        return only == null || only.isBlank() ? List.of() : Stream.of(only.split(",")).map(String::strip).toList();
    }
}
