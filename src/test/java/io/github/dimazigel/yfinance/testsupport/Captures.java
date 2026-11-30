package io.github.dimazigel.yfinance.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import okhttp3.mockwebserver.MockResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real Yahoo answers recorded with their HTTP status as {@code <case>.<status>.json} (or {@code .html}
 * when the body is not JSON) by {@code CaptureChartFixtures}, {@code CaptureOptionFixtures} and
 * {@code CaptureInstrumentFixtures}. Tests load these captures only through this class, never by
 * file name, so a re-capture that changes the status needs no test edit.
 */
public final class Captures {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Captures() {}

    /** A chart capture (C1-C7, C10-C15) from {@code fixtures/chart/}. */
    public static Capture chart(String caseId) {
        return load("chart", caseId);
    }

    /** An options capture (C8) from {@code fixtures/options/}. */
    public static Capture options(String caseId) {
        return load("options", caseId);
    }

    /** A quoteSummary capture (C9) from {@code fixtures/instruments/}. */
    public static Capture quoteSummary(String caseId) {
        return load("instruments", caseId);
    }

    private static Capture load(String dir, String caseId) {
        Pattern name = Pattern.compile(Pattern.quote(caseId) + "\\.(\\d{3})\\.(json|html)");
        Path directory = directory(dir);
        List<Path> matches;
        try (Stream<Path> files = Files.list(directory)) {
            matches = files.filter(f -> name.matcher(f.getFileName().toString()).matches()).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (matches.size() != 1) {
            throw new AssertionError(matches.isEmpty()
                    ? "no capture for " + caseId + " in fixtures/" + dir
                    : "more than one capture for " + caseId + " in fixtures/" + dir + ": " + matches);
        }
        String file = matches.getFirst().getFileName().toString();
        Matcher m = name.matcher(file);
        if (!m.matches()) {
            throw new IllegalStateException(file);
        }
        return new Capture(dir + "/" + file, Integer.parseInt(m.group(1)), Fixtures.load(dir + "/" + file));
    }

    private static Path directory(String dir) {
        var url = Captures.class.getResource("/fixtures/" + dir);
        if (url == null) {
            throw new AssertionError("no fixtures/" + dir + " on the test classpath");
        }
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * One recorded answer.
     *
     * @param file the fixture path under {@code fixtures/}, e.g. {@code chart/unknown.404.json}
     * @param status the HTTP status Yahoo answered with
     * @param body the body exactly as Yahoo sent it
     */
    public record Capture(String file, int status, String body) {

        /** The recorded status and body, typed {@code text/html} when the capture is not JSON. */
        public MockResponse response() {
            return new MockResponse()
                    .setResponseCode(status)
                    .setHeader("Content-Type", file.endsWith(".html") ? "text/html" : "application/json")
                    .setBody(body);
        }

        /** The body as a JSON tree. */
        public JsonNode json() {
            return JSON.readTree(body);
        }
    }
}
