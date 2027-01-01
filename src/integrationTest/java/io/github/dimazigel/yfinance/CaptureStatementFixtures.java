package io.github.dimazigel.yfinance;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import io.github.dimazigel.yfinance.internal.mapper.ValuationMapper;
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
 * Records the timeseries answers behind the December 2026 statement drift: Yahoo answers
 * {@code <freq>TotalRevenue}, the EPS, average-share and dividend-per-share rows (and the
 * market-cap, enterprise-value, forward-P/E and PEG valuation series) with meta but no values, and
 * finance.yahoo.com reads those rows from coded series ({@code EQ2CG_12M}, {@code EQ4P8_3M}, …).
 *
 * <p>{@code timeseries_income_coded_<sym>.json} (AAPL, JPM, TTE.PA, KO, and AAPL padded) asks for
 * every code at every frequency together with the named keys and two controls (net income and
 * operating revenue), so one file shows both shapes side by side; {@code CAPTURE_ONLY=probe-empty}
 * prints every library key Yahoo answers empty for AAPL and JPM; {@code timeseries_valuation_<freq>_aapl_2026-12.json} is the library's
 * valuation request as Yahoo answers it now. Run on demand:
 * {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --tests '*CaptureStatementFixtures*'};
 * {@code CAPTURE_ONLY=<file stem>,…} limits it to the named files. Paced through the library's
 * client; never use raw curl against Yahoo.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureStatementFixtures {

    /**
     * The codes of the income rows Yahoo answers empty under their names, and {@code EQT07}, the
     * revenue code the library read before: it is {@code OperatingRevenue}, which for a bank is not
     * the reported revenue.
     */
    private static final List<String> INCOME_CODES = List.of("EQ2CG", "EQT07", "EQ4P8", "EQBQ4", "EQAFC", "EQEZO", "EQNN0");

    /** The named rows of those codes, plus two controls that still have values: net and operating revenue. */
    private static final List<String> INCOME_NAMES = List.of("TotalRevenue", "DilutedEPS", "BasicEPS",
            "DilutedAverageShares", "BasicAverageShares", "DividendPerShare", "NetIncome", "OperatingRevenue");

    private static final List<String> MEASURES = List.of(
            "MarketCap", "EnterpriseValue", "PeRatio", "ForwardPeRatio", "PegRatio", "PsRatio", "PbRatio",
            "EnterprisesValueRevenueRatio", "EnterprisesValueEBITDARatio");

    private static final long PERIOD_START = LocalDate.of(2016, 12, 31).atStartOfDay(ZoneOffset.UTC).toEpochSecond();

    @Test
    void capture() throws Exception {
        var client = YahooClientFactory.apiClient(EndpointConfig.production());

        // The page's own parameters: padTimeSeries aligns every series on the union of dates with nulls.
        capture("timeseries_income_coded_padded_aapl", () -> fetch(client, "AAPL", incomeCodedKeys(), true));
        for (String symbol : List.of("AAPL", "JPM", "TTE.PA", "KO")) {
            capture("timeseries_income_coded_" + symbol.toLowerCase(java.util.Locale.ROOT).replace('.', '_'),
                    () -> fetch(client, symbol, incomeCodedKeys()));
        }
        for (String symbol : List.of("MU", "BAC")) {
            if (onlyNames("timeseries_gaps_" + symbol.toLowerCase(java.util.Locale.ROOT))) {
                capture("timeseries_gaps_" + symbol.toLowerCase(java.util.Locale.ROOT), () -> fetch(client, symbol, gapKeys()));
            }
        }
        for (String symbol : List.of("MU", "ACN")) {
            String name = "timeseries_formulas_" + symbol.toLowerCase(java.util.Locale.ROOT);
            if (onlyNames(name)) {
                capture(name, () -> fetch(client, symbol, formulaKeys()));
            }
        }
        for (String symbol : List.of("AAPL", "JPM", "TTE.PA")) {
            for (Frequency frequency : List.of(Frequency.QUARTERLY, Frequency.ANNUAL)) {
                String name = "timeseries_valuation_" + frequency.wireValue() + "_"
                        + symbol.toLowerCase(java.util.Locale.ROOT).replace('.', '_') + "_2027-01";
                if (onlyNames(name)) {
                    capture(name, () -> fetch(client, symbol, String.join(",", ValuationMapper.wireKeys(frequency))));
                }
            }
        }
        if (onlyNames("probe-empty")) {
            probeEmpty(client, "AAPL");
            probeEmpty(client, "JPM");
        }
        capture("timeseries_valuation_quarterly_aapl_2026-12", () -> fetch(client, "AAPL", valuationKeys("quarterly")));
        capture("timeseries_valuation_annual_aapl_2026-12", () -> fetch(client, "AAPL", valuationKeys("annual")));
    }

    private interface Fetch {
        String get() throws IOException;
    }

    private static boolean onlyNames(String name) {
        String only = System.getenv("CAPTURE_ONLY");
        return only != null && List.of(only.split(",")).contains(name);
    }

    private static void capture(String name, Fetch fetch) throws Exception {
        String only = System.getenv("CAPTURE_ONLY");
        if (only != null && !only.isBlank() && !List.of(only.split(",")).contains(name)) {
            return;
        }
        write(JsonMapper.builder().build(), Path.of("src/test/resources/fixtures").resolve(name + ".json"), fetch.get());
        Thread.sleep(500);
    }

    /**
     * Named rows of all three statements beside the codes that fill their gaps (yfinance#3147), recorded on
     * 2027-01-01 while the named series lacked MU's quarter to 2026-11-30 and BAC's to 2026-06-30. Only when
     * {@code CAPTURE_ONLY} names them: Yahoo closes such gaps in time. The codes of
     * {@code FreeCashFlow} and {@code TaxProvision} are in {@link #formulaKeys()}; BAC's {@code EQWXW} is not its {@code CashAndCashEquivalents}.
     */
    private static String gapKeys() {
        var names = List.of("NetIncome", "PretaxIncome", "TaxProvision", "OperatingCashFlow", "InvestingCashFlow", "FreeCashFlow",
                "TotalAssets", "StockholdersEquity", "CashAndCashEquivalents");
        var codes = List.of("EQ2CG", "EQ7WE", "EQHE5", "EQ9RO", "EQ1HW", "EQYZU", "EQTCA", "EQWXW");
        var keys = new java.util.ArrayList<String>();
        for (String prefix : List.of("annual", "quarterly", "trailing")) {
            names.forEach(name -> keys.add(prefix + name));
        }
        for (String suffix : List.of("12M", "3M", "TTM")) {
            codes.forEach(code -> keys.add(code + "_" + suffix));
        }
        return String.join(",", keys);
    }

    /**
     * The line items that are a code with its sign turned or a sum of codes, at every frequency, recorded on
     * 2027-01-01 while MU's named quarter to 2026-11-30 was missing. Only when {@code CAPTURE_ONLY} names them.
     */
    private static String formulaKeys() {
        var names = List.of("CostOfRevenue", "OperatingExpense", "TotalExpenses", "TaxProvision", "ResearchAndDevelopment",
                "SellingGeneralAndAdministration", "InterestExpense", "OperatingRevenue", "NetPPE", "Goodwill",
                "CommonStockEquity", "TotalDebt", "FreeCashFlow", "CapitalExpenditure", "EndCashPosition");
        var codes = List.of("EQ8Y4", "EQNIG", "EQWMI", "EQYDI", "EQWH1", "EQYWG", "EQC28", "EQX1P", "EQT07", "EQ4VM", "EQPE4",
                "EQCVA", "EQK7E", "EQBSX", "EQE13", "EQVX1", "EQ5U6", "EQIPG", "EQRIO", "EQ9RO", "EQUZ0", "EQ77V", "EQU9Z");
        var keys = new java.util.ArrayList<String>();
        for (String prefix : List.of("annual", "quarterly", "trailing")) {
            names.forEach(name -> keys.add(prefix + name));
        }
        for (String suffix : List.of("12M", "3M", "TTM")) {
            codes.forEach(code -> keys.add(code + "_" + suffix));
        }
        return String.join(",", keys);
    }

    private static String incomeCodedKeys() {
        var keys = new java.util.ArrayList<String>();
        for (String suffix : List.of("12M", "3M", "TTM")) {
            INCOME_CODES.forEach(code -> keys.add(code + "_" + suffix));
        }
        for (String prefix : List.of("annual", "quarterly", "trailing")) {
            INCOME_NAMES.forEach(name -> keys.add(prefix + name));
        }
        return String.join(",", keys);
    }

    /**
     * Prints every statement line item the library requests that Yahoo answers without a value, per
     * frequency: the probe behind the coded series. Run with {@code CAPTURE_ONLY=probe-empty}; writes nothing.
     */
    private static void probeEmpty(OkHttpClient client, String symbol) throws Exception {
        var mapper = JsonMapper.builder().build();
        for (String prefix : List.of("annual", "quarterly", "trailing")) {
            for (var type : io.github.dimazigel.yfinance.enums.StatementType.values()) {
                List<String> keys = io.github.dimazigel.yfinance.enums.LineItem.forStatement(type).stream()
                        .map(item -> prefix + item.key()).toList();
                var empty = new java.util.ArrayList<String>();
                int filled = 0;
                for (int i = 0; i < keys.size(); i += 150) {
                    var root = mapper.readTree(fetch(client, symbol, String.join(",", keys.subList(i, Math.min(i + 150, keys.size())))));
                    for (var result : root.path("timeseries").path("result")) {
                        String key = result.path("meta").path("type").path(0).asString();
                        boolean any = false;
                        for (var point : result.path(key)) {
                            any |= !point.isNull();
                        }
                        if (any) {
                            filled++;
                        } else {
                            empty.add(key);
                        }
                    }
                    Thread.sleep(500);
                }
                System.out.printf("PROBE %s %s %s: %d with values; empty: %s%n", symbol, prefix, type, filled, empty);
            }
        }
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
