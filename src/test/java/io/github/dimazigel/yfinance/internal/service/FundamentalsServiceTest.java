package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.fundamentals.SharesOutstanding;
import io.github.dimazigel.yfinance.fundamentals.ValuationMeasures;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.api.FundamentalsApi;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.Instruments;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FundamentalsServiceTest {

    private MockWebServer server;
    private FundamentalsService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new FundamentalsService(Fixtures.api(server, FundamentalsApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    /**
     * Statements are equities-only (design D8): the public overload takes an {@link Equity},
     * proof at compile time that this instrument belongs to the one class Yahoo's timeseries
     * endpoint actually serves. There is deliberately no overload taking an {@code Etf},
     * {@code MutualFund}, or any other {@code Instrument} subtype — that absence is itself the
     * compile-time assertion this test documents; it isn't (and can't be) expressed as a runtime
     * check, since code calling {@code service.getStatement(someEtf, ...)} simply fails to compile.
     */
    @Test
    void acceptsOnlyEquities() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_income_annual.json"));
        Equity equity = Instruments.equity("AAPL");

        FinancialStatement stmt = service.getStatement(equity, StatementType.INCOME, Frequency.ANNUAL);

        assertThat(stmt.type()).isEqualTo(StatementType.INCOME);
        RecordedRequest req = server.takeRequest();
        assertThat(req.getRequestUrl().encodedPath())
                .isEqualTo("/ws/fundamentals-timeseries/v1/finance/timeseries/AAPL");
    }

    @Test
    void equityOverloadStillRejectsTrailingBalanceSheet() {
        assertThatThrownBy(() -> service.getStatement(
                        Instruments.equity("AAPL"), StatementType.BALANCE_SHEET, Frequency.TRAILING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("trailing")
                .hasMessageContaining("balance sheet");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void parsesTimeseriesIntoStatement() {
        server.enqueue(Fixtures.jsonResponse("timeseries_income_annual.json"));

        FinancialStatement stmt = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

        assertThat(stmt.type()).isEqualTo(StatementType.INCOME);
        assertThat(stmt.frequency()).isEqualTo(Frequency.ANNUAL);
        assertThat(stmt.periods()).containsExactly(LocalDate.parse("2022-09-30"), LocalDate.parse("2023-09-30"));

        assertThat(stmt.value("TotalRevenue", LocalDate.parse("2023-09-30")).orElseThrow())
                .isEqualByComparingTo("383285000000");
        assertThat(stmt.value(io.github.dimazigel.yfinance.enums.LineItem.TOTAL_REVENUE, LocalDate.parse("2023-09-30")).orElseThrow())
                .isEqualByComparingTo("383285000000");
        assertThat(stmt.value("TotalRevenue", LocalDate.parse("2022-09-30")).orElseThrow())
                .isEqualByComparingTo("394328000000");
        // NetIncome has no value for the first period (null datapoint); unknown line items and periods are empty too
        assertThat(stmt.value("NetIncome", LocalDate.parse("2022-09-30"))).isEmpty();
        assertThat(stmt.value("NoSuchLineItem", LocalDate.parse("2023-09-30"))).isEmpty();
        assertThat(stmt.value("NetIncome", LocalDate.parse("2023-09-30")).orElseThrow())
                .isEqualByComparingTo("96995000000");
    }

    @Test
    void financialStatementCollectionsAreImmutable() {
        server.enqueue(Fixtures.jsonResponse("timeseries_income_annual.json"));

        FinancialStatement stmt = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

        assertThatThrownBy(() -> stmt.periods().add(LocalDate.parse("2024-09-30")))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> stmt.lineItems().put("Other", Map.of()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> stmt.lineItems()
                        .get("TotalRevenue")
                        .put(LocalDate.parse("2024-09-30"), java.math.BigDecimal.ONE))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void usesInjectedClockForPeriod2() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_income_annual.json"));
        var fixed = java.time.Clock.fixed(java.time.Instant.ofEpochSecond(1_750_000_000L), java.time.ZoneOffset.UTC);
        var clockedService = new FundamentalsService(
                Fixtures.api(server, io.github.dimazigel.yfinance.internal.api.FundamentalsApi.class), fixed);

        clockedService.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

        assertThat(server.takeRequest().getRequestUrl().queryParameter("period2"))
                .isEqualTo("1750000000");
    }

    @Test
    void buildsPrefixedTypeParamAndPath() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_income_annual.json"));

        service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

        RecordedRequest req = server.takeRequest();
        assertThat(req.getRequestUrl().encodedPath())
                .isEqualTo("/ws/fundamentals-timeseries/v1/finance/timeseries/AAPL");
        String type = req.getRequestUrl().queryParameter("type");
        assertThat(List.of(type.split(","))).contains("EQ2CG_12M", "EQ4P8_12M", "EQNN0_12M", "annualNetIncome")
                .doesNotContain("annualTotalRevenue", "annualDilutedEPS", "annualDividendPerShare");
        assertThat(req.getRequestUrl().queryParameter("period1")).isNotNull();
        assertThat(req.getRequestUrl().queryParameter("period2")).isNotNull();
    }

    @Test
    void trailingBalanceSheetIsRejectedWithoutARequest() {
        // Yahoo has no trailing (TTM) balance sheet: the request would 404 with a confusing
        // "No timeseries type(s) specified". Fail fast and explain instead.
        assertThatThrownBy(() -> service.getStatement(
                        Symbol.of("AAPL"), StatementType.BALANCE_SHEET, Frequency.TRAILING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("trailing")
                .hasMessageContaining("balance sheet");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void malformedAsOfDateIsSkippedNotThrown() {
        server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":[{\"meta\":{\"symbol\":[\"AAPL\"],\"type\":[\"annualTotalRevenue\"]},"
                        + "\"annualTotalRevenue\":["
                        + "{\"asOfDate\":\"not-a-date\",\"reportedValue\":{\"raw\":1}},"
                        + "{\"asOfDate\":\"2023-09-30\",\"reportedValue\":{\"raw\":2}}]}],\"error\":null}}"));

        FinancialStatement stmt = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

        assertThat(stmt.periods()).containsExactly(LocalDate.parse("2023-09-30"));
        assertThat(stmt.value("TotalRevenue", LocalDate.parse("2023-09-30")).orElseThrow()).isEqualByComparingTo("2");
    }

    @Test
    void skippedPointsAreLoggedAtDebug() {
        server.enqueue(new okhttp3.mockwebserver.MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":[{\"meta\":{\"symbol\":[\"AAPL\"],\"type\":[\"annualTotalRevenue\"]},"
                        + "\"annualTotalRevenue\":["
                        + "{\"asOfDate\":\"not-a-date\",\"reportedValue\":{\"raw\":1}},"
                        + "{\"asOfDate\":\"2023-09-30\",\"reportedValue\":{\"raw\":2}}]}],\"error\":null}}"));

        try (var log = io.github.dimazigel.yfinance.testsupport.LogCapture.ofLibrary()) {
            service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

            assertThat(log.messages(ch.qos.logback.classic.Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Unparseable date \"not-a-date\"; left null"))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Skipped 1 fundamentals point without a usable date"));
        }
    }

    // --- batch B, item 3: several statements in one request ---
    // --- batch E/1: request chunking at FundamentalsService.MAX_KEYS_PER_REQUEST ---

    @Test
    void multiStatementRequestJoinsEveryPairAndSkipsTrailingBalanceSheet() throws Exception {
        int totalKeys = distinctKeys(Set.of(StatementType.values()), Set.of(Frequency.values()));
        int expectedChunks = ceilDiv(totalKeys, FundamentalsService.MAX_KEYS_PER_REQUEST);
        for (int i = 0; i < expectedChunks; i++) {
            server.enqueue(Fixtures.jsonResponse("timeseries_multi.json"));
        }

        var result = service.getStatements(Symbol.of("AAPL"),
                Set.of(StatementType.INCOME, StatementType.BALANCE_SHEET, StatementType.CASH_FLOW),
                Set.of(Frequency.ANNUAL, Frequency.QUARTERLY, Frequency.TRAILING));

        assertThat(server.getRequestCount()).as("ceil(totalKeys / MAX_KEYS_PER_REQUEST) requests").isEqualTo(expectedChunks);
        var keys = new ArrayList<String>();
        for (int i = 0; i < expectedChunks; i++) {
            RecordedRequest req = server.takeRequest();
            assertThat(req.getRequestUrl().encodedPath()).isEqualTo("/ws/fundamentals-timeseries/v1/finance/timeseries/AAPL");
            assertThat(req.getRequestUrl().queryParameter("type").split(",").length)
                    .as("chunk %d respects MAX_KEYS_PER_REQUEST", i)
                    .isLessThanOrEqualTo(FundamentalsService.MAX_KEYS_PER_REQUEST);
            keys.addAll(List.of(req.getRequestUrl().queryParameter("type").split(",")));
        }
        assertThat(keys).contains(
                "EQ2CG_12M", "EQ2CG_3M", "EQ2CG_TTM", "EQ4P8_12M", "EQAFC_3M", "EQNN0_TTM",
                "annualTotalAssets", "quarterlyTotalAssets",
                "annualOperatingCashFlow", "quarterlyOperatingCashFlow", "trailingOperatingCashFlow");
        assertThat(keys).as("Yahoo has no trailing balance sheet").noneMatch(k -> k.startsWith("trailing")
                && LineItem.forStatement(StatementType.BALANCE_SHEET).stream().anyMatch(li -> k.equals("trailing" + li.key())));
        assertThat(keys).as("the coded key replaces the named one").doesNotContain(
                "annualTotalRevenue", "quarterlyTotalRevenue", "trailingTotalRevenue", "quarterlyDilutedEPS");
        assertThat(keys).as("every requested key appears in exactly one request's type param").doesNotHaveDuplicates();
        assertThat(keys).hasSize(totalKeys);

        assertThat(result.keySet()).containsExactlyInAnyOrder(StatementType.INCOME, StatementType.BALANCE_SHEET, StatementType.CASH_FLOW);
        assertThat(result.get(StatementType.INCOME).keySet()).containsExactlyInAnyOrder(Frequency.ANNUAL, Frequency.QUARTERLY, Frequency.TRAILING);
        assertThat(result.get(StatementType.BALANCE_SHEET).keySet()).containsExactlyInAnyOrder(Frequency.ANNUAL, Frequency.QUARTERLY);
        assertThat(result.get(StatementType.CASH_FLOW).keySet()).containsExactlyInAnyOrder(Frequency.ANNUAL, Frequency.QUARTERLY, Frequency.TRAILING);
    }

    @Test
    void multiStatementResponseIsSplitByFrequencyPrefixAndStatementKeys() {
        int totalKeys = distinctKeys(Set.of(StatementType.values()), Set.of(Frequency.values()));
        for (int i = 0; i < ceilDiv(totalKeys, FundamentalsService.MAX_KEYS_PER_REQUEST); i++) {
            server.enqueue(Fixtures.jsonResponse("timeseries_multi.json"));
        }

        var result = service.getStatements(Symbol.of("AAPL"),
                Set.of(StatementType.INCOME, StatementType.BALANCE_SHEET, StatementType.CASH_FLOW),
                Set.of(Frequency.ANNUAL, Frequency.QUARTERLY, Frequency.TRAILING));

        FinancialStatement incomeAnnual = result.get(StatementType.INCOME).get(Frequency.ANNUAL);
        assertThat(incomeAnnual.type()).isEqualTo(StatementType.INCOME);
        assertThat(incomeAnnual.frequency()).isEqualTo(Frequency.ANNUAL);
        assertThat(incomeAnnual.periods()).containsExactly(LocalDate.parse("2022-09-30"), LocalDate.parse("2023-09-30"));
        assertThat(incomeAnnual.value("TotalRevenue", LocalDate.parse("2023-09-30")).orElseThrow()).isEqualByComparingTo("383285000000");
        assertThat(incomeAnnual.value("NetIncome", LocalDate.parse("2023-09-30")).orElseThrow()).isEqualByComparingTo("96995000000");
        assertThat(incomeAnnual.lineItems()).as("balance-sheet and cash-flow keys stay out of the income statement")
                .doesNotContainKeys("TotalAssets", "OperatingCashFlow");

        FinancialStatement incomeQuarterly = result.get(StatementType.INCOME).get(Frequency.QUARTERLY);
        assertThat(incomeQuarterly.frequency()).isEqualTo(Frequency.QUARTERLY);
        assertThat(incomeQuarterly.periods()).containsExactly(LocalDate.parse("2024-03-31"), LocalDate.parse("2024-06-30"));
        assertThat(incomeQuarterly.value("TotalRevenue", LocalDate.parse("2024-06-30")).orElseThrow()).isEqualByComparingTo("85777000000");
        assertThat(incomeQuarterly.value("TotalRevenue", LocalDate.parse("2023-09-30"))).as("annual periods stay out of the quarterly statement").isEmpty();
        // NetIncome is served for the annual frequency only: the row must not leak into the other slices
        assertThat(incomeAnnual.lineItems()).containsKey("NetIncome");
        assertThat(incomeQuarterly.lineItems()).as("one-frequency-only series stays out of the quarterly slice").doesNotContainKey("NetIncome");

        FinancialStatement incomeTrailing = result.get(StatementType.INCOME).get(Frequency.TRAILING);
        assertThat(incomeTrailing.periods()).containsExactly(LocalDate.parse("2024-06-30"));
        assertThat(incomeTrailing.value("TotalRevenue", LocalDate.parse("2024-06-30")).orElseThrow()).isEqualByComparingTo("385603000000");
        assertThat(incomeTrailing.lineItems()).as("one-frequency-only series stays out of the trailing slice").doesNotContainKey("NetIncome");

        FinancialStatement balanceAnnual = result.get(StatementType.BALANCE_SHEET).get(Frequency.ANNUAL);
        assertThat(balanceAnnual.type()).isEqualTo(StatementType.BALANCE_SHEET);
        assertThat(balanceAnnual.value("TotalAssets", LocalDate.parse("2023-09-30")).orElseThrow()).isEqualByComparingTo("352583000000");
        assertThat(balanceAnnual.lineItems()).doesNotContainKeys("TotalRevenue", "NetIncome");
        assertThat(result.get(StatementType.BALANCE_SHEET).get(Frequency.QUARTERLY).periods()).containsExactly(LocalDate.parse("2024-06-30"));

        FinancialStatement cashTrailing = result.get(StatementType.CASH_FLOW).get(Frequency.TRAILING);
        assertThat(cashTrailing.type()).isEqualTo(StatementType.CASH_FLOW);
        assertThat(cashTrailing.value("OperatingCashFlow", LocalDate.parse("2024-06-30")).orElseThrow()).isEqualByComparingTo("113041000000");
        assertThat(result.get(StatementType.CASH_FLOW).get(Frequency.ANNUAL).value("OperatingCashFlow", LocalDate.parse("2023-09-30")).orElseThrow())
                .isEqualByComparingTo("110543000000");
    }

    @Test
    void multiStatementSubsetOnlyRequestsWhatWasAsked() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_multi.json"));

        var result = service.getStatements(Instruments.equity("AAPL"), Set.of(StatementType.CASH_FLOW), Set.of(Frequency.QUARTERLY));

        List<String> keys = List.of(server.takeRequest().getRequestUrl().queryParameter("type").split(","));
        assertThat(keys).allMatch(k -> k.startsWith("quarterly") || k.endsWith("_3M"));
        assertThat(keys).contains("quarterlyOperatingCashFlow").doesNotContain("quarterlyTotalRevenue", "quarterlyTotalAssets", "EQ2CG_3M");
        assertThat(result.keySet()).containsExactly(StatementType.CASH_FLOW);
        assertThat(result.get(StatementType.CASH_FLOW).keySet()).containsExactly(Frequency.QUARTERLY);
        assertThatThrownBy(() -> result.put(StatementType.INCOME, Map.of())).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.get(StatementType.CASH_FLOW).put(Frequency.ANNUAL, null)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void multiStatementRejectsEmptySetsAndTrailingBalanceSheetAloneWithoutARequest() {
        Equity equity = Instruments.equity("AAPL");
        assertThatThrownBy(() -> service.getStatements(equity, Set.of(), Set.of(Frequency.ANNUAL)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("types");
        assertThatThrownBy(() -> service.getStatements(equity, Set.of(StatementType.INCOME), Set.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("frequencies");
        assertThatThrownBy(() -> service.getStatements(equity, Set.of(StatementType.BALANCE_SHEET), Set.of(Frequency.TRAILING)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("trailing").hasMessageContaining("balance sheet");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void singleStatementStaysInOneRequestDespiteTheFullUpstreamKeyList() throws Exception {
        // Regression guard for batch E/1: every statement, with the codes that fill its gaps, must
        // fit in one chunk; the trailing cash flow (293 keys) is the largest.
        for (var pair : List.of(Map.entry(StatementType.INCOME, Frequency.ANNUAL), Map.entry(StatementType.BALANCE_SHEET, Frequency.ANNUAL),
                Map.entry(StatementType.CASH_FLOW, Frequency.ANNUAL), Map.entry(StatementType.INCOME, Frequency.TRAILING),
                Map.entry(StatementType.CASH_FLOW, Frequency.TRAILING))) {
            StatementType type = pair.getKey();
            server.enqueue(Fixtures.jsonResponse("timeseries_multi.json"));
            int before = server.getRequestCount();

            service.getStatement(Symbol.of("AAPL"), type, pair.getValue());

            int keyCount = FundamentalKeys.wireKeys(type, pair.getValue()).size();
            int expectedChunks = ceilDiv(keyCount, FundamentalsService.MAX_KEYS_PER_REQUEST);
            assertThat(server.getRequestCount() - before).as("%s: ceil(%d / %d)", type, keyCount,
                    FundamentalsService.MAX_KEYS_PER_REQUEST).isEqualTo(expectedChunks).isEqualTo(1);
            RecordedRequest req = server.takeRequest();
            assertThat(req.getRequestUrl().queryParameter("type").split(",").length)
                    .isLessThanOrEqualTo(FundamentalsService.MAX_KEYS_PER_REQUEST);
        }
    }

    @Test
    void statementMergesCorrectlyAcrossTwoChunkResponses() throws Exception {
        // Forces exactly two chunks (235 + 235 = 470 keys > MAX_KEYS_PER_REQUEST) and serves each
        // chunk a different slice split out of timeseries_multi.json's series, so the resulting
        // statement can only be complete if FundamentalsService.fetchSeries actually concatenated
        // both HTTP responses rather than keeping only the last one.
        server.enqueue(Fixtures.jsonResponse("timeseries_multi_chunk1.json")); // annualTotalAssets only
        server.enqueue(Fixtures.jsonResponse("timeseries_multi_chunk2.json")); // quarterlyTotalAssets only

        var result = service.getStatements(Symbol.of("AAPL"),
                Set.of(StatementType.BALANCE_SHEET), Set.of(Frequency.ANNUAL, Frequency.QUARTERLY));

        assertThat(server.getRequestCount()).isEqualTo(2);
        FinancialStatement annual = result.get(StatementType.BALANCE_SHEET).get(Frequency.ANNUAL);
        FinancialStatement quarterly = result.get(StatementType.BALANCE_SHEET).get(Frequency.QUARTERLY);
        assertThat(annual.value("TotalAssets", LocalDate.parse("2023-09-30")).orElseThrow())
                .as("came from the first chunk response").isEqualByComparingTo("352583000000");
        assertThat(quarterly.value("TotalAssets", LocalDate.parse("2024-06-30")).orElseThrow())
                .as("came from the second chunk response").isEqualByComparingTo("331612000000");
    }

    // --- December 2026: Yahoo serves revenue, EPS, average shares and dividend per share only as
    // coded series (EQ2CG_<12M|3M|TTM>, …) ---

    @Test
    void incomeRequestAsksForTheCodedKeysOfItsFrequencyInPlaceOfTheNamedOnes() throws Exception {
        var suffixes = Map.of(Frequency.ANNUAL, "_12M", Frequency.QUARTERLY, "_3M", Frequency.TRAILING, "_TTM");
        var codes = List.of("EQ2CG", "EQ4P8", "EQBQ4", "EQAFC", "EQEZO", "EQNN0");
        var named = List.of("TotalRevenue", "DilutedEPS", "BasicEPS", "DilutedAverageShares", "BasicAverageShares", "DividendPerShare");
        for (var entry : suffixes.entrySet()) {
            server.enqueue(Fixtures.jsonResponse("timeseries_income_coded_aapl.json"));

            service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, entry.getKey());

            List<String> keys = List.of(server.takeRequest().getRequestUrl().queryParameter("type").split(","));
            assertThat(keys).as("%s", entry.getKey())
                    .doesNotContainAnyElementsOf(named.stream().map(k -> entry.getKey().wireValue() + k).toList())
                    .doesNotHaveDuplicates()
                    .containsAll(codes.stream().map(c -> c + entry.getValue()).toList());
        }
    }

    // --- yfinance#3147: periods the named series lack, filled from the codes beside them. MU's named
    // series end on 2026-08-31, BAC's lack 2026-06-30 (captured 2027-01-01) ---

    private static final LocalDate MU_NEW = LocalDate.parse("2026-11-30");
    private static final LocalDate BAC_GAP = LocalDate.parse("2026-06-30");

    private FinancialStatement gaps(String symbol, StatementType type, Frequency frequency) {
        server.enqueue(Fixtures.jsonResponse("timeseries_gaps_" + symbol.toLowerCase(java.util.Locale.ROOT) + ".json"));
        return service.getStatement(Symbol.of(symbol), type, frequency);
    }

    @Test
    void theCodesFillTheNewestQuarterOfEveryStatement() {
        FinancialStatement income = gaps("MU", StatementType.INCOME, Frequency.QUARTERLY);
        assertThat(income.latestPeriod()).contains(MU_NEW);
        assertThat(income.latest(LineItem.NET_INCOME).orElseThrow()).isEqualByComparingTo("47211000000");
        assertThat(income.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("63613000000");
        assertThat(income.latest(LineItem.TAX_PROVISION)).as("this capture does not hold its code").isEmpty();
        assertThat(income.row(LineItem.PRETAX_INCOME)).as("the named value wins where the two differ")
                .hasSize(6).hasEntrySatisfying(LocalDate.parse("2025-11-30"), v -> assertThat(v).isEqualByComparingTo("6061000000"));

        FinancialStatement cashFlow = gaps("MU", StatementType.CASH_FLOW, Frequency.QUARTERLY);
        assertThat(cashFlow.periods()).hasSize(6).endsWith(MU_NEW);
        assertThat(cashFlow.latest(LineItem.OPERATING_CASH_FLOW).orElseThrow()).isEqualByComparingTo("48248000000");
        assertThat(cashFlow.latest(LineItem.FREE_CASH_FLOW)).isEmpty();
        assertThat(cashFlow.latestReported(LineItem.FREE_CASH_FLOW).orElseThrow().period()).isEqualTo(LocalDate.parse("2026-08-31"));

        FinancialStatement balance = gaps("MU", StatementType.BALANCE_SHEET, Frequency.QUARTERLY);
        assertThat(balance.latest(LineItem.TOTAL_ASSETS).orElseThrow()).isEqualByComparingTo("265285000000");
        assertThat(balance.latest(LineItem.CASH_AND_CASH_EQUIVALENTS).orElseThrow()).isEqualByComparingTo("62493000000");
    }

    @Test
    void trailingFiguresAreFilledWhenTheyAreTheSumOfTheirQuarters() {
        FinancialStatement income = gaps("MU", StatementType.INCOME, Frequency.TRAILING);
        assertThat(income.latestPeriod()).contains(MU_NEW);
        assertThat(income.latest(LineItem.NET_INCOME).orElseThrow()).isEqualByComparingTo("126940000000");
        assertThat(income.row(LineItem.NET_INCOME)).containsOnlyKeys(LocalDate.parse("2026-08-31"), MU_NEW);
        assertThat(income.lineItems()).as("the quarters that vouch for it are not rows").doesNotContainKey("quarterlyNetIncome");
        assertThat(gaps("MU", StatementType.CASH_FLOW, Frequency.TRAILING).latest(LineItem.OPERATING_CASH_FLOW).orElseThrow())
                .isEqualByComparingTo("129512000000");
    }

    @Test
    void aMissingQuarterInTheMiddleIsFilledUnlessTheCodeIsAnotherFigureForTheCompany() {
        FinancialStatement cashFlow = gaps("BAC", StatementType.CASH_FLOW, Frequency.QUARTERLY);
        assertThat(cashFlow.value(LineItem.OPERATING_CASH_FLOW, BAC_GAP).orElseThrow()).isEqualByComparingTo("29043000000");
        assertThat(cashFlow.periods()).isSorted().hasSize(6).contains(BAC_GAP);
        assertThat(List.copyOf(cashFlow.lineItems().get("OperatingCashFlow").keySet())).as("the raw map, and so its JSON, in date order")
                .isSorted();

        FinancialStatement income = gaps("BAC", StatementType.INCOME, Frequency.QUARTERLY);
        assertThat(income.value(LineItem.NET_INCOME, BAC_GAP).orElseThrow()).as("one restated quarter of four does not refute it")
                .isEqualByComparingTo("9074000000");
        assertThat(income.value(LineItem.NET_INCOME, LocalDate.parse("2025-12-31")).orElseThrow()).isEqualByComparingTo("7528000000");

        FinancialStatement balance = gaps("BAC", StatementType.BALANCE_SHEET, Frequency.QUARTERLY);
        assertThat(balance.value(LineItem.TOTAL_ASSETS, BAC_GAP)).isPresent();
        assertThat(balance.value(LineItem.CASH_AND_CASH_EQUIVALENTS, BAC_GAP)).as("its code is 3 % off at every date").isEmpty();
    }

    private FinancialStatement formulas(String symbol, StatementType type, Frequency frequency) {
        server.enqueue(Fixtures.jsonResponse("timeseries_formulas_" + symbol.toLowerCase(java.util.Locale.ROOT) + ".json"));
        return service.getStatement(Symbol.of(symbol), type, frequency);
    }

    /** The newest quarter of MU, which its named rows lack, in millions. */
    @Test
    void signedCodesAndSumsFillTheNewestQuarter() {
        FinancialStatement income = formulas("MU", StatementType.INCOME, Frequency.QUARTERLY);
        assertThat(millions(income, LineItem.COST_OF_REVENUE, LineItem.OPERATING_EXPENSE, LineItem.TOTAL_EXPENSES, LineItem.TAX_PROVISION,
                LineItem.RESEARCH_AND_DEVELOPMENT, LineItem.SELLING_GENERAL_AND_ADMINISTRATION, LineItem.INTEREST_EXPENSE,
                LineItem.OPERATING_REVENUE)).containsExactly(8448L, 2402L, 10850L, 8038L, 1855L, 544L, 0L, 63613L);
        assertThat(millions(formulas("MU", StatementType.BALANCE_SHEET, Frequency.QUARTERLY), LineItem.NET_PPE, LineItem.GOODWILL,
                LineItem.COMMON_STOCK_EQUITY, LineItem.TOTAL_DEBT)).containsExactly(71769L, 1150L, 184197L, 4744L);
        assertThat(millions(formulas("MU", StatementType.CASH_FLOW, Frequency.QUARTERLY), LineItem.FREE_CASH_FLOW,
                LineItem.CAPITAL_EXPENDITURE, LineItem.END_CASH_POSITION)).containsExactly(35038L, -13210L, 62508L);
        // ACN has a minority interest: 33,712 of equity less 1,883
        assertThat(millions(formulas("ACN", StatementType.BALANCE_SHEET, Frequency.QUARTERLY), LineItem.COMMON_STOCK_EQUITY))
                .containsExactly(31829L);
    }

    private static List<Long> millions(FinancialStatement statement, LineItem... items) {
        assertThat(statement.latestPeriod()).contains(MU_NEW);
        return java.util.stream.Stream.of(items)
                .map(item -> statement.latest(item).orElseThrow().movePointLeft(6).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact())
                .toList();
    }

    @Test
    void aTrailingFormulaIsFilledFromItsQuarters() {
        FinancialStatement trailing = formulas("MU", StatementType.CASH_FLOW, Frequency.TRAILING);
        FinancialStatement quarterly = formulas("MU", StatementType.CASH_FLOW, Frequency.QUARTERLY);
        var year = quarterly.row(LineItem.FREE_CASH_FLOW).entrySet().stream().filter(e -> e.getKey().isAfter(MU_NEW.minusDays(300)))
                .map(java.util.Map.Entry::getValue).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
        assertThat(trailing.latest(LineItem.FREE_CASH_FLOW).orElseThrow()).isEqualByComparingTo(year);
        assertThat(trailing.latest(LineItem.END_CASH_POSITION)).as("a balance is no sum of quarters").isEmpty();
    }

    @Test
    void aCompleteStatementIsLeftAlone() {
        FinancialStatement annual = gaps("MU", StatementType.INCOME, Frequency.ANNUAL);
        assertThat(annual.periods()).hasSize(4);
        assertThat(annual.row(LineItem.NET_INCOME)).hasSize(4);
    }

    @Test
    void severalStatementsFillEachTheirOwnGaps() {
        var types = Set.of(StatementType.values());
        var frequencies = Set.of(Frequency.values());
        // Every chunk gets the same capture: a series answered twice must not count twice.
        for (int i = 0; i < ceilDiv(distinctKeys(types, frequencies), FundamentalsService.MAX_KEYS_PER_REQUEST); i++) {
            server.enqueue(Fixtures.jsonResponse("timeseries_gaps_mu.json"));
        }

        var all = service.getStatements(Symbol.of("MU"), types, frequencies);

        assertThat(server.getRequestCount()).isEqualTo(5);
        assertThat(all.get(StatementType.INCOME).get(Frequency.TRAILING).latest(LineItem.NET_INCOME)).isPresent();
        assertThat(all.get(StatementType.CASH_FLOW).get(Frequency.QUARTERLY).latest(LineItem.INVESTING_CASH_FLOW)).isPresent();
        assertThat(all.get(StatementType.BALANCE_SHEET).get(Frequency.QUARTERLY).latest(LineItem.TOTAL_ASSETS)).isPresent();
        assertThat(all.get(StatementType.BALANCE_SHEET).get(Frequency.ANNUAL).periods()).hasSize(4);
    }

    /** What {@code getStatements} sends: every servable pair's keys, each once. */
    private static int distinctKeys(Set<StatementType> types, Set<Frequency> frequencies) {
        var keys = new java.util.HashSet<String>();
        for (StatementType type : types) {
            for (Frequency frequency : frequencies) {
                if (type != StatementType.BALANCE_SHEET || frequency != Frequency.TRAILING) {
                    keys.addAll(FundamentalKeys.wireKeys(type, frequency));
                }
            }
        }
        return keys.size();
    }

    @Test
    void revenueComesFromTheCodedSeriesAtEveryFrequency() {
        // The capture of 2026-12-17: <freq>TotalRevenue answers meta without values, EQ2CG_* carries
        // the figures under restatedValue (with dataIdV2 instead of dataId).
        for (int i = 0; i < 3; i++) {
            server.enqueue(Fixtures.jsonResponse("timeseries_income_coded_aapl.json"));
        }

        FinancialStatement annual = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);
        FinancialStatement quarterly = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.QUARTERLY);
        FinancialStatement trailing = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.TRAILING);

        assertThat(annual.row(LineItem.TOTAL_REVENUE)).containsOnlyKeys(LocalDate.parse("2023-09-30"),
                LocalDate.parse("2024-09-30"), LocalDate.parse("2025-09-30"), LocalDate.parse("2026-09-30"));
        assertThat(annual.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2023-09-30")).orElseThrow())
                .as("equal to annualTotalRevenue in timeseries_income_annual.json").isEqualByComparingTo("383285000000");
        assertThat(annual.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2026-09-30")).orElseThrow()).isEqualByComparingTo("478834000000");
        assertThat(quarterly.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2026-09-30")).orElseThrow()).isEqualByComparingTo("114477000000");
        assertThat(quarterly.row(LineItem.TOTAL_REVENUE)).hasSize(5);
        assertThat(trailing.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2026-09-30")).orElseThrow()).isEqualByComparingTo("478834000000");
        assertThat(trailing.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2025-06-30"))).as("EQ2CG_TTM has the latest point only").isEmpty();
        for (FinancialStatement statement : List.of(annual, quarterly, trailing)) {
            assertThat(statement.lineItems()).as("%s: the code is not a row of its own", statement.frequency())
                    .doesNotContainKeys("EQ2CG_12M", "EQ2CG_3M", "EQ2CG_TTM", "EQT07_12M", "EQT07_3M", "EQT07_TTM");
            assertThat(statement.latest(LineItem.NET_INCOME)).as("%s: the other keys still map", statement.frequency()).isPresent();
        }
    }

    @Test
    void codedRevenueIsTheOldTotalRevenueNotOperatingRevenue() {
        // TotalEnergies is where the two differ: the four EQ2CG_3M quarters to
        // 2026-06-30 sum to 196.382 bn, financialData.totalRevenue in qs_TTE_PA.json of 2026-12-07.
        server.enqueue(Fixtures.jsonResponse("timeseries_income_coded_tte_pa.json"));

        FinancialStatement annual = service.getStatement(Symbol.of("TTE.PA"), StatementType.INCOME, Frequency.ANNUAL);

        LocalDate fy2025 = LocalDate.parse("2025-12-31");
        assertThat(annual.value(LineItem.TOTAL_REVENUE, fy2025).orElseThrow()).isEqualByComparingTo("182344000000");
        assertThat(annual.value(LineItem.OPERATING_REVENUE, fy2025).orElseThrow()).isEqualByComparingTo("201196000000");
    }

    @Test
    void aBanksRevenueIsItsReportedRevenueNotItsOperatingRevenue() {
        // EQ2CG_12M is JPM's 10-K revenue; EQT07_12M, which the library read up to 3.0.0, and
        // annualOperatingRevenue are both 181.847 bn for FY2025 (yfinance#3086).
        server.enqueue(Fixtures.jsonResponse("timeseries_income_coded_jpm.json"));

        FinancialStatement annual = service.getStatement(Symbol.of("JPM"), StatementType.INCOME, Frequency.ANNUAL);

        LocalDate fy2025 = LocalDate.parse("2025-12-31");
        assertThat(annual.value(LineItem.TOTAL_REVENUE, fy2025).orElseThrow()).isEqualByComparingTo("182447000000");
        assertThat(annual.value(LineItem.TOTAL_REVENUE, LocalDate.parse("2023-12-31")).orElseThrow()).isEqualByComparingTo("158104000000");
        assertThat(annual.value(LineItem.OPERATING_REVENUE, fy2025).orElseThrow()).isEqualByComparingTo("181847000000");
        assertThat(annual.row(LineItem.TOTAL_REVENUE)).hasSize(4);
        assertThat(annual.value(LineItem.DILUTED_EPS, fy2025).orElseThrow()).isEqualByComparingTo("20.02");
        assertThat(annual.value(LineItem.DIVIDEND_PER_SHARE, fy2025).orElseThrow()).isEqualByComparingTo("5.8");
    }

    @Test
    void paddedNullEntriesOfTheCodedSeriesAreNoPoints() {
        // With the page's padTimeSeries=true, EQ2CG_12M is [null, null, null, {2026-09-30}].
        server.enqueue(Fixtures.jsonResponse("timeseries_income_coded_padded_aapl.json"));

        FinancialStatement annual = service.getStatement(Symbol.of("AAPL"), StatementType.INCOME, Frequency.ANNUAL);

        assertThat(annual.row(LineItem.TOTAL_REVENUE)).containsOnlyKeys(LocalDate.parse("2026-09-30"));
        assertThat(annual.latest(LineItem.TOTAL_REVENUE).orElseThrow()).isEqualByComparingTo("478834000000");
    }

    @Test
    void multiStatementSplitsTheCodedRevenueByItsFrequencySuffix() {
        int totalKeys = distinctKeys(Set.of(StatementType.INCOME, StatementType.CASH_FLOW), Set.of(Frequency.values()));
        // Every chunk gets the same capture: the slices must still come out right.
        for (int i = 0; i < ceilDiv(totalKeys, FundamentalsService.MAX_KEYS_PER_REQUEST); i++) {
            server.enqueue(Fixtures.jsonResponse("timeseries_income_coded_aapl.json"));
        }

        var result = service.getStatements(Symbol.of("AAPL"),
                Set.of(StatementType.INCOME, StatementType.CASH_FLOW), Set.of(Frequency.values()));

        var income = result.get(StatementType.INCOME);
        assertThat(income.get(Frequency.ANNUAL).value(LineItem.TOTAL_REVENUE, LocalDate.parse("2025-09-30")).orElseThrow())
                .isEqualByComparingTo("416161000000");
        assertThat(income.get(Frequency.QUARTERLY).value(LineItem.TOTAL_REVENUE, LocalDate.parse("2025-09-30")).orElseThrow())
                .isEqualByComparingTo("102466000000");
        assertThat(income.get(Frequency.TRAILING).row(LineItem.TOTAL_REVENUE)).containsOnlyKeys(LocalDate.parse("2026-09-30"));
        for (FinancialStatement cashFlow : result.get(StatementType.CASH_FLOW).values()) {
            assertThat(cashFlow.lineItems()).as("%s cash flow", cashFlow.frequency()).doesNotContainKey("TotalRevenue");
        }
    }

    private static int ceilDiv(int total, int perRequest) {
        return (total + perRequest - 1) / perRequest;
    }

    // --- batch E/1, item 4: shares outstanding history (get_shares_full parity) ---

    @Test
    void sharesOutstandingRequestShapeIncludesBothSymbolSubstitutionsAndThePeriodWindow() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_shares_out_aapl.json"));
        var fixed = Clock.fixed(Instant.ofEpochSecond(1_750_000_000L), ZoneOffset.UTC);
        Instant start = fixed.instant().minusSeconds(86400 * 30);
        Instant end = fixed.instant();

        service.getSharesOutstanding(Symbol.of("AAPL"), start, end);

        RecordedRequest req = server.takeRequest();
        assertThat(req.getRequestUrl().encodedPath()).isEqualTo("/ws/fundamentals-timeseries/v1/finance/timeseries/AAPL");
        // {symbol} appears twice in the request line (path and query); Feign substitutes both from
        // the one @Param("symbol") argument.
        assertThat(req.getRequestUrl().pathSegments()).contains("AAPL");
        assertThat(req.getRequestUrl().queryParameter("symbol")).isEqualTo("AAPL");
        assertThat(req.getRequestUrl().queryParameter("type")).isEqualTo("shares_out");
        assertThat(req.getRequestUrl().queryParameter("period1")).isEqualTo(String.valueOf(start.getEpochSecond()));
        assertThat(req.getRequestUrl().queryParameter("period2")).isEqualTo(String.valueOf(end.getEpochSecond()));
    }

    @Test
    void sharesOutstandingMapsAllSixtyThreePointsIncludingTheDuplicateDate() {
        server.enqueue(Fixtures.jsonResponse("timeseries_shares_out_aapl.json"));

        List<SharesOutstanding> points = service.getSharesOutstanding(
                Symbol.of("AAPL"), Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L));

        assertThat(points).hasSize(63);
        assertThat(points.get(0)).isEqualTo(new SharesOutstanding(LocalDate.parse("2025-04-09"), 15022100480L));
        assertThat(points.get(1)).isEqualTo(new SharesOutstanding(LocalDate.parse("2025-04-10"), 15022100480L));
        // Yahoo reported two different values for 2025-04-10; both are kept, in wire order.
        assertThat(points.get(2)).isEqualTo(new SharesOutstanding(LocalDate.parse("2025-04-10"), 15687100416L));
        assertThat(points.getLast()).isEqualTo(new SharesOutstanding(LocalDate.parse("2026-08-05"), 14594180000L));
    }

    @Test
    void sharesOutstandingIsEmptyWhenYahooHasNoHistoryForTheSymbol() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":[{\"meta\":{\"symbol\":[\"SPY\"],\"type\":[\"shares_out\"]}}],\"error\":null}}"));

        List<SharesOutstanding> points = service.getSharesOutstanding(
                Symbol.of("SPY"), Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L));

        assertThat(points).isEmpty();
    }

    @Test
    void sharesOutstandingEmptyResultListIsAlsoEmpty() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":[],\"error\":null}}"));

        assertThat(service.getSharesOutstanding(Symbol.of("NOSUCH"), Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L)))
                .isEmpty();
    }

    @Test
    void sharesOutstandingErrorBodyThrowsYFDataException() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":null,\"error\":{\"code\":\"Not Found\",\"description\":\"No fundamentals timeseries found\"}}}"));

        assertThatThrownBy(() -> service.getSharesOutstanding(Symbol.of("NOSUCH"), Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L)))
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("No fundamentals timeseries found");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void sharesOutstandingRejectsStartNotBeforeEnd() {
        Instant now = Instant.now();
        assertThatThrownBy(() -> service.getSharesOutstanding(Symbol.of("AAPL"), now, now))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("start").hasMessageContaining("end");
        assertThatThrownBy(() -> service.getSharesOutstanding(Symbol.of("AAPL"), now, now.minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void sharesOutstandingAcceptsOnlyEquityProofButTakesExplicitInstants() {
        server.enqueue(Fixtures.jsonResponse("timeseries_shares_out_aapl.json"));
        Equity equity = Instruments.equity("AAPL");

        List<SharesOutstanding> points = service.getSharesOutstanding(equity, Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L));

        assertThat(points).hasSize(63);
    }

    @Test
    void sharesOutstandingLengthMismatchMapsTheOverlappingPrefixAndLogsOnceAtDebug() {
        // 3 timestamps, 2 shares_out values: a shape Yahoo should never send, but the mapper must
        // not silently drop the surplus without a trace.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":[{\"meta\":{\"symbol\":[\"AAPL\"],\"type\":[\"shares_out\"]},"
                        + "\"timestamp\":[1700000000,1700086400,1700172800],"
                        + "\"shares_out\":[1000000000,2000000000]}],\"error\":null}}"));

        try (var log = io.github.dimazigel.yfinance.testsupport.LogCapture.of(
                io.github.dimazigel.yfinance.internal.mapper.SharesMapper.class)) {
            List<SharesOutstanding> points = service.getSharesOutstanding(
                    Symbol.of("AAPL"), Instant.EPOCH, Instant.ofEpochSecond(2_000_000_000L));

            assertThat(points).containsExactly(
                    new SharesOutstanding(LocalDate.parse("2023-11-14"), 1000000000L),
                    new SharesOutstanding(LocalDate.parse("2023-11-15"), 2000000000L));
            assertThat(log.messages(ch.qos.logback.classic.Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).contains("3").contains("2").contains("mismatch"));
        }
    }

    // --- batch E/2: valuation measures history (Ticker.valuation parity) ---

    @Test
    void valuationHistoryMapsOneRowPerQuarterEndOldestFirst() {
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_aapl.json"));

        List<ValuationMeasures> rows = service.getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY);

        assertThat(rows).extracting(ValuationMeasures::asOf).containsExactly(
                LocalDate.parse("2025-06-30"), LocalDate.parse("2025-09-30"), LocalDate.parse("2025-12-31"),
                LocalDate.parse("2026-03-31"), LocalDate.parse("2026-06-30"));
        ValuationMeasures latest = rows.getLast();
        assertThat(latest.currency()).contains(QuoteCurrency.of("USD"));
        assertThat(latest.marketCap().orElseThrow()).isEqualByComparingTo("4249933332160");
        assertThat(latest.enterpriseValue().orElseThrow()).isEqualByComparingTo("4266137332160");
        assertThat(latest.trailingPE().orElseThrow()).isEqualByComparingTo("35.031477");
        assertThat(latest.forwardPE().orElseThrow()).isEqualByComparingTo("30.3951");
        assertThat(latest.pegRatio().orElseThrow()).isEqualByComparingTo("2.3381");
        assertThat(latest.priceToSales().orElseThrow()).isEqualByComparingTo("9.51005");
        assertThat(latest.priceToBook().orElseThrow()).isEqualByComparingTo("39.90885");
        assertThat(latest.enterpriseToRevenue().orElseThrow()).isEqualByComparingTo("9.45");
        assertThat(latest.enterpriseToEbitda().orElseThrow()).isEqualByComparingTo("26.6674");
    }

    @Test
    void valuationHistoryRequestsTheNineMeasuresOfTheFrequencyInOneRequest() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_aapl.json"));

        service.getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY);

        assertThat(server.getRequestCount()).isEqualTo(1);
        RecordedRequest req = server.takeRequest();
        assertThat(req.getRequestUrl().encodedPath())
                .isEqualTo("/ws/fundamentals-timeseries/v1/finance/timeseries/AAPL");
        assertThat(req.getRequestUrl().queryParameter("type").split(",")).containsExactlyInAnyOrder(
                "quarterlyMarketCap", "quarterlyEnterpriseValue", "quarterlyPeRatio", "quarterlyForwardPeRatio",
                "quarterlyPegRatio", "quarterlyPsRatio", "quarterlyPbRatio",
                "quarterlyEnterprisesValueRevenueRatio", "quarterlyEnterprisesValueEBITDARatio",
                "EQIBT_3M", "EQF48_3M", "EQCGB_3M", "EQLXT_3M");
    }

    @Test
    void theMeasuresYahooRetiredComeFromTheirCodes() throws Exception {   // as Yahoo answered on 2027-01-01
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_aapl_2027-01.json"));
        List<ValuationMeasures> rows = service.getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY);
        assertThat(rows).hasSize(5);
        ValuationMeasures latest = rows.getLast();
        assertThat(latest.asOf()).isEqualTo(LocalDate.parse("2026-09-30"));
        assertThat(latest.currency()).contains(QuoteCurrency.of("USD"));
        assertThat(latest.marketCap().orElseThrow()).isEqualByComparingTo("4860153823600");
        assertThat(latest.enterpriseValue().orElseThrow()).isEqualByComparingTo("4882098823600");
        assertThat(latest.forwardPE().orElseThrow()).isEqualByComparingTo("29.61494");
        assertThat(latest.pegRatio().orElseThrow()).isEqualByComparingTo("3.398627");
        assertThat(latest.trailingPE().orElseThrow()).as("still under its name").isEqualByComparingTo("38.190367");

        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_annual_aapl_2027-01.json"));
        assertThat(service.getValuationHistory(Instruments.equity("AAPL"), Frequency.ANNUAL)).hasSize(4)
                .allSatisfy(row -> assertThat(row.marketCap()).isPresent());
        server.takeRequest();
        assertThat(server.takeRequest().getRequestUrl().queryParameter("type")).contains("EQIBT_12M").doesNotContain("_3M");

        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_tte_pa_2027-01.json"));
        assertThat(service.getValuationHistory(Symbol.of("TTE.PA"), Frequency.QUARTERLY)).hasSize(5)
                .allSatisfy(row -> assertThat(row.currency()).contains(QuoteCurrency.of("EUR")));

        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_jpm_2027-01.json"));
        assertThat(service.getValuationHistory(Symbol.of("JPM"), Frequency.QUARTERLY)).hasSize(5).allSatisfy(row -> {
            assertThat(row.marketCap()).isPresent();
            assertThat(row.enterpriseValue()).as("a bank has none").isEmpty();
        });
    }

    @Test
    void aNamedMeasureCountsBeforeItsCodeInEitherOrder() {
        String named = "{\"meta\":{\"type\":[\"quarterlyPegRatio\"]},\"quarterlyPegRatio\":[{\"asOfDate\":\"2026-06-30\",\"reportedValue\":{\"raw\":1}}]}";
        String coded = "{\"meta\":{\"type\":[\"EQLXT_3M\"]},\"EQLXT_3M\":[{\"asOfDate\":\"2026-06-30\",\"restatedValue\":{\"raw\":2}},"
                + "{\"asOfDate\":\"2026-09-30\",\"restatedValue\":{\"raw\":3}}]}";
        for (String both : List.of(named + "," + coded, coded + "," + named)) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"timeseries\":{\"result\":[" + both + "],\"error\":null}}"));
            assertThat(service.getValuationHistory(Symbol.of("X"), Frequency.QUARTERLY)).extracting(r -> r.pegRatio().orElseThrow().intValue())
                    .containsExactly(1, 3);
        }
    }

    @Test
    void annualValuationHistoryIsOneRowPerFiscalYearEnd() throws Exception {
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_annual_aapl.json"));

        List<ValuationMeasures> rows = service.getValuationHistory(Instruments.equity("AAPL"), Frequency.ANNUAL);

        assertThat(rows).extracting(ValuationMeasures::asOf).containsExactly(
                LocalDate.parse("2022-09-30"), LocalDate.parse("2023-09-30"),
                LocalDate.parse("2024-09-30"), LocalDate.parse("2025-09-30"));
        assertThat(rows.getFirst().enterpriseValue().orElseThrow()).isEqualByComparingTo("2274841335000");
        assertThat(rows.getFirst().forwardPE().orElseThrow()).isEqualByComparingTo("21.8341");
        assertThat(server.takeRequest().getRequestUrl().queryParameter("type")).contains("annualPeRatio").doesNotContain("quarterly");
    }

    @Test
    void valuationHistoryLeavesAMeasureEmptyWhereYahooHasNoPoint() {
        // TotalEnergies: the 2025-03-31 quarter has no PEG and no EV ratios, and 2025-09-30 has only the EV ratios.
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_tte_pa.json"));

        List<ValuationMeasures> rows = service.getValuationHistory(Instruments.equity("TTE.PA"), Frequency.QUARTERLY);

        assertThat(rows).hasSize(6);
        ValuationMeasures first = rows.getFirst();
        assertThat(first.asOf()).isEqualTo(LocalDate.parse("2025-03-31"));
        assertThat(first.currency()).contains(QuoteCurrency.of("EUR"));
        assertThat(first.marketCap().orElseThrow()).isEqualByComparingTo("132480298753");
        assertThat(first.trailingPE().orElseThrow()).isEqualByComparingTo("9.651985");
        assertThat(first.pegRatio()).isEmpty();
        assertThat(first.enterpriseToRevenue()).isEmpty();
        assertThat(first.enterpriseToEbitda()).isEmpty();

        ValuationMeasures sparse = rows.get(2);
        assertThat(sparse.asOf()).isEqualTo(LocalDate.parse("2025-09-30"));
        assertThat(sparse.enterpriseToEbitda().orElseThrow()).isEqualByComparingTo("4.3206");
        assertThat(sparse.enterpriseToRevenue().orElseThrow()).isEqualByComparingTo("0.8983");
        assertThat(sparse.marketCap()).isEmpty();
        assertThat(sparse.currency()).as("no money value on this row, so no currency").isEmpty();
    }

    @Test
    void valuationHistoryIsEmptyWhenYahooHasNoSeriesForTheSymbol() {
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_spy.json"));       // a non-equity
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_unknown.json"));   // an unknown symbol

        assertThat(service.getValuationHistory(Symbol.of("SPY"), Frequency.QUARTERLY)).isEmpty();
        assertThat(service.getValuationHistory(Symbol.of("ZZZZNOTREAL"), Frequency.QUARTERLY)).isEmpty();
    }

    @Test
    void valuationHistoryWithoutTheMeasuresYahooRetiredInDecember2026() {
        // The capture of 2026-12-08: MarketCap, EnterpriseValue, ForwardPeRatio and PegRatio answer
        // meta without values; the five ratios still have points. Only the money values carried the
        // currency the row reports, so it is empty although the EV ratios still carry a currencyCode.
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_aapl_2026-12.json"));

        List<ValuationMeasures> rows = service.getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY);

        assertThat(rows).extracting(ValuationMeasures::asOf).containsExactly(
                LocalDate.parse("2025-09-30"), LocalDate.parse("2025-12-31"), LocalDate.parse("2026-03-31"),
                LocalDate.parse("2026-06-30"), LocalDate.parse("2026-09-30"));
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.marketCap()).isEmpty();
            assertThat(row.enterpriseValue()).isEmpty();
            assertThat(row.forwardPE()).isEmpty();
            assertThat(row.pegRatio()).isEmpty();
            assertThat(row.currency()).isEmpty();
            assertThat(row.trailingPE()).isPresent();
            assertThat(row.priceToSales()).isPresent();
            assertThat(row.priceToBook()).isPresent();
            assertThat(row.enterpriseToRevenue()).isPresent();
            assertThat(row.enterpriseToEbitda()).isPresent();
        });
        assertThat(rows.getLast().trailingPE().orElseThrow()).isEqualByComparingTo("38.190367");

        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_annual_aapl_2026-12.json"));
        List<ValuationMeasures> annual = service.getValuationHistory(Instruments.equity("AAPL"), Frequency.ANNUAL);
        assertThat(annual).extracting(ValuationMeasures::asOf).containsExactly(
                LocalDate.parse("2023-09-30"), LocalDate.parse("2024-09-30"), LocalDate.parse("2025-09-30"), LocalDate.parse("2026-09-30"));
        assertThat(annual).allSatisfy(row -> {
            assertThat(row.marketCap()).isEmpty();
            assertThat(row.currency()).isEmpty();
            assertThat(row.priceToBook()).isPresent();
        });
    }

    @Test
    void trailingValuationHistoryIsRejectedWithoutARequest() {
        assertThatThrownBy(() -> service.getValuationHistory(Instruments.equity("AAPL"), Frequency.TRAILING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("QUARTERLY")
                .hasMessageContaining("AAPL");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void valuationHistoryErrorBodyThrowsYFDataException() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":null,\"error\":{\"code\":\"Bad Request\",\"description\":\"invalid type\"}}}"));

        assertThatThrownBy(() -> service.getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY))
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("invalid type");
    }

    @Test
    void valuationHistorySkipsAPointWithoutAUsableDateAndLogsIt() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"timeseries\":{\"result\":[{\"meta\":{\"symbol\":[\"AAPL\"],\"type\":[\"quarterlyPeRatio\"]},"
                        + "\"quarterlyPeRatio\":["
                        + "{\"asOfDate\":\"2026-06-30\",\"periodType\":\"3M\",\"reportedValue\":{\"raw\":35.0}},"
                        + "{\"asOfDate\":\"not-a-date\",\"periodType\":\"3M\",\"reportedValue\":{\"raw\":1.0}},"
                        + "null]}],\"error\":null}}"));

        try (var log = io.github.dimazigel.yfinance.testsupport.LogCapture.ofLibrary()) {
            List<ValuationMeasures> rows = service.getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY);

            assertThat(rows).singleElement().satisfies(r -> {
                assertThat(r.asOf()).isEqualTo(LocalDate.parse("2026-06-30"));
                assertThat(r.trailingPE().orElseThrow()).isEqualByComparingTo("35.0");
                assertThat(r.marketCap()).isEmpty();
            });
            assertThat(log.messages(ch.qos.logback.classic.Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Skipped 1 valuation point without a usable date"));
        }
    }

    @Test
    void valuationHistoryRunsInsideALogContextScope() {
        var seen = new java.util.HashMap<String, String>();
        var api = Fixtures.apis(server, chain -> {
            seen.putAll(org.slf4j.MDC.getCopyOfContextMap());
            return chain.proceed(chain.request());
        }).fundamentals();
        server.enqueue(Fixtures.jsonResponse("timeseries_valuation_quarterly_aapl.json"));

        new FundamentalsService(api).getValuationHistory(Instruments.equity("AAPL"), Frequency.QUARTERLY);

        assertThat(seen).containsEntry("yf.op", "valuation").containsEntry("yf.symbol", "AAPL");
    }
}
