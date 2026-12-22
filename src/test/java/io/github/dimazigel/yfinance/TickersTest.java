package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import io.github.dimazigel.yfinance.batch.Batch;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFGranularityMismatchException;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import io.github.dimazigel.yfinance.exception.YFSkippedException;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.market.Dividend;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.Instruments;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.testsupport.YahooDispatcher;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TickersTest {

    private MockWebServer server;
    private YFinance yf;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        server.setDispatcher(new YahooDispatcher());
        yf = YFinance.fromApis(Fixtures.apis(server));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void fetchFansOutAnyTickerMethodIntoABatch() {
        Batch<List<Dividend>> batch = yf.tickers("AAPL", "MSFT").fetch(Ticker::dividends);

        assertThat(batch.outcomes()).extracting(Outcome::symbol).containsExactly(Symbol.of("AAPL"), Symbol.of("MSFT"));
        assertThat(batch.values()).hasSize(2).allSatisfy(dividends -> assertThat(dividends).hasSize(55));
        assertThat(batch.get(Symbol.of("MSFT"))).containsInstanceOf(Outcome.Ok.class);
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void fetchTurnsALibraryExceptionIntoFailedWithThatException() {
        var rateLimited = new YFRateLimitException("slow down", null);

        var batch = yf.tickers("AAPL", "MSFT").fetch(t -> {
            if (t.symbol().value().equals("MSFT")) {
                throw rateLimited;
            }
            return t.symbol().value();
        });

        assertThat(batch.values()).containsExactly("AAPL");
        assertThat(batch.failed()).singleElement().satisfies(f -> {
            assertThat(f.symbol()).isEqualTo(Symbol.of("MSFT"));
            assertThat(f.error()).isSameAs(rateLimited);
        });
        assertThat(batch.skipped()).as("a transport failure is never a skip").isEmpty();
    }

    @Test
    void fetchKeepsSkippedDistinctFromFailed() {   // final review, finding 3
        var unknown = yf.tickers("AAPL", YahooDispatcher.UNKNOWN).fetch(Ticker::instrument);
        assertThat(unknown.values()).singleElement().satisfies(i -> assertThat(i.assetClass()).isEqualTo(AssetClass.EQUITY));
        assertThat(unknown.failed()).as("an unknown symbol is not retryable").isEmpty();
        assertThat(unknown.skipped()).singleElement().satisfies(s -> {
            assertThat(s.symbol()).isEqualTo(Symbol.of(YahooDispatcher.UNKNOWN));
            assertThat(s.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL);
        });

        var wrongClass = yf.tickers("AAPL").fetch(t -> t.as(Etf.class));
        assertThat(wrongClass.skipped()).singleElement().satisfies(s -> {
            assertThat(s.reason()).isEqualTo(SkipReason.WRONG_ASSET_CLASS);
            assertThat(s.detail()).isEqualTo("EQUITY");
        });

        var downgraded = yf.tickers("APC.SG").fetch(t -> t.as(Equity.class));   // the thin listing fails financialCurrency
        assertThat(downgraded.skipped()).singleElement().satisfies(s -> {
            assertThat(s.reason()).isEqualTo(SkipReason.DOWNGRADED);
            assertThat(s.detail()).isEqualTo("UNCLASSIFIED");
        });

        Equity vanished = Instruments.equity("GONE");   // classified earlier; quoteSummary no longer answers
        var gone = yf.tickers("GONE").fetch(t -> t.detail(vanished));
        assertThat(gone.skipped()).singleElement().satisfies(s -> assertThat(s.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL));
    }

    @Test
    void fetchTurnsNullAndRuntimeFailuresIntoFailed() {
        var batch = yf.tickers("AAPL", "MSFT").fetch(t -> {
            if (t.symbol().value().equals("AAPL")) {
                return null;
            }
            throw new IllegalStateException("mapper bug");
        });

        assertThat(batch.get(Symbol.of("AAPL"))).get().isInstanceOfSatisfying(Outcome.Failed.class, f -> {
            assertThat(f.error()).isExactlyInstanceOf(YFDataException.class).hasMessageContaining("no data");
            assertThat(f.isRetryable()).isFalse();
        });
        assertThat(batch.get(Symbol.of("MSFT"))).get().isInstanceOfSatisfying(Outcome.Failed.class, f -> {
            assertThat(f.error()).isExactlyInstanceOf(YFDataException.class).hasCauseInstanceOf(IllegalStateException.class);
            assertThat(f.isRetryable()).isFalse();
        });
        assertThat(batch.values()).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void instrumentsIsOneBatchedRequestNotAFanOut() {
        var batch = yf.tickers("AAPL", "SPY", YahooDispatcher.UNKNOWN).instruments();

        assertThat(batch.size()).isEqualTo(3);
        assertThat(batch.values()).extracting(Instrument::assetClass).containsExactly(AssetClass.EQUITY, AssetClass.ETF);
        assertThat(batch.skipped()).hasSize(1);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void historiesKeepOrderAndIsolateFailures() {
        var batch = yf.tickers("AAPL", YahooDispatcher.UNKNOWN).histories(Range.ONE_MONTH, Interval.ONE_DAY);

        assertThat(batch.outcomes()).extracting(Outcome::symbol).containsExactly(Symbol.of("AAPL"), Symbol.of(YahooDispatcher.UNKNOWN));
        assertThat(batch.values()).singleElement().satisfies(h -> assertThat(h.bars()).hasSize(3527));
        assertThat(batch.failed()).isEmpty();
        assertThat(batch.skipped()).singleElement().satisfies(s -> {
            assertThat(s.symbol()).isEqualTo(Symbol.of(YahooDispatcher.UNKNOWN));
            assertThat(s.reason()).isEqualTo(SkipReason.NO_DATA);
        });
        assertThatThrownBy(() -> batch.outcomes().getLast().orElseThrow())
                .isInstanceOfSatisfying(YFSkippedException.class, e -> assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA));
    }

    @Test
    void aGranularityMismatchInABatchIsFailedNotSkipped() {   // Review Focus 2
        try (var log = LogCapture.of(Tickers.class)) {
            var batch = yf.tickers("AAPL", YahooDispatcher.COARSE).histories(Range.MAX, Interval.ONE_DAY);

            assertThat(batch.skipped()).isEmpty();
            assertThat(batch.values()).hasSize(1);
            assertThat(batch.failed()).singleElement().satisfies(f -> {
                assertThat(f.symbol()).isEqualTo(Symbol.of(YahooDispatcher.COARSE));
                assertThat(f.error()).isInstanceOf(YFGranularityMismatchException.class);
                assertThat(f.isRetryable()).isFalse();
            });
            assertThat(log.messages(Level.DEBUG)).singleElement().satisfies(m ->
                    assertThat(m).startsWith(YahooDispatcher.COARSE + " failed: YFGranularityMismatchException:"));
        }
    }

    @Test
    void historiesWithQueryUsesAnExplicitWindowAndKeepsOrder() {
        var query = HistoryQuery.of(Interval.ONE_DAY)
                .period(Instant.parse("2012-01-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z")) // holds C2
                .build();

        var batch = yf.tickers("AAPL", YahooDispatcher.UNKNOWN).histories(query);

        assertThat(batch.outcomes()).extracting(Outcome::symbol).containsExactly(Symbol.of("AAPL"), Symbol.of(YahooDispatcher.UNKNOWN));
        assertThat(batch.values()).singleElement().satisfies(h -> assertThat(h.bars()).hasSize(3527));
        assertThat(batch.failed()).isEmpty();
        assertThat(batch.skipped()).singleElement().satisfies(s -> {
            assertThat(s.symbol()).isEqualTo(Symbol.of(YahooDispatcher.UNKNOWN));
            assertThat(s.reason()).isEqualTo(SkipReason.NO_DATA);
        });
    }

    @Test
    void fanOutRespectsConcurrencyBound() {
        var inFlight = new AtomicInteger();
        var maxInFlight = new AtomicInteger();
        server.setDispatcher(new YahooDispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                int current = inFlight.incrementAndGet();
                maxInFlight.accumulateAndGet(current, Math::max);
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    inFlight.decrementAndGet();
                }
                return super.dispatch(request);
            }
        });

        var batch = yf.tickers("AAPL", "MSFT", "GOOG", "AMZN", "META", "NFLX")
                .withConcurrency(2)
                .histories(Range.ONE_MONTH, Interval.ONE_DAY);

        assertThat(batch.values()).hasSize(6);
        assertThat(maxInFlight.get()).isLessThanOrEqualTo(2);
    }

    @Test
    void tickersTakeAnyCollectionAndKeepItsIterationOrder() {
        var set = new LinkedHashSet<>(List.of(Symbol.of("MSFT"), Symbol.of("AAPL")));
        var list = List.of(Symbol.of("AAPL"), Symbol.of("MSFT"));

        var fromSet = yf.tickers(set);
        var fromList = yf.tickers(list);

        assertThat(fromSet.symbols()).containsExactly(Symbol.of("MSFT"), Symbol.of("AAPL"));
        assertThat(fromList.symbols()).containsExactly(Symbol.of("AAPL"), Symbol.of("MSFT"));
        assertThat(fromSet.fetch(Ticker::dividends).outcomes()).extracting(Outcome::symbol)
                .containsExactly(Symbol.of("MSFT"), Symbol.of("AAPL"));
        assertThat(fromList.fetch(Ticker::dividends).outcomes()).extracting(Outcome::symbol)
                .containsExactly(Symbol.of("AAPL"), Symbol.of("MSFT"));
    }

    @Test
    void tickersCopyTheCollection() {
        var set = new LinkedHashSet<>(List.of(Symbol.of("AAPL")));
        var tickers = yf.tickers(set);

        set.add(Symbol.of("MSFT"));

        assertThat(tickers.symbols()).containsExactly(Symbol.of("AAPL"));
    }

    @Test
    void concurrencyMustBePositive() {
        var tickers = yf.tickers("AAPL");
        assertThatThrownBy(() -> tickers.withConcurrency(0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(tickers.ticker(Symbol.of("MSFT")).symbol()).isEqualTo(Symbol.of("MSFT"));
    }

    @Test
    void emptyTickersFetchNothing() {
        var batch = yf.tickers().fetch(Ticker::dividends);

        assertThat(batch.size()).isZero();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void fanOutLogsASummaryAndEachSkipOnTheWorkerThreadWithItsScope() {
        try (var log = LogCapture.of(Tickers.class)) {
            yf.tickers("AAPL", YahooDispatcher.UNKNOWN).histories(Range.ONE_MONTH, Interval.ONE_DAY);

            assertThat(log.messages(Level.INFO)).singleElement().satisfies(m ->
                    assertThat(m).matches("Fetched 2 symbols: 1 ok, 1 skipped, 0 failed in \\d+ ms"));
            assertThat(log.messages(Level.DEBUG)).singleElement().satisfies(m ->
                    assertThat(m).startsWith(YahooDispatcher.UNKNOWN + " skipped: NO_DATA ("));
            assertThat(log.messages(Level.WARN)).isEmpty();

            // MDC is thread-local: the skip line runs on the fan-out worker, whose scope must name the symbol.
            ILoggingEvent skip = log.events().stream().filter(e -> e.getLevel() == Level.DEBUG).findFirst().orElseThrow();
            assertThat(skip.getMDCPropertyMap())
                    .containsEntry(LogContext.OP, "fetch")
                    .containsEntry(LogContext.SYMBOL, YahooDispatcher.UNKNOWN);
        }
    }
}
