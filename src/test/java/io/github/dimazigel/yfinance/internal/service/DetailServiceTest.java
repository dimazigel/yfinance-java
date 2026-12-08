package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.detail.rows.EarningsHistoryEntry;
import io.github.dimazigel.yfinance.detail.rows.PeriodEstimate;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Crypto;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.internal.api.QuoteApi;
import io.github.dimazigel.yfinance.internal.api.QuoteSummaryApi;
import io.github.dimazigel.yfinance.internal.assembly.specs.DetailSpecs;
import io.github.dimazigel.yfinance.internal.http.RawQuoteClient;
import io.github.dimazigel.yfinance.internal.http.YahooJsonMapper;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.InstrumentFixtures;
import io.github.dimazigel.yfinance.testsupport.Instruments;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.testsupport.YahooDispatcher;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DetailServiceTest {

    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");
    private MockWebServer server;
    private DetailService service;
    private Equity aapl;
    private Etf spy;
    private Crypto btc;

    @BeforeEach
    void setUp() throws Exception {
        aapl = instrumentOf("AAPL", Equity.class);
        spy = instrumentOf("SPY", Etf.class);
        btc = instrumentOf("BTC-USD", Crypto.class);

        server = new MockWebServer();
        server.start();
        server.setDispatcher(defaultDispatcher());
        var client = new RawQuoteClient(Fixtures.api(server, QuoteApi.class), Fixtures.api(server, QuoteSummaryApi.class));
        service = new DetailService(client, Clock.fixed(NOW, ZoneOffset.UTC), 4);
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void appleDetailIsOk() {
        assertThat(service.equity(aapl).orElseThrow().profile().sector()).isEqualTo("Technology");
    }

    @Test
    void spyDetailIsOkAndCryptoDetailIsOk() {
        assertThat(service.etf(spy).orElseThrow().legalType()).isNotBlank();
        assertThat(service.crypto(btc).orElseThrow().name()).isEqualTo("Bitcoin");
    }

    @Test
    void detailForVanishedSymbolIsSkippedNotFailed() { // Review Focus 5
        Equity gone = Instruments.withSymbol(aapl, "GONE");
        var outcome = service.equity(gone);
        assertThat(outcome).isInstanceOfSatisfying(Outcome.Skipped.class, s -> {
            assertThat(s.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL);
            assertThat(s.detail()).as("GONE has no capture, so it gets quoteSummary's Not Found 404 (C9)").isEqualTo("quoteSummary has no result");
        });
    }

    @Test
    void aMisrouted404IsFailedNotSkipped() {   // D9: only quoteSummary's own Not Found envelope means "no result"
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return request.getRequestUrl().encodedPath().startsWith("/v10/finance/quoteSummary/")
                        ? Captures.chart("misroute").response()   // C15: what a wrong path answers
                        : super.dispatch(request);
            }
        });

        var outcome = service.equity(aapl);

        assertThat(outcome).isInstanceOfSatisfying(Outcome.Failed.class, f ->
                assertThat(f.error()).isInstanceOfSatisfying(YFHttpException.class, e -> assertThat(e.status()).isEqualTo(404)));
    }

    @Test
    void missingGuaranteedModuleIsSkippedWithFieldNames() throws Exception {
        MockWebServer stripped = new MockWebServer();
        stripped.start();
        stripped.setDispatcher(dispatcherWithout("AAPL", "financialData"));
        try {
            var client = new RawQuoteClient(Fixtures.api(stripped, QuoteApi.class), Fixtures.api(stripped, QuoteSummaryApi.class));
            var strippedService = new DetailService(client, Clock.fixed(NOW, ZoneOffset.UTC), 4);

            var outcome = strippedService.equity(aapl);

            assertThat(outcome).isInstanceOfSatisfying(Outcome.Skipped.class, s -> {
                assertThat(s.reason()).isEqualTo(SkipReason.MODULE_ABSENT);
                assertThat(s.detail()).contains("financials.totalRevenue");
            });
        } finally {
            stripped.shutdown();
        }
    }

    @Test
    void batchKeepsOrderAndIsolatesFailures() throws Exception {
        Equity plug = instrumentOf("PLUG", Equity.class);
        Equity gone = Instruments.withSymbol(aapl, "GONE");

        var batch = service.equities(List.of(aapl, gone, plug));

        assertThat(batch.outcomes()).hasSize(3);
        assertThat(batch.outcomes().get(0)).isInstanceOf(Outcome.Ok.class);
        assertThat(batch.outcomes().get(1)).isInstanceOf(Outcome.Skipped.class);
        assertThat(batch.outcomes().get(2)).isInstanceOf(Outcome.Ok.class);
        assertThat(server.getRequestCount()).isEqualTo(3);
    }

    @Test
    void requestsOnlyTheClassModules() throws Exception {
        service.etf(spy);

        RecordedRequest request = server.takeRequest();
        String modules = request.getRequestUrl().queryParameter("modules");
        assertThat(modules).contains("fundProfile");
        assertThat(modules).doesNotContain("financialData");
    }

    // ---- EPS methodology (yfinance#2999), over the qs_eps_<SYM> captures of 2026-12-07 ----

    @Test
    void aRequestedMethodologyAddsItsVariantModulesToTheOneRequest() throws Exception {
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        EquityDetail gaap = service.equity(tte, EpsMethodology.GAAP).orElseThrow();

        assertThat(server.getRequestCount()).isEqualTo(1);
        List<String> modules = List.of(server.takeRequest().getRequestUrl().queryParameter("modules").split(","));
        var expected = new ArrayList<>(DetailSpecs.modules(AssetClass.EQUITY));
        expected.addAll(List.of("earningsTrendGaap", "earningsHistoryGaap"));
        assertThat(modules).containsExactlyElementsOf(expected);
        // TotalEnergies' default basis is normalized, and the variant modules repeat that label:
        // the requested basis is what the lists are in.
        assertThat(gaap.analysts().epsMethodology()).contains(EpsMethodology.GAAP);
        assertThat(firstAverage(gaap)).isEqualByComparingTo("3.86087");      // default (normalized) 4.02759
        assertThat(lastEpsActual(gaap)).isEqualByComparingTo("3.66");        // default 4.03
    }

    @Test
    void everyEpsListOfARequestedMethodologyComesFromItsVariantModules() throws Exception {
        // In qs_eps_TTE_PA the default earningsTrend/earningsHistory equal the NonGaap variants
        // (TotalEnergies' default basis is normalized) and differ from the Gaap ones in all four EPS
        // lists; the GAAP answer carries the default modules too, which must not be read.
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        var gaap = service.equity(tte, EpsMethodology.GAAP).orElseThrow().analysts();
        var normalized = service.equity(tte, EpsMethodology.NORMALIZED).orElseThrow().analysts();

        assertThat(gaap.earningsHistory()).isNotEmpty().isNotEqualTo(normalized.earningsHistory());
        assertThat(gaap.earningsEstimates()).isNotEmpty().isNotEqualTo(normalized.earningsEstimates());
        assertThat(gaap.epsTrend()).isNotEmpty().isNotEqualTo(normalized.epsTrend());
        assertThat(gaap.epsRevisions()).isNotEmpty().isNotEqualTo(normalized.epsRevisions());
        for (int i = 0; i < gaap.epsRevisions().size(); i++) {
            assertThat(gaap.epsRevisions().get(i)).as("revision %d", i).isNotEqualTo(normalized.epsRevisions().get(i));
        }
        assertThat(gaap.epsTrend().getFirst().current().orElseThrow())
                .isEqualByComparingTo("3.86087");   // earningsTrendGaap; the default (normalized) module's differs
    }

    @Test
    void equityDetailCarriesRevenueAndEarningsFromTheOneRequest() throws Exception {
        // yfinance#3071: the earnings module rides in the equity detail request.
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        EquityDetail detail = service.equity(tte).orElseThrow();

        assertThat(server.getRequestCount()).isEqualTo(1);
        assertThat(server.takeRequest().getRequestUrl().queryParameter("modules").split(",")).contains("earnings");
        assertThat(detail.financials().yearlyRevenueEarnings()).hasSize(4);
        assertThat(detail.financials().quarterlyRevenueEarnings()).hasSize(4);
        assertThat(service.equity(tte, EpsMethodology.GAAP).orElseThrow().financials().yearlyRevenueEarnings())
                .as("on a chosen EPS basis too").isEqualTo(detail.financials().yearlyRevenueEarnings());
    }

    @Test
    void theRequestedDefaultBasisGivesTheDefaultListsWithTheRequestedLabel() throws Exception {
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        EquityDetail normalized = service.equity(tte, EpsMethodology.NORMALIZED).orElseThrow();

        assertThat(normalized.analysts().epsMethodology()).contains(EpsMethodology.NORMALIZED);
        assertThat(firstAverage(normalized)).isEqualByComparingTo("4.02759");
        assertThat(lastEpsActual(normalized)).isEqualByComparingTo("4.03");
    }

    @Test
    void theEpsCapturesServeTheDefaultBasisAsTheMatchingVariant() {
        // What reading a chosen basis relies on, pinned on the captures: the default modules are the
        // variant of the ticker's default basis, every variant carries that default label, and
        // revenue and growth estimates are the same in both variants (so they are read from the
        // default earningsTrend whatever basis is asked).
        for (var c : List.of(new String[] {"AAPL", "Gaap", "NonGaap", "gaap"}, new String[] {"TTE_PA", "NonGaap", "Gaap", "nongaap"})) {
            JsonNode result = YahooJsonMapper.create().readTree(Fixtures.load("instruments/qs_eps_" + c[0] + ".json"))
                    .at("/quoteSummary/result/0");
            assertThat(result.get("earningsTrend" + c[1]).get("trend")).isEqualTo(result.get("earningsTrend").get("trend"));
            assertThat(result.get("earningsHistory" + c[1]).get("history")).isEqualTo(result.get("earningsHistory").get("history"));
            for (String module : List.of("earningsTrendGaap", "earningsTrendNonGaap", "earningsHistoryGaap", "earningsHistoryNonGaap")) {
                assertThat(result.get(module).get("defaultMethodology").asString()).as(c[0] + " " + module).isEqualTo(c[3]);
            }
            JsonNode own = result.get("earningsTrend" + c[1]).get("trend");
            JsonNode other = result.get("earningsTrend" + c[2]).get("trend");
            for (int i = 0; i < own.size(); i++) {
                assertThat(other.get(i).get("revenueEstimate")).isEqualTo(own.get(i).get("revenueEstimate"));
                assertThat(other.get(i).get("growth")).isEqualTo(own.get(i).get("growth"));
            }
        }
    }

    @Test
    void revenueAndGrowthEstimatesDoNotDependOnTheBasis() throws Exception {
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        var gaap = service.equity(tte, EpsMethodology.GAAP).orElseThrow().analysts();
        var normalized = service.equity(tte, EpsMethodology.NORMALIZED).orElseThrow().analysts();

        assertThat(gaap.revenueEstimates()).isNotEmpty().isEqualTo(normalized.revenueEstimates());
        assertThat(gaap.growthEstimates()).isNotEmpty().isEqualTo(normalized.growthEstimates());
        assertThat(gaap.earningsEstimates()).isNotEqualTo(normalized.earningsEstimates());
    }

    @Test
    void appleIsGaapByDefaultAndServesNormalizedOnRequest() {
        var normalized = service.equity(aapl, EpsMethodology.NORMALIZED).orElseThrow();
        var gaap = service.equity(aapl, EpsMethodology.GAAP).orElseThrow();

        assertThat(normalized.analysts().epsMethodology()).contains(EpsMethodology.NORMALIZED);
        assertThat(firstAverage(normalized)).isEqualByComparingTo("2.91057");
        assertThat(gaap.analysts().epsMethodology()).contains(EpsMethodology.GAAP);
        assertThat(firstAverage(gaap)).isEqualByComparingTo("2.91173");
    }

    @Test
    void withoutTheVariantModulesTheListsAreEmptyAndNoBasisIsClaimed() throws Exception {
        // Hand-cut: the TTE.PA capture minus both GAAP modules. Not observed for the variants, but Yahoo
        // omits a requested module it has nothing for under a 200 (TTE.PA's capture lacks secFilings).
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                MockResponse full = super.dispatch(request);
                if (!request.getRequestUrl().encodedPath().startsWith("/v10/finance/quoteSummary/")) {
                    return full;
                }
                String body = full.getBody().readUtf8();
                return new MockResponse().setResponseCode(200)
                        .setBody(withoutModule(withoutModule(body, "earningsTrendGaap"), "earningsHistoryGaap"));
            }
        });
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        var analysts = service.equity(tte, EpsMethodology.GAAP).orElseThrow().analysts();

        assertThat(server.getRequestCount()).isEqualTo(1);
        // The default earningsTrend/earningsHistory did come back (normalized): their EPS is not
        // passed off as GAAP, while revenue and growth estimates, the same on every basis, are kept.
        assertThat(analysts.epsMethodology()).isEmpty();
        assertThat(analysts.earningsEstimates()).isEmpty();
        assertThat(analysts.earningsHistory()).isEmpty();
        assertThat(analysts.epsTrend()).isEmpty();
        assertThat(analysts.epsRevisions()).isEmpty();
        assertThat(analysts.revenueEstimates()).isNotEmpty();
        assertThat(analysts.growthEstimates()).isNotEmpty();
        assertThat(analysts.recommendationKey()).isNotBlank();
    }

    @Test
    void aMethodologyBatchKeepsOrderAndOneRequestPerSymbol() throws Exception {
        Equity tte = instrumentOf("TTE.PA", Equity.class);

        var batch = service.equities(List.of(tte, aapl), EpsMethodology.GAAP);

        assertThat(batch.values()).extracting(d -> d.symbol().value()).containsExactly("TTE.PA", "AAPL");
        assertThat(batch.values()).allSatisfy(d -> assertThat(d.analysts().epsMethodology()).contains(EpsMethodology.GAAP));
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    private static BigDecimal firstAverage(EquityDetail detail) {
        PeriodEstimate first = detail.analysts().earningsEstimates().getFirst();
        return first.average().orElseThrow();
    }

    private static BigDecimal lastEpsActual(EquityDetail detail) {
        EarningsHistoryEntry last = detail.analysts().earningsHistory().getLast();
        return last.epsActual().orElseThrow();
    }

    @Test
    void logsSummaryAndDebugSkipDetail() throws Exception {
        MockWebServer stripped = new MockWebServer();
        stripped.start();
        stripped.setDispatcher(dispatcherWithout("AAPL", "financialData"));
        try {
            var client = new RawQuoteClient(Fixtures.api(stripped, QuoteApi.class), Fixtures.api(stripped, QuoteSummaryApi.class));
            var strippedService = new DetailService(client, Clock.fixed(NOW, ZoneOffset.UTC), 4);

            try (var log = LogCapture.of(DetailService.class)) {
                strippedService.equity(aapl);

                assertThat(log.messages(Level.INFO)).as("a single-instrument lookup is not a batch").isEmpty();
                assertThat(log.messages(Level.DEBUG))
                        .contains("details: 1 symbols: 0 ok, 1 skipped, 0 failed")
                        .anySatisfy(m -> assertThat(m).contains("AAPL detail skipped: missing").contains("financials.totalRevenue"));

                // The DEBUG skip line runs on the fanOut worker thread; its MDC must still carry
                // the per-instrument scope opened inside one(...), not just the batch-level one.
                ILoggingEvent debugEvent =
                        log.events().stream().filter(e -> e.getLevel() == Level.DEBUG).findFirst().orElseThrow();
                assertThat(debugEvent.getMDCPropertyMap())
                        .containsEntry(LogContext.OP, "details")
                        .containsEntry(LogContext.SYMBOL, "AAPL");
            }
        } finally {
            stripped.shutdown();
        }
    }

    @Test
    void logsOneInfoSummaryPerMultiSymbolBatch() throws Exception {   // final review, finding 4
        Equity plug = instrumentOf("PLUG", Equity.class);
        try (var log = LogCapture.of(DetailService.class)) {
            service.equities(List.of(aapl, plug));

            assertThat(log.messages(Level.INFO)).containsExactly("details: 2 symbols: 2 ok, 0 skipped, 0 failed");
        }
    }

    private static <I extends Instrument> I instrumentOf(String symbol, Class<I> as) throws Exception {
        MockWebServer setup = new MockWebServer();
        setup.start();
        setup.setDispatcher(defaultDispatcher());
        try {
            var client = new RawQuoteClient(Fixtures.api(setup, QuoteApi.class), Fixtures.api(setup, QuoteSummaryApi.class));
            var instruments = new InstrumentService(client, Clock.fixed(NOW, ZoneOffset.UTC));
            return instruments.instruments(List.of(Symbol.of(symbol)), as).outcomes().getFirst().orElseThrow();
        } finally {
            setup.shutdown();
        }
    }

    private static Dispatcher defaultDispatcher() {
        return new YahooDispatcher();
    }

    /** As {@link #defaultDispatcher()}, but {@code moduleToDrop} is stripped from {@code symbol}'s captured response. */
    private static Dispatcher dispatcherWithout(String symbol, String moduleToDrop) {
        Dispatcher fallback = defaultDispatcher();
        return new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
                var url = request.getRequestUrl();
                if (url.encodedPath().equals("/v7/finance/quote") || !url.pathSegments().getLast().equals(symbol)) {
                    return fallback.dispatch(request);
                }
                String body = Fixtures.load("instruments/qs_" + InstrumentFixtures.safe(symbol) + ".json");
                return new MockResponse().setResponseCode(200).setBody(withoutModule(body, moduleToDrop));
            }
        };
    }

    private static String withoutModule(String body, String moduleName) {
        JsonMapper mapper = YahooJsonMapper.create();
        JsonNode root = mapper.readTree(body);
        ((ObjectNode) root.at("/quoteSummary/result/0")).remove(moduleName);
        return mapper.writeValueAsString(root);
    }
}
