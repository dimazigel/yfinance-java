package io.github.dimazigel.yfinance;

import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records the timeseries answers behind the December 2026 statement drift: since early December
 * Yahoo answers {@code <freq>TotalRevenue} (and the market-cap, enterprise-value, forward-P/E and
 * PEG valuation series) with meta but no values, and finance.yahoo.com reads revenue from the coded
 * series {@code EQT07_12M}/{@code EQT07_3M}/{@code EQT07_TTM} instead.
 *
 * <p>{@code timeseries_revenue_coded_<sym>.json} asks for the three coded series together with the
 * old revenue keys and two controls (net income and operating revenue), so one file shows both
 * shapes side by side; {@code timeseries_valuation_<freq>_aapl_2026-12.json} is the library's
 * valuation request as Yahoo answers it now. Run on demand:
 * {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --tests '*CaptureStatementFixtures*'};
 * {@code CAPTURE_ONLY=<file stem>,…} limits it to the named files. Paced through the library's
 * client; never use raw curl against Yahoo.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureStatementFixtures {

    private static final String REVENUE_KEYS = String.join(",",
            "EQT07_12M", "EQT07_3M", "EQT07_TTM",
            "annualTotalRevenue", "quarterlyTotalRevenue", "trailingTotalRevenue",
            "annualNetIncome", "quarterlyNetIncome", "trailingNetIncome",
            "annualOperatingRevenue", "quarterlyOperatingRevenue", "trailingOperatingRevenue");

    private static final List<String> MEASURES = List.of(
            "MarketCap", "EnterpriseValue", "PeRatio", "ForwardPeRatio", "PegRatio", "PsRatio", "PbRatio",
            "EnterprisesValueRevenueRatio", "EnterprisesValueEBITDARatio");

    private static final long PERIOD_START = LocalDate.of(2016, 12, 31).atStartOfDay(ZoneOffset.UTC).toEpochSecond();

    @Test
    void capture() throws Exception {
        var client = YahooClientFactory.apiClient(EndpointConfig.production());

        capture("timeseries_revenue_coded_aapl", () -> fetch(client, "AAPL", REVENUE_KEYS));
        capture("timeseries_revenue_coded_tte_pa", () -> fetch(client, "TTE.PA", REVENUE_KEYS));
        capture("timeseries_revenue_coded_jpm", () -> fetch(client, "JPM", REVENUE_KEYS));
        // The page's own parameters: padTimeSeries aligns every series on the union of dates with nulls.
        capture("timeseries_revenue_coded_padded_aapl", () -> fetch(client, "AAPL", REVENUE_KEYS, true));
        capture("timeseries_valuation_quarterly_aapl_2026-12", () -> fetch(client, "AAPL", valuationKeys("quarterly")));
        capture("timeseries_valuation_annual_aapl_2026-12", () -> fetch(client, "AAPL", valuationKeys("annual")));
    }

    private interface Fetch {
        String get() throws IOException;
    }

    private static void capture(String name, Fetch fetch) throws Exception {
        String only = System.getenv("CAPTURE_ONLY");
        if (only != null && !only.isBlank() && !List.of(only.split(",")).contains(name)) {
            return;
        }
        write(JsonMapper.builder().build(), Path.of("src/test/resources/fixtures").resolve(name + ".json"), fetch.get());
        Thread.sleep(500);
    }

    private static String valuationKeys(String prefix) {
        return String.join(",", MEASURES.stream().map(measure -> prefix + measure).toList());
    }

    private static String fetch(OkHttpClient client, String symbol, String type) throws IOException {
        return fetch(client, symbol, type, false);
    }

    private static String fetch(OkHttpClient client, String symbol, String type, boolean padded) throws IOException {
        var builder = HttpUrl.get("https://query2.finance.yahoo.com/ws/fundamentals-timeseries/v1/finance/timeseries").newBuilder()
                .addPathSegment(symbol);
        if (padded) {
            builder.addQueryParameter("merge", "false").addQueryParameter("padTimeSeries", "true")
                    .addQueryParameter("lang", "en-US").addQueryParameter("region", "US");
        }
        var url = builder
                .addQueryParameter("type", type)
                .addQueryParameter("period1", String.valueOf(PERIOD_START))
                .addQueryParameter("period2", String.valueOf(Instant.now().getEpochSecond()))
                .build();
        try (var response = client.newCall(new Request.Builder().url(url).build()).execute()) {
            String body = Objects.requireNonNull(response.body(), "response body").string();
            System.out.printf("%s -> HTTP %d, %d chars%n", symbol, response.code(), body.length());
            return body;
        }
    }

    /** Pretty-prints JSON; a body that is not JSON is written as received so the failure is inspectable. */
    private static void write(JsonMapper mapper, Path file, String body) throws IOException {
        String text;
        try {
            text = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(mapper.readTree(body));
        } catch (RuntimeException notJson) {
            text = body;
        }
        Files.writeString(file, text);
    }
}
