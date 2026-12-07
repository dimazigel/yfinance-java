package io.github.dimazigel.yfinance;

import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import okhttp3.HttpUrl;
import okhttp3.Request;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Refreshes the real-response fixtures under src/test/resources/fixtures/instruments. Run on demand:
 * {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --rerun --tests '*CaptureInstrumentFixtures*'}
 * ({@code CAPTURE_ONLY=qs-unknown} records only the unknown-symbol quoteSummary answer, C9;
 * {@code CAPTURE_ONLY=qs-eps} records only {@code qs_eps_<SYM>.json}, the equity detail modules
 * plus the four methodology variants of the EPS modules, for {@link #EPS_SYMBOLS}).
 * Paced through the library's client; never use raw curl against Yahoo.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureInstrumentFixtures {

    static final List<String> SYMBOLS = List.of("AAPL", "PLUG", "BAC-PL", "005930.KS", "TTE.PA", "1299.HK", "SPY", "CSPX.L", "GLD",
            "VFIAX", "^GSPC", "BTC-USD", "EURUSD=X", "ES=F", "RIDE", "TSLA");
    static final String MODULES = "assetProfile,summaryProfile,summaryDetail,quoteType,price,financialData,defaultKeyStatistics,"
            + "calendarEvents,secFilings,recommendationTrend,upgradeDowngradeHistory,earningsTrend,earningsHistory,"
            + "majorHoldersBreakdown,institutionOwnership,fundOwnership,insiderHolders,insiderTransactions,"
            + "netSharePurchaseActivity,fundProfile,topHoldings,fundPerformance";

    /** C9's case id; {@code CAPTURE_ONLY=qs-unknown} records only it, as {@code qs-unknown.<status>.<ext>}. */
    static final String UNKNOWN_CASE = "qs-unknown";

    /** {@code CAPTURE_ONLY=qs-eps} records only the EPS methodology captures. */
    static final String EPS_CASE = "qs-eps";

    /** A GAAP-default and a non-GAAP-default equity. */
    static final List<String> EPS_SYMBOLS = List.of("AAPL", "TTE.PA");

    /** The methodology variants of {@code earningsTrend} / {@code earningsHistory} (upstream PR 2999). */
    static final String EPS_VARIANTS = "earningsTrendGaap,earningsTrendNonGaap,earningsHistoryGaap,earningsHistoryNonGaap";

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

    private static HttpUrl quoteSummary(String symbol) {
        return quoteSummary(symbol, MODULES);
    }

    private static HttpUrl quoteSummary(String symbol, String modules) {
        return HttpUrl.get("https://query1.finance.yahoo.com/v10/finance/quoteSummary/" + symbol).newBuilder()
                .addQueryParameter("modules", modules).addQueryParameter("formatted", "false")
                .addQueryParameter("corsDomain", "finance.yahoo.com").build();
    }
}
