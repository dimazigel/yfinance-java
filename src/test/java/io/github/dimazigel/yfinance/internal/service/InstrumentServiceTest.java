package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.instrument.*;
import io.github.dimazigel.yfinance.internal.api.QuoteApi;
import io.github.dimazigel.yfinance.internal.api.QuoteSummaryApi;
import io.github.dimazigel.yfinance.internal.http.RawQuoteClient;
import io.github.dimazigel.yfinance.internal.http.YahooJsonMapper;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.InstrumentFixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.testsupport.YahooDispatcher;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class InstrumentServiceTest {

    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");
    private static final JsonMapper JSON = YahooJsonMapper.create();
    private MockWebServer server;
    private RawQuoteClient client;
    private InstrumentService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        server.setDispatcher(new YahooDispatcher());
        client = new RawQuoteClient(Fixtures.api(server, QuoteApi.class), Fixtures.api(server, QuoteSummaryApi.class));
        service = new InstrumentService(client, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void classifiesEveryClassInOneBatchWithoutFallbackRequests() {
        // Complete rows; EURUSD=X's volume is Yahoo's 0, which is kept and costs no fallback
        var batch = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("SPY"), Symbol.of("VFIAX"), Symbol.of("^GSPC"),
                Symbol.of("BTC-USD"), Symbol.of("EURUSD=X"), Symbol.of("ES=F")));

        assertThat(batch.values()).extracting(Instrument::assetClass).containsExactly(AssetClass.EQUITY, AssetClass.ETF,
                AssetClass.MUTUAL_FUND, AssetClass.INDEX, AssetClass.CRYPTO, AssetClass.FX, AssetClass.FUTURE);
        assertThat(batch.values()).allSatisfy(i -> assertThat(i.fetchedAt()).isEqualTo(NOW));
        assertThat(server.getRequestCount()).as("one v7 call, no quoteSummary").isEqualTo(1);
    }

    @Test
    void unknownSymbolIsSkippedNotFailed() {
        var batch = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("NO_SUCH_SYMBOL_XYZ")));
        assertThat(batch.get(Symbol.of("NO_SUCH_SYMBOL_XYZ"))).containsInstanceOf(Outcome.Skipped.class)
                .get().satisfies(o -> assertThat(((Outcome.Skipped<Instrument>) o).reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL));
        assertThat(batch.failed()).isEmpty();
        assertThatThrownBy(() -> service.instrument(Symbol.of("NO_SUCH_SYMBOL_XYZ"))).isInstanceOf(YFDataException.class);
    }

    @Test
    void ucitsEtfTriggersExactlyOneFallbackRequestAndClassifies() throws Exception {
        // CSPX.L's v7 row has neither ytdReturn nor trailingThreeMonthReturns; both live only in
        // fundPerformance.trailingReturns (qs_CSPX_L.json), so the fallback must actually request
        // that module — not just the base price/summaryDetail/quoteType trio — or this always
        // downgrades, as the 282-symbol live survey found for every UCITS ETF before this fix.
        var batch = service.instruments(List.of(Symbol.of("CSPX.L"), Symbol.of("SPY")));
        assertThat(batch.values()).allSatisfy(i -> assertThat(i).isInstanceOf(Etf.class));
        assertThat(server.getRequestCount()).as("v7 + one quoteSummary for CSPX.L only").isEqualTo(2);

        server.takeRequest(); // the v7 batch call
        String modules = server.takeRequest().getRequestUrl().queryParameter("modules");
        assertThat(modules).contains("fundPerformance");
    }

    @Test
    void aRowShortOfARequiredFieldIsDowngradedWithTheMissingFieldNamed() {
        // APC.SG, Apple's Stuttgart listing: no financialCurrency in v7, and quoteSummary has no financialData
        Instrument thin = service.instrument(Symbol.of("APC.SG"));
        assertThat(thin).isInstanceOfSatisfying(Unclassified.class, u -> {
            assertThat(u.attempted()).contains(AssetClass.EQUITY);
            assertThat(u.missing()).containsExactly("financialCurrency");
            assertThat(u.core().price()).isPositive();   // the universal core is still there
        });
        assertThat(server.getRequestCount()).as("fallback was tried before downgrading").isEqualTo(2);
    }

    @Test
    void missingSizeFieldsCostAFallbackButNeverADowngrade() {
        // BAC-PL (preferred share: no market cap or implied shares, a share count of 0) and RELIANCE.NS /
        // ^BSESN as a US client got them on 2026-12-08 (no market cap or share counts; no volume). Each
        // lacks a region-withheld field quoteSummary could supply, so each costs the fallback; their
        // quoteSummary lacks it too, so the fields stay empty — and the instruments stay typed.
        try (var log = LogCapture.of(InstrumentService.class)) {
            var batch = service.instruments(List.of(Symbol.of("BAC-PL"), Symbol.of("RELIANCE.NS"), Symbol.of("^BSESN")));

            assertThat(batch.get(Symbol.of("BAC-PL")).orElseThrow().orElseThrow()).isInstanceOfSatisfying(Equity.class, e -> {
                assertThat(e.valuation().marketCap()).isEmpty();
                assertThat(e.valuation().sharesOutstanding()).as("Yahoo's 0 is dropped").isEmpty();
                assertThat(e.valuation().impliedSharesOutstanding()).isEmpty();
            });
            assertThat(batch.get(Symbol.of("RELIANCE.NS")).orElseThrow().orElseThrow()).isInstanceOfSatisfying(Equity.class, e -> {
                assertThat(e.valuation().marketCap()).isEmpty();
                assertThat(e.valuation().sharesOutstanding()).isEmpty();
                assertThat(e.valuation().impliedSharesOutstanding()).isEmpty();
            });
            assertThat(batch.get(Symbol.of("^BSESN")).orElseThrow().orElseThrow()).isInstanceOfSatisfying(Index.class,
                    i -> assertThat(i.session().volume()).isEmpty());
            assertThat(server.getRequestCount()).as("the v7 call + one fallback per symbol").isEqualTo(4);
            assertThat(log.messages(Level.INFO)).containsExactly("instruments: 3 symbols: 3 ok, 0 skipped, 0 failed; fallbacks=3");
            assertThat(log.messages(Level.DEBUG)).contains("BAC-PL: dropped Yahoo's 0 placeholder for [sharesOutstanding]");
        }
    }

    @Test
    void sizeFieldsTheRowLacksAreCompletedFromQuoteSummary() throws Exception {
        // No live symbol was found whose quoteSummary carries a size field its v7 row lacks (about 420
        // probed on 2026-12-08, from the UAE); so this takes AAPL's real v7 row with the four
        // region-withheld fields removed in the test, and AAPL's real quoteSummary capture.
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getRequestUrl().encodedPath().equals("/v7/finance/quote")) {
                    ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
                    row.remove(List.of("marketCap", "sharesOutstanding", "impliedSharesOutstanding", "regularMarketVolume"));
                    var body = JSON.createObjectNode();
                    body.putObject("quoteResponse").putArray("result").add(row);
                    return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body.toString());
                }
                return super.dispatch(request);
            }
        });

        Instrument apple = service.instrument(Symbol.of("AAPL"));

        var qs = InstrumentFixtures.qsModules("AAPL");
        assertThat(apple).isInstanceOfSatisfying(Equity.class, e -> {
            assertThat(e.valuation().marketCap()).contains(qs.get("price").path("marketCap").decimalValue());
            assertThat(e.valuation().sharesOutstanding()).contains(qs.get("defaultKeyStatistics").path("sharesOutstanding").longValue());
            assertThat(e.valuation().impliedSharesOutstanding())
                    .contains(qs.get("defaultKeyStatistics").path("impliedSharesOutstanding").longValue());
            assertThat(e.session().volume()).contains(qs.get("price").path("regularMarketVolume").longValue());
        });
        assertThat(server.getRequestCount()).as("v7 + one quoteSummary").isEqualTo(2);
        server.takeRequest();
        assertThat(server.takeRequest().getRequestUrl().queryParameter("modules")).contains("price", "defaultKeyStatistics");
    }

    @Test
    void aZeroShareCountInTheRowCostsTheFallbackAndQuoteSummaryWins() throws Exception {
        // AAPL's real v7 row with sharesOutstanding set to 0 in the test (BAC-PL sends 0 but also lacks
        // marketCap, so it would fall back anyway): the 0 alone triggers the fallback, and the real
        // quoteSummary value replaces it, so nothing is reported as dropped.
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getRequestUrl().encodedPath().equals("/v7/finance/quote")) {
                    ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
                    row.put("sharesOutstanding", 0);
                    var body = JSON.createObjectNode();
                    body.putObject("quoteResponse").putArray("result").add(row);
                    return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body.toString());
                }
                return super.dispatch(request);
            }
        });

        try (var log = LogCapture.of(InstrumentService.class)) {
            Instrument apple = service.instrument(Symbol.of("AAPL"));

            long fromQs = InstrumentFixtures.qsModules("AAPL").get("defaultKeyStatistics").path("sharesOutstanding").longValue();
            assertThat(apple).isInstanceOfSatisfying(Equity.class, e -> assertThat(e.valuation().sharesOutstanding()).contains(fromQs));
            assertThat(server.getRequestCount()).as("v7 + one quoteSummary").isEqualTo(2);
            assertThat(log.messages(Level.DEBUG)).noneSatisfy(m -> assertThat(m).contains("0 placeholder"));
        }
    }

    @Test
    void aFailedFallbackForAnOptionalFieldFailsTheSymbol() {
        // RELIANCE.NS's row meets the Equity guarantee but lacks the size fields; the fallback for them
        // meets a misrouted path's 404 (C15). The symbol fails (retryable per the exception), as for a
        // fallback after a missing required field — never a silently thinner Equity.
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return request.getRequestUrl().encodedPath().startsWith("/v10/finance/quoteSummary/")
                        ? Captures.chart("misroute").response()
                        : super.dispatch(request);
            }
        });

        var batch = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("RELIANCE.NS")));

        assertThat(batch.get(Symbol.of("AAPL"))).containsInstanceOf(Outcome.Ok.class);
        assertThat(batch.failed()).singleElement().satisfies(f -> assertThat(f.symbol()).isEqualTo(Symbol.of("RELIANCE.NS")));
        assertThat(server.getRequestCount()).as("v7 + RELIANCE.NS's fallback").isEqualTo(2);
    }

    @Test
    void aFallbackThatMeetsABare404FailsThatSymbol() {   // D9: a 404 that is not quoteSummary's Not Found envelope
        // APC.SG's v7 row lacks financialCurrency, so it costs a quoteSummary fallback; that fallback meets a
        // misrouted path's 404 (C15). AAPL's complete row needs no fallback and stays Ok.
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return request.getRequestUrl().encodedPath().startsWith("/v10/finance/quoteSummary/")
                        ? Captures.chart("misroute").response()
                        : super.dispatch(request);
            }
        });

        var batch = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("APC.SG")));

        assertThat(batch.get(Symbol.of("AAPL"))).containsInstanceOf(Outcome.Ok.class);
        assertThat(batch.failed()).singleElement().satisfies(f -> {
            assertThat(f.symbol()).isEqualTo(Symbol.of("APC.SG"));
            assertThat(f.error()).isInstanceOfSatisfying(YFHttpException.class, e -> assertThat(e.status()).isEqualTo(404));
        });
        assertThat(server.getRequestCount()).as("v7 + the one fallback").isEqualTo(2);
    }

    @Test
    void deadQuoteTypeNoneIsUnknown() {
        var batch = service.instruments(List.of(Symbol.of("RIDE")));
        assertThat(batch.skipped()).singleElement().satisfies(s -> assertThat(s.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL));
    }

    @Test
    void typedOverloadSkipsOtherClassesAndDowngrades() {
        var equities = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("SPY"), Symbol.of("APC.SG")), Equity.class);
        assertThat(equities.values()).singleElement().satisfies(e -> assertThat(e.symbol()).isEqualTo(Symbol.of("AAPL")));
        assertThat(equities.skipped()).extracting(Outcome.Skipped::reason).containsExactly(SkipReason.WRONG_ASSET_CLASS, SkipReason.DOWNGRADED);
    }

    @Test
    void matchesRowsToRequestedSymbolsCaseInsensitively() {   // Review Focus 2
        var batch = service.instruments(List.of(Symbol.of("aapl")));
        assertThat(batch.values()).singleElement().satisfies(i -> assertThat(i.symbol()).isEqualTo(Symbol.of("AAPL")));
    }

    @Test
    void duplicatesYieldDuplicateOutcomes() {   // Review Focus 3
        var batch = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("AAPL")));
        assertThat(batch.size()).isEqualTo(2);
        assertThat(batch.values()).hasSize(2);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void emptyInputMakesNoRequest() {   // Review Focus 3
        assertThat(service.instruments(List.of()).size()).isZero();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void transportFailureOnFallbackIsFailedNotThrown() throws Exception {
        server.shutdown();   // v7 itself fails: every symbol Failed, nothing thrown
        var batch = service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("SPY")));
        assertThat(batch.failed()).hasSize(2);
    }

    @Test
    void aFailedChunkFailsOnlyItsOwnSymbols() throws Exception {   // robustness review, item 5
        var v7Calls = new AtomicInteger();
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                if (request.getRequestUrl().encodedPath().equals("/v7/finance/quote") && v7Calls.incrementAndGet() == 2) {
                    return new MockResponse().setResponseCode(500).setBody("<html>Yahoo! - Error report</html>");
                }
                return super.dispatch(request);
            }
        });
        var symbols = new ArrayList<Symbol>();
        symbols.add(Symbol.of("AAPL"));                                              // chunk 1: AAPL + 99 unknown
        IntStream.range(1, 249).forEach(i -> symbols.add(Symbol.of("S" + i)));       // chunk 2: 100 unknown (500s)
        symbols.add(Symbol.of("SPY"));                                               // chunk 3: 49 unknown + SPY

        var batch = service.instruments(symbols);

        assertThat(batch.size()).isEqualTo(250);
        assertThat(batch.outcomes()).extracting(Outcome::symbol).containsExactlyElementsOf(symbols);
        assertThat(batch.values()).extracting(Instrument::symbol).containsExactly(Symbol.of("AAPL"), Symbol.of("SPY"));
        assertThat(batch.failed()).hasSize(100).allSatisfy(f -> {
            assertThat(Integer.parseInt(f.symbol().value().substring(1))).isBetween(100, 199);
            assertThat(f.error().getMessage()).contains("500");
        });
        assertThat(batch.skipped()).hasSize(148).allSatisfy(s -> assertThat(s.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL));
        assertThat(server.getRequestCount()).as("three chunks, no fallbacks").isEqualTo(3);
        assertThat(server.takeRequest().getRequestUrl().queryParameter("symbols").split(",")).hasSize(100);
        assertThat(server.takeRequest().getRequestUrl().queryParameter("symbols").split(",")).hasSize(100);
        assertThat(server.takeRequest().getRequestUrl().queryParameter("symbols").split(",")).hasSize(50);
    }

    @Test
    void fallbacksRunConcurrentlyAndAreCounted() {   // robustness review, item 5
        // Three UCITS-style ETFs (CSPX.L's row under three symbols), each needing the quoteSummary
        // fallback; the fallbacks are fanned out with the configured concurrency, not run one after
        // another on the calling thread.
        Duration latency = Duration.ofMillis(300);
        var inFlight = new AtomicInteger();
        var maxInFlight = new AtomicInteger();
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getRequestUrl().encodedPath();
                if (path.equals("/v7/finance/quote")) {
                    var rows = JSON.createArrayNode();
                    for (String symbol : request.getRequestUrl().queryParameter("symbols").split(",")) {
                        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("CSPX.L").deepCopy();
                        rows.add(row.put("symbol", symbol));
                    }
                    var body = JSON.createObjectNode();
                    body.putObject("quoteResponse").set("result", rows);
                    return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body.toString());
                }
                if (path.startsWith("/v10/finance/quoteSummary/")) {
                    maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
                    try {
                        Thread.sleep(latency.toMillis());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        inFlight.decrementAndGet();
                    }
                    return Fixtures.jsonResponse("instruments/qs_CSPX_L.json");
                }
                return super.dispatch(request);
            }
        });
        var concurrent = new InstrumentService(client, Clock.fixed(NOW, ZoneOffset.UTC), 3);
        var symbols = List.of(Symbol.of("X1.L"), Symbol.of("X2.L"), Symbol.of("X3.L"));

        try (var log = LogCapture.of(InstrumentService.class)) {
            var batch = concurrent.instruments(symbols);

            assertThat(batch.values()).hasSize(3).allSatisfy(i -> assertThat(i).isInstanceOf(Etf.class));
            assertThat(batch.outcomes()).extracting(Outcome::symbol).containsExactlyElementsOf(symbols);
            assertThat(server.getRequestCount()).as("one v7 call + one fallback per symbol").isEqualTo(4);
            assertThat(maxInFlight.get()).as("fallbacks overlap").isGreaterThan(1);
            assertThat(log.messages(Level.INFO)).containsExactly("instruments: 3 symbols: 3 ok, 0 skipped, 0 failed; fallbacks=3");
        }
    }

    @Test
    void logsOneSummaryPerBatchAndDowngradesAtDebug() {
        try (var log = LogCapture.of(InstrumentService.class)) {
            service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("APC.SG"), Symbol.of("RIDE")));

            // APC.SG (no financialCurrency) and RIDE (quoteType NONE, no price) each cost a fallback request
            assertThat(server.getRequestCount()).isEqualTo(3);
            assertThat(log.messages(Level.INFO)).containsExactly("instruments: 3 symbols: 2 ok, 1 skipped, 0 failed; fallbacks=2");
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m).startsWith("APC.SG downgraded from EQUITY: missing [financialCurrency]"));
            assertThat(log.messages(Level.WARN)).isEmpty();
        }
    }

    @Test
    void singleSymbolLookupLogsItsSummaryAtDebugNotInfo() {   // final review, finding 4
        try (var log = LogCapture.of(InstrumentService.class)) {
            service.instrument(Symbol.of("AAPL"));

            assertThat(log.messages(Level.INFO)).as("INFO is per batch, never per symbol").isEmpty();
            assertThat(log.messages(Level.DEBUG)).contains("instruments: 1 symbols: 1 ok, 0 skipped, 0 failed; fallbacks=0");
        }
    }

    @Test
    void logsTheSummaryWhenTheWholeBatchFails() throws Exception {
        server.shutdown();
        try (var log = LogCapture.of(InstrumentService.class)) {
            service.instruments(List.of(Symbol.of("AAPL"), Symbol.of("SPY")));
            assertThat(log.messages(Level.INFO)).containsExactly("instruments: 2 symbols: 0 ok, 0 skipped, 2 failed; fallbacks=0");
        }
    }
}
