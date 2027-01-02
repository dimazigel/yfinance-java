package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Records {@code /v1/finance/visualization} answers under src/test/resources/fixtures/calendar, with the
 * bodies {@code CalendarService} sends: {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --rerun --tests
 * '*CaptureCalendarFixtures'}; {@code CAPTURE_ONLY=<file stem>,…} limits it. The ranges lie in the past except
 * where an upcoming announcement is the point ({@code earnings_AAPL}, {@code earnings_multi}).
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureCalendarFixtures {

    private static final String EARNINGS = """
            "entityIdType": "sp_earnings",
              "includeFields": [
                "ticker", "companyshortname", "region", "eventtype", "startdatetime", "startdatetimetype", "dateisestimate",
                "epsestimate", "epsactual", "epssurprisepct", "fiscalyear", "quarter"
              ]""";
    private static final String SPLITS = """
            "entityIdType": "splits",
              "includeFields": ["ticker", "companyshortname", "startdatetime", "old_share_worth", "share_worth"]""";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void capture() throws Exception {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("earnings_AAPL", body(EARNINGS, symbols("AAPL")));
        cases.put("earnings_unknown", body(EARNINGS, symbols("NO_SUCH_SYMBOL_XYZ")));
        cases.put("earnings_multi", body(EARNINGS, and(
                symbols("AAPL", "TTE.PA", "VOD.L", "1299.HK", "RELIANCE.NS", "SPY", "NO_SUCH_SYMBOL_XYZ"),
                range("2026-06-01T00:00:00Z", "2027-07-01T00:00:00Z"))));
        // WINA, FSI, JBHT and others keep the announced row beside the report.
        cases.put("earnings_day", body(EARNINGS, and(range("2026-04-15T15:00:00Z", "2026-04-15T21:00:00Z"))));
        // 9553.SR (1 to 0) and SCCO.BA (1 to 1) on 3 November: ratios lost to rounding.
        cases.put("splits_days", body(SPLITS, and(range("2026-11-03T05:00:00Z", "2026-11-05T05:00:00Z"))));

        OkHttpClient client = YahooClientFactory.apiClient(EndpointConfig.production());
        Path out = Files.createDirectories(Path.of("src/test/resources/fixtures/calendar"));
        for (var entry : cases.entrySet()) {
            if (!CaptureFiles.only().isEmpty() && !CaptureFiles.only().contains(entry.getKey())) {
                continue;
            }
            var request = new Request.Builder()
                    .url("https://query1.finance.yahoo.com/v1/finance/visualization?lang=en-US&region=US")
                    .post(RequestBody.create(entry.getValue(), MediaType.get("application/json"))).build();
            try (Response response = client.newCall(request).execute()) {
                String answer = response.body().string();
                // A refused or HTML answer must not replace a good fixture.
                assertThat(response.isSuccessful() && answer.startsWith("{")).as("%s: %s", entry.getKey(), answer).isTrue();
                Files.writeString(out.resolve(entry.getKey() + ".json"), formatted(answer));
                System.out.printf("CAPTURE %s -> %d chars%n", entry.getKey(), answer.length());
            }
        }
    }

    /** The answer indented, with each row of its table on one line. */
    private static String formatted(String answer) {
        JsonNode root = MAPPER.readTree(answer);
        ObjectNode table = (ObjectNode) root.path("finance").path("result").path(0).path("documents").path(0);
        var rows = new ArrayList<String>();
        table.path("rows").forEach(row -> rows.add(" ".repeat(12) + MAPPER.writeValueAsString(row)));
        table.put("rows", "ROWS");
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root)
                .replace("\"ROWS\"", rows.isEmpty() ? "[]" : "[\n" + String.join(",\n", rows) + "\n" + " ".repeat(10) + "]") + "\n";
    }

    private static String body(String calendar, String query) {
        return """
                {
                  "sortType": "ASC",
                  "sortField": "startdatetime",
                  "size": 250,
                  "offset": 0,
                  %s,
                  "query": %s
                }
                """.formatted(calendar, query);
    }

    private static String and(String... operands) {
        return """
                {
                  "operator": "AND",
                  "operands": [
                    %s
                  ]
                }
                """.formatted(String.join(",", operands));
    }

    private static String range(String from, String to) {
        return """
                {
                  "operator": "GTE",
                  "operands": ["startdatetime", "%s"]
                },
                {
                  "operator": "LT",
                  "operands": ["startdatetime", "%s"]
                }
                """.formatted(from, to);
    }

    private static String symbols(String... symbols) {
        return """
                {
                  "operator": "OR",
                  "operands": [
                    %s
                  ]
                }
                """.formatted(Arrays.stream(symbols).map("""
                {
                  "operator": "EQ",
                  "operands": ["ticker", "%s"]
                }
                """::formatted).collect(Collectors.joining(",")));
    }
}
