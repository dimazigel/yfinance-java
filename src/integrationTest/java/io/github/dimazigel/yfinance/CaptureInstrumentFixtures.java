package io.github.dimazigel.yfinance;

import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import okhttp3.HttpUrl;
import okhttp3.Request;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Refreshes the real-response fixtures under src/test/resources/fixtures/instruments. Run on demand:
 * {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --rerun --tests '*CaptureInstrumentFixtures*'}
 * ({@code CAPTURE_ONLY=qs-unknown} records only the unknown-symbol quoteSummary answer, C9;
 * {@code CAPTURE_ONLY=qs-eps} records only {@code qs_eps_<SYM>.json}, the equity detail modules
 * plus the four methodology variants of the EPS modules, for {@link #EPS_SYMBOLS};
 * {@code CAPTURE_ONLY=qs-earnings} requests only the {@code earnings} module for {@link #EARNINGS_SYMBOLS}
 * and splices it, byte for byte, into the existing {@code qs_<SYM>.json} and {@code qs_eps_<SYM>.json},
 * so that no other captured value changes — those files are then the original capture plus the
 * {@code earnings} module of the later request;
 * {@code CAPTURE_ONLY=qs-corporate} records, for {@link #CORPORATE_SYMBOLS} or {@code CAPTURE_SYMBOLS},
 * the {@code corporateActions} module as {@code qs_corporate_<SYM>.json} and the v7 row taken in the same
 * pass as {@code v7_corporate_<SYM>.json}, and prints both {@code corporateActions} arrays).
 * Paced through the library's client; never use raw curl against Yahoo.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureInstrumentFixtures {

    static final List<String> SYMBOLS = List.of("AAPL", "PLUG", "BAC-PL", "005930.KS", "TTE.PA", "1299.HK", "SPY", "CSPX.L", "GLD",
            "VFIAX", "^GSPC", "BTC-USD", "EURUSD=X", "ES=F", "RIDE", "TSLA", "APC.SG");
    static final String MODULES = "assetProfile,summaryProfile,summaryDetail,quoteType,price,financialData,defaultKeyStatistics,"
            + "calendarEvents,secFilings,recommendationTrend,upgradeDowngradeHistory,earningsTrend,earningsHistory,"
            + "majorHoldersBreakdown,institutionOwnership,fundOwnership,insiderHolders,insiderTransactions,"
            + "netSharePurchaseActivity,fundProfile,topHoldings,fundPerformance,earnings";

    /** C9's case id; {@code CAPTURE_ONLY=qs-unknown} records only it, as {@code qs-unknown.<status>.<ext>}. */
    static final String UNKNOWN_CASE = "qs-unknown";

    /** {@code CAPTURE_ONLY=qs-eps} records only the EPS methodology captures. */
    static final String EPS_CASE = "qs-eps";

    /** A GAAP-default and a non-GAAP-default equity. */
    static final List<String> EPS_SYMBOLS = List.of("AAPL", "TTE.PA");

    /** The methodology variants of {@code earningsTrend} / {@code earningsHistory} (upstream PR 2999). */
    static final String EPS_VARIANTS = "earningsTrendGaap,earningsTrendNonGaap,earningsHistoryGaap,earningsHistoryNonGaap";

    /** {@code CAPTURE_ONLY=qs-earnings} adds only the {@code earnings} module to the equity captures. */
    static final String EARNINGS_CASE = "qs-earnings";

    /** The captured equities (RIDE, delisted, was captured as quoteType {@code NONE}, not an equity). */
    static final List<String> EARNINGS_SYMBOLS = List.of("AAPL", "PLUG", "BAC-PL", "005930.KS", "TTE.PA", "1299.HK", "TSLA");

    /** {@code CAPTURE_ONLY=qs-corporate} records only the announced corporate actions (yfinance#3073). */
    static final String CORPORATE_CASE = "qs-corporate";

    /**
     * The captured announced actions: a New York (MAIN) and a Tokyo (2914.T) ex-date, and an equity with
     * none (AAPL). Found on 2026-12-07 by probing 57 equities, ETFs and mutual funds with
     * {@code CAPTURE_SYMBOLS}: only equities carried an action, all of them dividends — no split.
     */
    static final List<String> CORPORATE_SYMBOLS = List.of("MAIN", "2914.T", "AAPL");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String RESULT_PREFIX = "{\"quoteSummary\":{\"result\":[{";
    private static final String RESULT_SUFFIX = "}],\"error\":null}}";

    @Test
    void capture() throws Exception {
        var client = YahooClientFactory.apiClient(EndpointConfig.production());
        var out = Path.of("src/test/resources/fixtures/instruments");
        Files.createDirectories(out);
        // C9 (2.0 design D19): recorded with its status, and alone, so no committed capture is rewritten.
        if (CaptureFiles.only().contains(UNKNOWN_CASE)) {
            CaptureFiles.write(out, UNKNOWN_CASE,
                    CaptureFiles.fetch(client, new Request.Builder().url(quoteSummary("NO_SUCH_SYMBOL_XYZ")).build()));
            return;
        }
        // The default and variant EPS modules in one request, so one capture serves either methodology.
        if (CaptureFiles.only().contains(EPS_CASE)) {
            for (String symbol : EPS_SYMBOLS) {
                try (var resp = client.newCall(new Request.Builder()
                        .url(quoteSummary(symbol, MODULES + "," + EPS_VARIANTS)).build()).execute()) {
                    Files.writeString(out.resolve("qs_eps_" + symbol.replaceAll("[^A-Za-z0-9]", "_") + ".json"),
                            resp.body().string());
                }
                Thread.sleep(400);
            }
            return;
        }
        if (CaptureFiles.only().contains(EARNINGS_CASE)) {
            for (String symbol : EARNINGS_SYMBOLS) {
                String safe = symbol.replaceAll("[^A-Za-z0-9]", "_");
                var answer = CaptureFiles.fetch(client, new Request.Builder().url(quoteSummary(symbol, "earnings")).build());
                String body = new String(answer.body(), StandardCharsets.UTF_8);
                System.out.printf("%s earnings: HTTP %d, %d bytes%n", symbol, answer.status(), answer.body().length);
                if (answer.status() == 200 && body.startsWith(RESULT_PREFIX + "\"earnings\":") && body.endsWith(RESULT_SUFFIX)) {
                    String module = body.substring(RESULT_PREFIX.length(), body.length() - RESULT_SUFFIX.length());
                    for (Path file : List.of(out.resolve("qs_" + safe + ".json"), out.resolve("qs_eps_" + safe + ".json"))) {
                        if (Files.exists(file)) {
                            splice(file, module);
                        }
                    }
                } else {
                    System.out.printf("%s: no earnings module spliced; body starts %s%n", symbol,
                            body.substring(0, Math.min(200, body.length())));
                }
                Thread.sleep(400);
            }
            return;
        }
        if (CaptureFiles.only().contains(CORPORATE_CASE)) {
            String named = System.getenv("CAPTURE_SYMBOLS");
            for (String symbol : named == null || named.isBlank() ? CORPORATE_SYMBOLS : List.of(named.split(","))) {
                String safe = symbol.replaceAll("[^A-Za-z0-9]", "_");
                var v7 = HttpUrl.get("https://query1.finance.yahoo.com/v7/finance/quote").newBuilder()
                        .addQueryParameter("symbols", symbol).addQueryParameter("formatted", "false").build();
                var row = CaptureFiles.fetch(client, new Request.Builder().url(v7).build());
                var module = CaptureFiles.fetch(client, new Request.Builder().url(quoteSummary(symbol, "corporateActions")).build());
                Files.write(out.resolve("v7_corporate_" + safe + ".json"), row.body());
                Files.write(out.resolve("qs_corporate_" + safe + ".json"), module.body());
                System.out.printf("%s v7 HTTP %d: %s%n", symbol, row.status(),
                        JSON.readTree(row.body()).path("quoteResponse").path("result").path(0).path("corporateActions"));
                System.out.printf("%s qs HTTP %d: %s%n", symbol, module.status(),
                        JSON.readTree(module.body()).path("quoteSummary").path("result").path(0).path("corporateActions"));
                Thread.sleep(400);
            }
            return;
        }
        // CAPTURE_SYMBOLS=1299.HK,AAPL captures just those; refreshing every symbol rewrites the
        // values a good many tests assert on.
        String only = System.getenv("CAPTURE_SYMBOLS");
        List<String> symbols = only == null || only.isBlank() ? SYMBOLS : List.of(only.split(","));
        for (String symbol : symbols) {
            String safe = symbol.replaceAll("[^A-Za-z0-9]", "_");
            var v7 = HttpUrl.get("https://query1.finance.yahoo.com/v7/finance/quote").newBuilder()
                    .addQueryParameter("symbols", symbol).addQueryParameter("formatted", "false").build();
            try (var resp = client.newCall(new Request.Builder().url(v7).build()).execute()) {
                Files.writeString(out.resolve("v7_" + safe + ".json"), resp.body().string());
            }
            try (var resp = client.newCall(new Request.Builder().url(quoteSummary(symbol)).build()).execute()) {
                Files.writeString(out.resolve("qs_" + safe + ".json"), resp.body().string()); // 404 bodies are captured too
            }
            Thread.sleep(400);
        }
    }

    /** Inserts {@code "earnings":{…}} as the first key of {@code file}'s {@code result[0]}, leaving every other byte as captured. */
    private static void splice(Path file, String earningsMember) throws Exception {
        String captured = Files.readString(file);
        if (!captured.startsWith(RESULT_PREFIX)) {
            throw new IllegalStateException(file + " does not start with " + RESULT_PREFIX);
        }
        if (JSON.readTree(captured).path("quoteSummary").path("result").path(0).has("earnings")) {
            throw new IllegalStateException(file + " already holds an earnings module");
        }
        Files.writeString(file, RESULT_PREFIX + earningsMember + "," + captured.substring(RESULT_PREFIX.length()));
    }

    private static HttpUrl quoteSummary(String symbol) {
        return quoteSummary(symbol, MODULES);
    }

    private static HttpUrl quoteSummary(String symbol, String modules) {
        return HttpUrl.get("https://query1.finance.yahoo.com/v10/finance/quoteSummary/" + symbol).newBuilder()
                .addQueryParameter("modules", modules).addQueryParameter("formatted", "false")
                .addQueryParameter("corsDomain", "finance.yahoo.com").build();
    }
}
