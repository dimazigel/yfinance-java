package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.enums.EarningsTiming;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.enums.EventType;
import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.LookupType;
import io.github.dimazigel.yfinance.enums.NewsTab;
import io.github.dimazigel.yfinance.enums.OptionType;
import io.github.dimazigel.yfinance.enums.PredefinedScreen;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.enums.SectorKey;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFClassMismatchException;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFSkippedException;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.http.AdaptiveRateLimitConfig;
import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Crypto;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Future;
import io.github.dimazigel.yfinance.instrument.FxPair;
import io.github.dimazigel.yfinance.instrument.Index;
import io.github.dimazigel.yfinance.instrument.MutualFund;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.news.NewsItem;
import io.github.dimazigel.yfinance.screener.EquityScreenField;
import io.github.dimazigel.yfinance.screener.EtfScreenField;
import io.github.dimazigel.yfinance.screener.FundScreenField;
import io.github.dimazigel.yfinance.screener.ScreenOptions;
import io.github.dimazigel.yfinance.screener.ScreenQuery;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Smoke tests that hit the real Yahoo Finance API. Excluded from the default {@code test} task;
 * run with {@code ./gradlew integrationTest} (also weekly in CI, see {@code live.yml}; the drift
 * detector over the wide 282-symbol survey lives separately in {@link GuaranteeDriftTest}).
 *
 * <p>Assertions are intentionally loose — they verify shape and types, not exact (changing)
 * values, and target each class's <em>guaranteed</em> (non-null) fields and the documented
 * {@code Optional}s (present/empty), never exact prices. Coverage goal: every public entry point on
 * {@link YFinance}, {@link Ticker} and {@link Tickers}, every one of the seven typed instrument
 * classes, non-US and non-equity instruments, the {@code Optional} paths, and the error paths that
 * surface Yahoo's own message.
 */
@Tag("live")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LiveYahooIntegrationTest {

    /** One instrument per class, plus a UCITS ETF and a preferred share, classified in one request. */
    private static final List<Symbol> CLASSIFICATION_SYMBOLS = List.of(
            Symbol.of("AAPL"), Symbol.of("SPY"), Symbol.of("VFIAX"), Symbol.of("^GSPC"),
            Symbol.of("BTC-USD"), Symbol.of("EURUSD=X"), Symbol.of("ES=F"),
            Symbol.of("CSPX.L"), Symbol.of("BAC-PL"));

    private YFinance yf;
    private Ticker aapl;
    private Equity aaplEquity;
    private io.github.dimazigel.yfinance.batch.Batch<io.github.dimazigel.yfinance.instrument.Instrument> classified;

    @BeforeAll
    void setUp() {
        yf = YFinance.create();
        aapl = yf.ticker("AAPL");
        classified = yf.instruments(CLASSIFICATION_SYMBOLS);
        aaplEquity = (Equity) classified.get(Symbol.of("AAPL")).orElseThrow().orElseThrow();
    }

    @AfterAll
    void tearDown() {
        yf.close();
    }

    @Nested
    class Instruments {

        @Test
        void equityHasItsGuaranteedFields() {
            assertThat(aaplEquity.symbol()).isEqualTo(Symbol.of("AAPL"));
            assertThat(aaplEquity.core().currency().code()).isEqualTo("USD");
            assertThat(aaplEquity.core().price()).isPositive();
            // A fraction, whichever endpoint supplied it: a daily move of 100 % or more would mean a unit slipped
            assertThat(aaplEquity.core().changePercent().abs()).isLessThan(java.math.BigDecimal.ONE);
            assertThat(aaplEquity.session().open()).isPositive();
            assertThat(aaplEquity.valuation().marketCap()).hasValueSatisfying(c -> assertThat(c).isPositive());
            assertThat(aaplEquity.valuation().sharesOutstanding()).hasValueSatisfying(n -> assertThat(n).isPositive());
            assertThat(aaplEquity.valuation().financialCurrency().code()).isEqualTo("USD");
            // Either is empty at times: the next one until Yahoo names it, the last once Yahoo moves its timestamp on
            aaplEquity.nextEarnings().ifPresent(n -> assertThat(n.windowEnd()).isAfter(Instant.now().minus(Duration.ofDays(2))));
            aaplEquity.lastEarnings().ifPresent(l -> assertThat(l).isBefore(Instant.now()));
            assertThat(aaplEquity.nextEarnings().isPresent() || aaplEquity.lastEarnings().isPresent()).isTrue();
        }

        @Test
        void etfHasItsGuaranteedFields() {
            var spy = (Etf) classified.get(Symbol.of("SPY")).orElseThrow().orElseThrow();
            assertThat(spy.core().currency().code()).isEqualTo("USD");
            assertThat(spy.session().volume()).hasValueSatisfying(v -> assertThat(v).isPositive());
            assertThat(spy.ytdReturn()).isNotNull();
            assertThat(spy.threeMonthReturn()).isNotNull();
        }

        @Test
        void mutualFundHasItsGuaranteedFields() {
            var vfiax = (MutualFund) classified.get(Symbol.of("VFIAX")).orElseThrow().orElseThrow();
            assertThat(vfiax.netAssets()).isPositive();
            assertThat(vfiax.expenseRatio()).isNotNull();
            assertThat(vfiax.yield()).isNotNull();
            assertThat(vfiax.dividendRate()).isNotNull();
            assertThat(vfiax.ytdReturn()).isNotNull();
            assertThat(vfiax.threeMonthReturn()).isNotNull();
        }

        @Test
        void equitiesCarryTheirAnnouncedCorporateActions() {
            // yfinance#3073: read from the v7 row. Frequent payers, so most days some hold an announced dividend;
            // the count is printed, not asserted, because it depends on the day (five of these had one on 2026-12-07).
            var batch = yf.instruments(List.of(Symbol.of("MAIN"), Symbol.of("ARCC"), Symbol.of("STAG"), Symbol.of("2914.T"),
                    Symbol.of("TTE.PA"), Symbol.of("O")), Equity.class);
            var actions = batch.values().stream().flatMap(e -> e.corporateActions().stream()).toList();
            System.out.printf("announced corporate actions: %d %s%n", actions.size(), actions);
            LocalDate today = LocalDate.now(ZoneId.of("UTC"));
            assertThat(actions).allSatisfy(a -> {
                assertThat(a.date()).isBetween(today.minusDays(120), today.plusDays(400));
                switch (a.type()) {
                    case DIVIDEND -> assertThat(a.amount()).hasValueSatisfying(v -> assertThat(v).isPositive());
                    case SPLIT -> assertThat(a.splitRatio()).isPresent();
                }
            });
        }

        @Test
        void indexHasItsGuaranteedFields() {
            var gspc = (Index) classified.get(Symbol.of("^GSPC")).orElseThrow().orElseThrow();
            assertThat(gspc.core().price()).isPositive();
            assertThat(gspc.session().dayHigh()).isPositive();
        }

        @Test
        void cryptoHasItsGuaranteedFields() {
            var btc = (Crypto) classified.get(Symbol.of("BTC-USD")).orElseThrow().orElseThrow();
            assertThat(btc.marketCap()).isPositive();
            assertThat(btc.supply().circulating()).isPositive();
            assertThat(btc.toCurrency().code()).isEqualTo("USD");
            assertThat(btc.branding().image()).isNotNull();
            assertThat(btc.startDate()).isBefore(LocalDate.now());
        }

        @Test
        void fxPairHasItsGuaranteedFields() {
            var eurusd = (FxPair) classified.get(Symbol.of("EURUSD=X")).orElseThrow().orElseThrow();
            assertThat(eurusd.core().price()).isPositive();
            assertThat(eurusd.session().dayLow()).isPositive();
        }

        @Test
        void futureHasItsGuaranteedFieldsAndNoLongName() {
            var es = (Future) classified.get(Symbol.of("ES=F")).orElseThrow().orElseThrow();
            // Futures never have a long name (Core javadoc); every other class does.
            assertThat(es.core().longName()).isEmpty();
            assertThat(es.contract().underlyingSymbol()).isNotNull();
            assertThat(es.contract().headSymbol()).isEqualTo(Symbol.of("ES=F"));
            assertThat(es.contract().expireDate()).isNotNull();
            // Not a CME contract: Yahoo still sends its session and open interest.
            var kc = yf.ticker("KC=F").as(Future.class);
            assertThat(kc.session()).isPresent();
            assertThat(kc.contract().openInterest()).isPresent();
        }

        @Test
        void ucitsEtfClassifiesViaTheSingleSymbolFallback() {
            // CSPX.L (iShares Core S&P 500 UCITS ETF, LSE) has no ytdReturn/threeMonthReturn on v7;
            // both come from fundPerformance.trailingReturns, so classification only succeeds once
            // the assembly's per-symbol quoteSummary fallback runs and actually requests that module
            // (design §6.3; SnapshotSpecs.fallbackModules derives the per-class fallback module set
            // from the specs themselves rather than a fixed three-module list, precisely so this
            // works) — already exercised with captured fixtures in InstrumentServiceTest; here the
            // real Yahoo response is checked.
            var cspx = (Etf) classified.get(Symbol.of("CSPX.L")).orElseThrow().orElseThrow();
            assertThat(cspx.ytdReturn()).isNotNull();
            assertThat(cspx.threeMonthReturn()).isNotNull();
        }

        @Test
        void preferredShareIsAnEquityEvenWithoutAMarketCap() {
            // BAC-PL is a preferred share Yahoo reports as EQUITY but without a market cap or an
            // implied share count; since 3.0.0 those are optional, so it is no longer downgraded.
            var outcome = classified.get(Symbol.of("BAC-PL")).orElseThrow().orElseThrow();
            assertThat(outcome).isInstanceOf(Equity.class);
        }

        @Test
        void unknownSymbolThrowsYfDataException() {
            assertThatThrownBy(() -> yf.ticker("NO_SUCH_SYMBOL_XYZ").instrument())
                    .isInstanceOf(YFDataException.class)
                    .hasMessageContaining("NO_SUCH_SYMBOL_XYZ");
        }

        @Test
        void asWrongClassThrowsClassMismatchNamingTheActualClass() {
            assertThatThrownBy(() -> yf.ticker("SPY").as(Equity.class))
                    .isInstanceOf(YFClassMismatchException.class)
                    .satisfies(e -> assertThat(((YFClassMismatchException) e).actual()).isEqualTo(AssetClass.ETF));
        }
    }

    @Nested
    class Details {

        @Test
        void equityDetailAssemblesAllModules() {
            var detail = aapl.detail(aaplEquity);
            assertThat(detail.profile().sector()).isNotBlank();
            assertThat(detail.profile().industry()).isNotBlank();
            assertThat(detail.profile().country()).isNotBlank();
            assertThat(detail.statistics().floatShares()).isPositive();
            assertThat(detail.financials().totalRevenue()).isPositive();
            assertThat(detail.analysts().recommendationTrend()).isNotEmpty();
            assertThat(detail.ownership().institutions()).isNotEmpty();
        }

        @Test
        void equityDetailCarriesRevenueAndEarnings() {
            // yfinance#3071: the earnings module, requested with the other detail modules or the EPS variants.
            var financials = aapl.detail(aaplEquity).financials();
            assertThat(financials.yearlyRevenueEarnings()).isNotEmpty()
                    .allSatisfy(y -> assertThat(y.revenue()).isPresent());
            assertThat(financials.quarterlyRevenueEarnings()).isNotEmpty()
                    .allSatisfy(q -> assertThat(q.fiscalQuarter()).isPresent());
            assertThat(financials.revenueEarningsCurrency()).contains(aaplEquity.valuation().financialCurrency());
            assertThat(aapl.detail(aaplEquity, EpsMethodology.NORMALIZED).financials().yearlyRevenueEarnings()).isNotEmpty();
        }

        @Test
        void equityDetailServesEitherEpsMethodology() {
            // yfinance#2999: the variant EPS modules alongside the default ones, in one request.
            // TTE.PA's default basis was normalized when captured; which basis Yahoo defaults to is its data.
            var tte = yf.ticker("TTE.PA");
            var tteEquity = tte.as(Equity.class);
            var byDefault = tte.detail(tteEquity).analysts();
            assertThat(byDefault.epsMethodology()).isPresent();
            for (EpsMethodology methodology : EpsMethodology.values()) {
                var analysts = tte.detail(tteEquity, methodology).analysts();
                assertThat(analysts.epsMethodology()).as(methodology.name()).contains(methodology);
                assertThat(analysts.earningsEstimates()).as(methodology.name()).isNotEmpty();
                assertThat(analysts.earningsHistory()).as(methodology.name()).isNotEmpty();
                assertThat(analysts.epsTrend()).as(methodology.name()).isNotEmpty();
                assertThat(analysts.epsRevisions()).as(methodology.name()).isNotEmpty();
                assertThat(analysts.revenueEstimates()).as(methodology.name()).isEqualTo(byDefault.revenueEstimates());
                assertThat(analysts.growthEstimates()).as(methodology.name()).isEqualTo(byDefault.growthEstimates());
            }
            assertThat(aapl.detail(aaplEquity).analysts().epsMethodology()).isPresent();
        }

        @Test
        void nonUsEquityDetailAssembles() {
            // SAP.DE (Xetra) — the assembly must not assume US-only field presence.
            var sap = yf.ticker("SAP.DE");
            var sapEquity = sap.as(Equity.class);
            var detail = sap.detail(sapEquity);
            assertThat(detail.profile().country()).isEqualTo("Germany");
            assertThat(detail.profile().sector()).isNotBlank();
            assertThat(detail.financials().totalRevenue()).isPositive();
        }

        @Test
        void etfDetailAssembles() {
            var spyEtf = (Etf) classified.get(Symbol.of("SPY")).orElseThrow().orElseThrow();
            var detail = yf.ticker("SPY").detail(spyEtf);
            assertThat(detail.family()).isNotBlank();
            assertThat(detail.holdings()).isNotEmpty();
            assertThat(detail.trailingReturns().ytd()).isNotNull();
        }

        @Test
        void mutualFundDetailAssembles() {
            var fund = (MutualFund) classified.get(Symbol.of("VFIAX")).orElseThrow().orElseThrow();
            var detail = yf.ticker("VFIAX").detail(fund);
            assertThat(detail.family()).isNotBlank();
            assertThat(detail.holdings()).isNotEmpty();
            assertThat(detail.morningstar()).isNotNull();
        }

        @Test
        void cryptoDetailAssembles() {
            var btc = (Crypto) classified.get(Symbol.of("BTC-USD")).orElseThrow().orElseThrow();
            var detail = yf.ticker("BTC-USD").detail(btc);
            assertThat(detail.name()).isNotBlank();
            assertThat(detail.website()).isNotNull();
            assertThat(detail.startDate()).isNotNull();
        }
    }

    @Nested
    class History {

        @Test
        void dailyHistoryWithMetadata() {
            var history = aapl.history(Range.ONE_MONTH, Interval.ONE_DAY);
            assertThat(history.bars()).isNotEmpty();
            assertThat(history.bars().getFirst().close()).isNotNull();
            assertThat(history.metadata().currency().orElseThrow().code()).isEqualTo("USD");
            assertThat(history.metadata().timezone()).isEqualTo(ZoneId.of("America/New_York"));
            assertThat(history.metadata().symbol()).isEqualTo(Symbol.of("AAPL"));
            assertThat(history.zoneId()).isEqualTo(ZoneId.of("America/New_York"));

            var meta = history.metadata();
            assertThat(meta.dataGranularity()).contains(Interval.ONE_DAY);
            assertThat(meta.validRanges()).contains(Range.ONE_DAY, Range.ONE_MONTH, Range.MAX);
            assertThat(meta.regularMarketTime()).isNotNull();
            assertThat(meta.hasPrePostMarketData()).isTrue();
            var sessions = meta.currentTradingPeriod();
            assertThat(sessions.regular().start()).isBefore(sessions.regular().end());
            assertThat(sessions.pre().end()).isBeforeOrEqualTo(sessions.regular().start());
            assertThat(sessions.regular().end()).isBeforeOrEqualTo(sessions.post().start());
        }

        @Test
        void adjustedHistoryMatchesAutoAdjustSemantics() {
            var raw = aapl.history(Range.MAX, Interval.ONE_DAY);
            var adjusted = raw.adjusted();

            // MAX goes out as a period from 1900 (D1), so Yahoo serves daily bars, not the weekly or
            // monthly ones it answers range=max with.
            assertThat(Captures.medianGapDays(raw.bars().stream().map(b -> b.timestamp().getEpochSecond()).toList()))
                    .isLessThanOrEqualTo(4);

            // Decades of splits: the earliest adjusted close is a fraction of the raw close.
            var first = raw.bars().getFirst();
            var firstAdjusted = adjusted.bars().getFirst();
            assertThat(firstAdjusted.close()).isEqualByComparingTo(first.adjClose().orElseThrow());
            assertThat(firstAdjusted.close()).isLessThan(first.close());
            assertThat(firstAdjusted.volume()).isEqualTo(first.volume());
            // The latest bar needs (almost) no adjustment.
            var last = raw.bars().getLast();
            assertThat(adjusted.bars().getLast().close()).isCloseTo(last.close(), org.assertj.core.data.Percentage.withPercentage(1));
            assertThat(adjusted.dividends()).isEqualTo(raw.dividends());
        }

        @ParameterizedTest
        @EnumSource(names = {"ONE_MINUTE", "FIFTEEN_MINUTES", "ONE_HOUR"})
        void maxIntradayAnswersAtEachCapGroup(Interval interval) {
            // One interval per lookback cap (8 d less a minute, 59 d, 729 d): Yahoo accepts the period MAX sends.
            assertThat(aapl.history(Range.MAX, interval).bars()).isNotEmpty();
        }

        @ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"ES=F", "GC=F"})
        void maxAtOneMinuteHasBarsForCmeFutures(String symbol) {
            // Yahoo answers seven days or less without bars for them (yfinance#3208, 2026-12-31).
            assertThat(yf.ticker(symbol).history(Range.MAX, Interval.ONE_MINUTE).bars()).isNotEmpty();
        }

        /** Asked for again as a longer request since Yahoo answers short ones without bars (yfinance#3208). */
        @ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"ES=F", "GC=F", "KC=F"})
        void shortWindowsOfFuturesHaveBars(String symbol) {
            var ticker = yf.ticker(symbol);
            assertThat(ticker.history(Range.FIVE_DAYS, Interval.ONE_DAY).bars()).hasSizeBetween(2, 5);
            assertThat(ticker.history(Range.FIVE_DAYS, Interval.THIRTY_MINUTES).bars()).isNotEmpty();
            assertThat(ticker.history(Range.FIVE_DAYS, Interval.ONE_WEEK).bars()).hasSizeBetween(1, 2)
                    .allSatisfy(week -> assertThat(week.low()).isPositive());

            if (!symbol.equals("KC=F")) {   // an ICE future, which Yahoo answers itself, sometimes without a monthly bar
                assertThat(ticker.history(Range.FIVE_DAYS, Interval.ONE_MONTH).bars()).hasSizeBetween(1, 2);
            }

            Instant tomorrow = Instant.now().plus(Duration.ofDays(1));
            assertThatCode(() -> ticker.history(HistoryQuery.period(tomorrow.minus(Duration.ofDays(3)), tomorrow, Interval.ONE_MINUTE)))
                    .as("an end in the future stays within the eight days Yahoo allows at 1m").doesNotThrowAnyException();

            Instant start = Instant.now().minus(Duration.ofDays(20));
            Instant end = start.plus(Duration.ofDays(4));
            assertThat(ticker.history(HistoryQuery.period(start, end, Interval.ONE_MINUTE)).bars()).isNotEmpty()
                    .allSatisfy(bar -> assertThat(bar.timestamp()).isBetween(start, end));
        }

        @Test
        void backfillWindowWithExplicitStartAndEnd() {
            var end = Instant.now();
            var start = end.minus(Duration.ofDays(30));
            var history = aapl.history(start, end, Interval.ONE_DAY);
            assertThat(history.bars()).isNotEmpty();
            assertThat(history.bars().getFirst().timestamp()).isAfterOrEqualTo(start.minus(Duration.ofDays(1)));
            assertThat(history.bars().getLast().timestamp()).isBefore(end);
        }

        @Test
        void openEndedPeriodRunsToNow() {
            var start = Instant.now().minus(Duration.ofDays(10));
            var history = aapl.history(HistoryQuery.of(Interval.ONE_DAY).period(start).build());
            assertThat(history.bars()).isNotEmpty();
        }

        @Test
        void aPastWindowHoldsNothingAfterItsEnd() {
            // yfinance#3091: Yahoo ends these with its latest price, today's bar, or the next month's.
            Instant today = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
            Instant start = today.minus(Duration.ofDays(20));
            Instant end = today.minus(Duration.ofDays(10));
            for (Interval interval : List.of(Interval.FIFTEEN_MINUTES, Interval.THIRTY_MINUTES, Interval.ONE_HOUR)) {
                assertThat(aapl.history(start, end, interval).bars()).as(interval.wireValue()).isNotEmpty()
                        .allSatisfy(b -> assertThat(b.timestamp()).isBefore(end));
            }
            assertThat(yf.ticker("BTC-USD").history(start, today, Interval.ONE_DAY).bars()).isNotEmpty()
                    .allSatisfy(b -> assertThat(b.timestamp()).isBefore(today));

            LocalDate month = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
            var tokyo = yf.ticker("7203.T").history(month.minusMonths(4).atStartOfDay(ZoneOffset.UTC).toInstant(),
                    month.atStartOfDay(ZoneOffset.UTC).toInstant(), Interval.ONE_MONTH);
            assertThat(LocalDate.ofInstant(tokyo.bars().getLast().timestamp(), tokyo.zoneId()))
                    .isEqualTo(month.minusMonths(1));
        }

        @Test
        void thirtyMinuteHistoryIsReallyThirtyMinutes() {
            var bars = aapl.history(Range.FIVE_DAYS, Interval.THIRTY_MINUTES).bars();

            assertThat(bars).hasSizeGreaterThan(10);
            // Every bar starts on a :00/:30 boundary, and consecutive bars within a session are 30m apart.
            assertThat(bars).allSatisfy(b -> assertThat(b.timestamp().getEpochSecond() % 1800).isZero());
            assertThat(countSteps(bars, Duration.ofMinutes(30))).isGreaterThan(bars.size() / 2);
        }

        @Test
        void oneMinuteAndHourlyIntraday() {
            // Five sessions, not one: a one-day window holds only the bars of the current session, so the
            // weekly run (minutes after the open) or a run before the open sees too few to judge the interval.
            var minute = aapl.history(Range.FIVE_DAYS, Interval.ONE_MINUTE).bars();
            assertThat(minute).hasSizeGreaterThan(300);
            assertThat(countSteps(minute, Duration.ofMinutes(1))).isGreaterThan(minute.size() / 2);

            var hourly = aapl.history(Range.FIVE_DAYS, Interval.ONE_HOUR).bars();
            assertThat(hourly).hasSizeGreaterThan(5);
            assertThat(countSteps(hourly, Duration.ofHours(1))).isGreaterThan(hourly.size() / 2);
        }

        @Test
        void weeklyMonthlyAndQuarterlyIntervals() {
            // Yahoo appends a live row stamped with the latest trade time inside the last bar's period;
            // the library drops or merges it (yfinance#3013), so every bar, the last included, starts a
            // period at midnight in the exchange zone and is one period from the next.
            var weekly = aapl.history(Range.ONE_YEAR, Interval.ONE_WEEK);
            assertThat(weekly.bars()).hasSizeBetween(40, 60);
            assertThat(minGap(weekly.bars())).isGreaterThanOrEqualTo(Duration.ofDays(6));
            assertStampedAtMidnight(weekly);

            var monthly = aapl.history(Range.FIVE_YEARS, Interval.ONE_MONTH);
            assertThat(monthly.bars()).hasSizeBetween(55, 65);
            assertThat(minGap(monthly.bars())).isGreaterThanOrEqualTo(Duration.ofDays(27));
            assertStampedAtMidnight(monthly);

            var quarterly = aapl.history(Range.FIVE_YEARS, Interval.THREE_MONTHS);
            assertThat(quarterly.bars()).hasSizeBetween(18, 23);
            assertThat(minGap(quarterly.bars())).isGreaterThanOrEqualTo(Duration.ofDays(88));
            assertStampedAtMidnight(quarterly);
        }

        private static void assertStampedAtMidnight(PriceHistory history) {
            assertThat(history.bars()).allSatisfy(bar -> assertThat(bar.timestamp().atZone(history.zoneId())
                    .toLocalTime()).as("bar %s", bar.timestamp()).isEqualTo(LocalTime.MIDNIGHT));
        }

        @Test
        void includePrePostAddsExtendedHoursBars() {
            var regular = aapl.history(HistoryQuery.of(Interval.ONE_HOUR)
                    .range(Range.FIVE_DAYS).includePrePost(false).build());
            var extended = aapl.history(HistoryQuery.of(Interval.ONE_HOUR)
                    .range(Range.FIVE_DAYS).includePrePost(true).build());
            assertThat(extended.bars().size()).isGreaterThan(regular.bars().size());
        }

        @Test
        void eventsSubsetOnlyReturnsRequestedEvents() {
            var history = aapl.history(HistoryQuery.of(Interval.THREE_MONTHS)
                    .range(Range.MAX)
                    .events(Set.of(EventType.DIVIDENDS)).build());
            assertThat(history.dividends()).isNotEmpty();
            assertThat(history.splits()).isEmpty(); // AAPL has split; it was not requested
        }

        @Test
        void dividendsAndSplitsConveniencesWithExchangeLocalDates() {
            var dividends = aapl.dividends();
            assertThat(dividends).hasSizeGreaterThan(50);
            assertThat(dividends).allSatisfy(d -> {
                assertThat(d.amount()).isPositive();
                assertThat(d.localDate(ZoneId.of("America/New_York"))).isNotNull();
            });
            assertThat(dividends).isSortedAccordingTo((a, b) -> a.date().compareTo(b.date()));

            var splits = aapl.splits();
            assertThat(splits).hasSizeGreaterThanOrEqualTo(4); // 1987, 2000, 2005, 2014, 2020
            assertThat(splits).allSatisfy(s -> {
                assertThat(s.numerator()).isPositive();
                assertThat(s.denominator()).isPositive();
                assertThat(s.ratio()).matches("\\d+:\\d+");
            });
        }

        @Test
        void mutualFundHistoryWithCapitalGainsRequested() {
            // As of 2026-09 Yahoo returns no capitalGains chart events even for funds that distribute
            // them (FCNTX, VFIAX, AGTHX all come back dividends-only), so only the request shape and
            // the mapping of whatever is present can be verified.
            var fund = yf.ticker("FCNTX");
            var history = fund.history(HistoryQuery.of(Interval.THREE_MONTHS)
                    .range(Range.MAX)
                    .events(Set.of(EventType.DIVIDENDS, EventType.CAPITAL_GAINS)).build());
            assertThat(history.metadata().instrumentType()).isEqualTo("MUTUALFUND");
            assertThat(history.dividends()).isNotEmpty();
            assertThat(history.capitalGains()).allSatisfy(g -> {
                assertThat(g.amount()).isPositive();
                assertThat(g.localDate(history.zoneId())).isNotNull();
            });
        }

        @Test
        void nonUsInstrumentCarriesItsOwnCurrencyAndTimezone() {
            var history = yf.ticker("SAP.DE").history(Range.ONE_MONTH, Interval.ONE_DAY);
            assertThat(history.bars()).isNotEmpty();
            assertThat(history.metadata().currency().orElseThrow().code()).isEqualTo("EUR");
            assertThat(history.metadata().timezone()).isEqualTo(ZoneId.of("Europe/Berlin"));
        }

        @Test
        void penceQuotedInstrumentDoesNotAbort() {
            // London quotes in GBp (pence), which is not an ISO currency: the raw code is kept as-is,
            // with iso() empty rather than the whole history failing.
            var history = yf.ticker("BP.L").history(Range.ONE_MONTH, Interval.ONE_DAY);
            assertThat(history.bars()).isNotEmpty();
            assertThat(history.metadata().currency().orElseThrow().code()).isEqualTo("GBp");
            assertThat(history.metadata().currency().orElseThrow().iso()).isEmpty();
            assertThat(history.metadata().timezone()).isEqualTo(ZoneId.of("Europe/London"));
        }

        @Test
        void symbolIsNormalisedBeforeTheRequest() {
            var history = yf.ticker("  msft ").history(Range.FIVE_DAYS, Interval.ONE_DAY);
            assertThat(history.metadata().symbol()).isEqualTo(Symbol.of("MSFT"));
        }

        private static long countSteps(List<PriceBar> bars, Duration step) {
            return IntStream.range(1, bars.size())
                    .filter(i -> Duration.between(bars.get(i - 1).timestamp(), bars.get(i).timestamp()).equals(step))
                    .count();
        }

        private static Duration minGap(List<PriceBar> bars) {
            return IntStream.range(1, bars.size())
                    .mapToObj(i -> Duration.between(bars.get(i - 1).timestamp(), bars.get(i).timestamp()))
                    .min(Duration::compareTo)
                    .orElseThrow();
        }
    }

    @Nested
    class Options {

        @Test
        void nearestChainAndExpirations() {
            var chain = aapl.options().orElseThrow();
            assertThat(chain.underlyingSymbol()).isEqualTo(Symbol.of("AAPL"));
            assertThat(chain.expirationDates()).hasSizeGreaterThan(2).isSorted();
            assertThat(chain.expiration()).isEqualTo(chain.expirationDates().getFirst());
            assertThat(chain.calls()).isNotEmpty();
            assertThat(chain.puts()).isNotEmpty();
        }

        @Test
        void everyExpirationInOneRequest() {
            var chains = yf.ticker("^SPX").allOptions();

            assertThat(chains).hasSizeGreaterThan(20).extracting(c -> c.expiration()).isSorted()
                    .as("one chain per listed expiration").isEqualTo(chains.getFirst().expirationDates());
            assertThat(chains).allSatisfy(c -> assertThat(c.calls().size() + c.puts().size()).isPositive());
            assertThat(yf.ticker("TTE.PA").allOptions()).isEmpty();
        }

        @Test
        void fxHasNoListedOptions() {
            assertThat(yf.ticker("EURUSD=X").options()).as("FX has no listed options").isEmpty();
        }

        @Test
        void indexOptionChainIsPresent() {
            // ^SPX (S&P 500 index options, CBOE) — unlike most indices, this one lists options.
            var chain = yf.ticker("^SPX").options().orElseThrow();
            assertThat(chain.underlyingSymbol()).isEqualTo(Symbol.of("^SPX"));
            assertThat(chain.calls()).isNotEmpty();
            assertThat(chain.puts()).isNotEmpty();
        }

        @Test
        void chainForASpecificExpiration() {
            Instant second = aapl.options().orElseThrow().expirationDates().get(1);
            var chain = aapl.options(second).orElseThrow();

            assertThat(chain.expiration()).isEqualTo(second);
            assertThat(chain.calls()).allSatisfy(c -> {
                assertThat(c.type()).isEqualTo(OptionType.CALL);
                assertThat(c.strike()).isPositive();
                assertThat(c.contractSymbol()).startsWith("AAPL");
                assertThat(c.expiration()).isEqualTo(second);
            });
            assertThat(chain.puts()).allSatisfy(p -> assertThat(p.type()).isEqualTo(OptionType.PUT));
            assertThat(chain.calls()).anyMatch(c -> c.inTheMoney()).anyMatch(c -> !c.inTheMoney());
        }
    }

    @Nested
    class Statements {

        @Test
        void everyStatementTypeAtAnnualAndQuarterly() {
            for (StatementType type : StatementType.values()) {
                for (Frequency frequency : List.of(Frequency.ANNUAL, Frequency.QUARTERLY)) {
                    var statement = aapl.statements(aaplEquity, type, frequency);
                    assertThat(statement.periods()).as("%s %s periods", type, frequency).isNotEmpty();
                    assertThat(statement.lineItems()).as("%s %s line items", type, frequency).isNotEmpty();
                    assertThat(statement.type()).isEqualTo(type);
                    assertThat(statement.frequency()).isEqualTo(frequency);
                }
            }
        }

        @Test
        void trailingTwelveMonthsForIncomeAndCashFlow() {
            // Yahoo serves trailing (TTM) figures as a series, one value per quarter-end.
            var income = aapl.statements(aaplEquity, StatementType.INCOME, Frequency.TRAILING);
            assertThat(income.periods()).isNotEmpty();
            // Revenue comes from the coded series EQ2CG_TTM since December 2026.
            // latestReported(...), not latest(...): periods() is the union of every trailing series, and a
            // named one may reach a newer quarter end before the one-point EQ2CG_TTM does.
            assertRecentRevenue(income, "AAPL");

            var cashFlow = aapl.statements(aaplEquity, StatementType.CASH_FLOW, Frequency.TRAILING);
            assertThat(cashFlow.periods()).isNotEmpty();

            // Yahoo has no trailing balance sheet; the library rejects the combination up front.
            assertThatThrownBy(() -> aapl.statements(aaplEquity, StatementType.BALANCE_SHEET, Frequency.TRAILING))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        /**
         * The batch B baseline of 64 common line items (unchanged names/keys; see batch E/1), broadly
         * reported by large industrial companies — the set this drift check was originally calibrated
         * against. Batch E/1 widened {@link LineItem} to all 375 upstream {@code const.py} keys, most
         * of them insurer/bank/partnership-specific (e.g. {@code NetPolicyholderBenefitsAndClaims},
         * {@code GeneralPartnershipCapital}); AAPL legitimately reports very few of those, so checking
         * the full enum for "presence" would measure asset-class mix, not Yahoo renaming a key.
         */
        private static final Map<StatementType, List<LineItem>> ORIGINAL_LINE_ITEMS = Map.of(
                StatementType.INCOME, List.of(
                        LineItem.TOTAL_REVENUE, LineItem.COST_OF_REVENUE, LineItem.GROSS_PROFIT, LineItem.OPERATING_EXPENSE,
                        LineItem.OPERATING_INCOME, LineItem.NET_NON_OPERATING_INTEREST, LineItem.PRETAX_INCOME, LineItem.TAX_PROVISION,
                        LineItem.NET_INCOME, LineItem.NET_INCOME_COMMON_STOCKHOLDERS, LineItem.DILUTED_NI_AVAIL_TO_COM_STOCKHOLDERS,
                        LineItem.BASIC_EPS, LineItem.DILUTED_EPS, LineItem.BASIC_AVERAGE_SHARES, LineItem.DILUTED_AVERAGE_SHARES,
                        LineItem.EBIT, LineItem.EBITDA, LineItem.INTEREST_EXPENSE, LineItem.RESEARCH_AND_DEVELOPMENT,
                        LineItem.SELLING_GENERAL_AND_ADMINISTRATION),
                StatementType.BALANCE_SHEET, List.of(
                        LineItem.TOTAL_ASSETS, LineItem.CURRENT_ASSETS, LineItem.CASH_AND_CASH_EQUIVALENTS,
                        LineItem.CASH_CASH_EQUIVALENTS_AND_SHORT_TERM_INVESTMENTS, LineItem.RECEIVABLES, LineItem.INVENTORY,
                        LineItem.NET_PPE, LineItem.GOODWILL, LineItem.TOTAL_LIABILITIES_NET_MINORITY_INTEREST,
                        LineItem.CURRENT_LIABILITIES, LineItem.ACCOUNTS_PAYABLE, LineItem.CURRENT_DEBT, LineItem.LONG_TERM_DEBT,
                        LineItem.TOTAL_DEBT, LineItem.STOCKHOLDERS_EQUITY, LineItem.RETAINED_EARNINGS, LineItem.COMMON_STOCK,
                        LineItem.TREASURY_SHARES_NUMBER, LineItem.SHARE_ISSUED, LineItem.WORKING_CAPITAL,
                        LineItem.FIXED_MATURITY_INVESTMENTS, LineItem.EQUITY_INVESTMENTS, LineItem.NET_LOAN, LineItem.DEFERRED_ASSETS),
                StatementType.CASH_FLOW, List.of(
                        LineItem.OPERATING_CASH_FLOW, LineItem.INVESTING_CASH_FLOW, LineItem.FINANCING_CASH_FLOW,
                        LineItem.FREE_CASH_FLOW, LineItem.CAPITAL_EXPENDITURE, LineItem.END_CASH_POSITION,
                        LineItem.BEGINNING_CASH_POSITION, LineItem.CHANGES_IN_CASH, LineItem.DEPRECIATION_AND_AMORTIZATION,
                        LineItem.STOCK_BASED_COMPENSATION, LineItem.NET_INCOME_FROM_CONTINUING_OPERATIONS,
                        LineItem.REPURCHASE_OF_CAPITAL_STOCK, LineItem.ISSUANCE_OF_DEBT, LineItem.REPAYMENT_OF_DEBT,
                        LineItem.CASH_DIVIDENDS_PAID, LineItem.CHANGE_IN_WORKING_CAPITAL, LineItem.NET_OTHER_FINANCING_CHARGES,
                        LineItem.INTEREST_PAID_SUPPLEMENTAL_DATA, LineItem.INCOME_TAX_PAID_SUPPLEMENTAL_DATA,
                        LineItem.EFFECT_OF_EXCHANGE_RATE_CHANGES));

        @Test
        void lineItemKeysHaveNotDrifted() {
            // Guards against Yahoo renaming keys: most of the original 64 line items must resolve for
            // a large industrial company. (Financial-sector keys like NetLoan legitimately stay absent.)
            for (StatementType type : StatementType.values()) {
                var statement = aapl.statements(aaplEquity, type, Frequency.ANNUAL);
                LocalDate latest = statement.periods().getLast();
                var items = ORIGINAL_LINE_ITEMS.get(type);
                long present = items.stream().filter(li -> statement.value(li, latest).isPresent()).count();
                assertThat(present)
                        .as("%s: %d of %d original line items present at %s", type, present, items.size(), latest)
                        .isGreaterThanOrEqualTo(items.size() / 2);
            }
        }

        @Test
        void severalStatementsInOneRequest() {   // batch B, item 3: the multi-statement request shape
            var byType = aapl.statements(aaplEquity,
                    Set.of(StatementType.INCOME, StatementType.CASH_FLOW), Set.of(Frequency.ANNUAL, Frequency.QUARTERLY));

            assertThat(byType.keySet()).containsExactlyInAnyOrder(StatementType.INCOME, StatementType.CASH_FLOW);
            for (StatementType type : byType.keySet()) {
                assertThat(byType.get(type).keySet()).as("%s frequencies", type).containsExactlyInAnyOrder(Frequency.ANNUAL, Frequency.QUARTERLY);
                for (Frequency frequency : byType.get(type).keySet()) {
                    FinancialStatement statement = byType.get(type).get(frequency);
                    assertThat(statement.type()).isEqualTo(type);
                    assertThat(statement.frequency()).isEqualTo(frequency);
                    assertThat(statement.periods()).as("%s %s periods", type, frequency).isNotEmpty();
                    assertThat(statement.lineItems()).as("%s %s line items", type, frequency).isNotEmpty();
                }
            }
            FinancialStatement incomeAnnual = byType.get(StatementType.INCOME).get(Frequency.ANNUAL);
            FinancialStatement incomeQuarterly = byType.get(StatementType.INCOME).get(Frequency.QUARTERLY);
            assertRecentRevenue(incomeAnnual, "AAPL");
            assertThat(incomeAnnual.latestPeriod()).contains(incomeAnnual.periods().getLast());
            assertThat(incomeAnnual.row(LineItem.TOTAL_REVENUE).keySet()).isSubsetOf(incomeAnnual.periods());
            // The split is by frequency prefix: quarterly periods are ~3 months apart, annual ones ~12.
            // (Yahoo serves the same number of periods for both — five — so counts don't tell them apart.)
            assertThat(daysBetweenLastTwo(incomeQuarterly)).as("quarterly period spacing").isLessThan(150);
            assertThat(daysBetweenLastTwo(incomeAnnual)).as("annual period spacing").isGreaterThan(300);
            assertThat(incomeAnnual.lineItems()).doesNotContainKey(LineItem.OPERATING_CASH_FLOW.key());
            FinancialStatement cashQuarterly = byType.get(StatementType.CASH_FLOW).get(Frequency.QUARTERLY);
            assertThat(cashQuarterly.value(LineItem.OPERATING_CASH_FLOW, cashQuarterly.periods().getLast())).isPresent();
            assertThat(cashQuarterly.lineItems()).doesNotContainKey(LineItem.TOTAL_REVENUE.key());
        }

        @Test
        void allThreeStatementsAtAllThreeFrequenciesInOneRequest() {   // review of batch B, minor 4: the 168-key request
            var byType = aapl.statements(aaplEquity, Set.of(StatementType.values()), Set.of(Frequency.values()));

            assertThat(byType.keySet()).containsExactlyInAnyOrder(StatementType.values());
            int entries = 0;
            for (StatementType type : byType.keySet()) {
                for (Frequency frequency : byType.get(type).keySet()) {
                    entries++;
                    FinancialStatement statement = byType.get(type).get(frequency);
                    assertThat(statement.type()).isEqualTo(type);
                    assertThat(statement.frequency()).isEqualTo(frequency);
                    assertThat(statement.periods()).as("%s %s periods", type, frequency).isNotEmpty();
                    assertThat(statement.lineItems()).as("%s %s line items", type, frequency).isNotEmpty();
                }
            }
            assertThat(entries).as("every pair but the trailing balance sheet").isEqualTo(8);
            assertThat(byType.get(StatementType.BALANCE_SHEET)).doesNotContainKey(Frequency.TRAILING);
        }

        /**
         * The newest quarter is filled from coded series where the named ones lack it (yfinance#3147), and adds
         * up: on 2026-12-31 the named series of these companies ended a quarter early.
         */
        @ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"MU", "ORCL", "COST", "NVDA"})
        void theNewestQuarterIsFilledAndAddsUp(String symbol) {
            Equity equity = yf.ticker(symbol).as(Equity.class);
            var all = yf.ticker(symbol).statements(equity, Set.of(StatementType.values()), Set.of(Frequency.QUARTERLY, Frequency.TRAILING));

            var income = all.get(StatementType.INCOME);
            assertThat(income.get(Frequency.QUARTERLY).latest(LineItem.NET_INCOME)).as("quarterly net income").isPresent();
            assertThat(income.get(Frequency.TRAILING).latest(LineItem.NET_INCOME)).as("trailing net income").isPresent();
            assertThat(all.get(StatementType.CASH_FLOW).get(Frequency.QUARTERLY).latest(LineItem.OPERATING_CASH_FLOW)).isPresent();
            var balance = all.get(StatementType.BALANCE_SHEET).get(Frequency.QUARTERLY);
            BigDecimal assets = balance.latest(LineItem.TOTAL_ASSETS).orElseThrow();
            BigDecimal claims = balance.latest(LineItem.TOTAL_LIABILITIES_NET_MINORITY_INTEREST).orElseThrow()
                    .add(balance.latest(LineItem.TOTAL_EQUITY_GROSS_MINORITY_INTEREST).orElseThrow());
            assertThat(claims).as("liabilities and equity").isCloseTo(assets, org.assertj.core.data.Percentage.withPercentage(0.1));
        }

        /** Revenue may lag the statement's newest period by one period, no more: a series Yahoo froze fails here. */
        private void assertRecentRevenue(FinancialStatement income, String symbol) {
            String label = symbol + " " + income.frequency();
            assertThat(income.latestReported(LineItem.TOTAL_REVENUE)).as(label).hasValueSatisfying(revenue -> {
                assertThat(revenue.value()).as(label).isPositive();
                int months = income.frequency() == Frequency.ANNUAL ? 12 : 3;
                assertThat(revenue.period()).as("%s revenue period", label)
                        .isAfterOrEqualTo(income.latestPeriod().orElseThrow().minusMonths(months).minusDays(10));
            });
        }

        private long daysBetweenLastTwo(FinancialStatement statement) {
            List<LocalDate> periods = statement.periods();
            assertThat(periods.size()).isGreaterThanOrEqualTo(2);
            return java.time.temporal.ChronoUnit.DAYS.between(periods.get(periods.size() - 2), periods.getLast());
        }

        @ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"JPM", "TTE.PA"})
        void revenueForABankAndAEuropeanListing(String symbol) {   // the coded series EQ2CG_* (December 2026)
            Equity equity = yf.ticker(symbol).as(Equity.class);
            for (Frequency frequency : Frequency.values()) {
                var income = yf.statements(equity, StatementType.INCOME, frequency);
                assertRecentRevenue(income, symbol);
                for (LineItem coded : List.of(LineItem.DILUTED_EPS, LineItem.BASIC_EPS, LineItem.DILUTED_AVERAGE_SHARES,
                        LineItem.BASIC_AVERAGE_SHARES, LineItem.DIVIDEND_PER_SHARE)) {
                    assertThat(income.row(coded)).as("%s %s %s", symbol, frequency, coded).isNotEmpty();
                }
            }
        }

        @Test
        void unknownLineItemOrPeriodIsEmpty() {
            FinancialStatement income = aapl.statements(aaplEquity, StatementType.INCOME, Frequency.ANNUAL);
            assertThat(income.value("NoSuchLineItem", income.periods().getLast())).isEmpty();
            assertThat(income.value(LineItem.TOTAL_REVENUE, LocalDate.of(1990, 1, 1))).isEmpty();
        }

        @Test
        void sharesOutstandingHasHistoryWithAscendingDatesAndBillionsOfShares() {   // batch E/1, item 4
            var points = aapl.sharesOutstanding(aaplEquity);

            assertThat(points).hasSizeGreaterThan(10);
            assertThat(points).allSatisfy(p -> assertThat(p.shares()).isGreaterThan(1_000_000_000L));
            for (int i = 1; i < points.size(); i++) {
                assertThat(points.get(i).date()).as("ascending-or-equal dates")
                        .isAfterOrEqualTo(points.get(i - 1).date());
            }
        }

        @Test
        void valuationHistoryIsConvertedForACompanyWithTwoCurrencies() {   // #80: dollars and yen, about 160 apart
            var toyota = yf.ticker("TM").as(Equity.class);
            assertThat(toyota.reportsInAnotherCurrency()).isTrue();

            assertThat(yf.valuationHistory(toyota).getLast().priceToSales().orElseThrow()).isBetween(
                    new java.math.BigDecimal("0.2"), new java.math.BigDecimal("5"));
        }

        @ParameterizedTest
        @EnumSource(value = Frequency.class, names = {"QUARTERLY", "ANNUAL"})
        void valuationHistoryHasRecentPeriodEndsWithTheHeadlineMeasures(Frequency frequency) {   // batch E/2
            var rows = aapl.valuationHistory(aaplEquity, frequency);

            assertThat(rows).hasSizeBetween(3, 6);
            assertThat(rows).extracting(r -> r.asOf()).isSorted().doesNotHaveDuplicates();
            assertThat(rows.getLast().asOf()).isAfter(java.time.LocalDate.now().minusYears(2));
            // Market cap, enterprise value, forward P/E and PEG come from coded series since December 2026.
            assertThat(rows).allSatisfy(r -> {
                assertThat(r.trailingPE().orElseThrow()).isPositive();
                assertThat(r.priceToSales().orElseThrow()).isPositive();
                assertThat(r.priceToBook().orElseThrow()).isPositive();
                assertThat(r.enterpriseToRevenue().orElseThrow()).isPositive();
                assertThat(r.enterpriseToEbitda().orElseThrow()).isPositive();
                assertThat(r.marketCap().orElseThrow()).isGreaterThan(java.math.BigDecimal.valueOf(1_000_000_000_000L));
                assertThat(r.enterpriseValue()).isPresent();
                assertThat(r.forwardPE().orElseThrow()).isPositive();
                assertThat(r.pegRatio()).isPresent();
                assertThat(r.currency().isPresent()).as("currency exactly when a money value is present")
                        .isEqualTo(r.marketCap().isPresent() || r.enterpriseValue().isPresent());
                r.currency().ifPresent(currency -> assertThat(currency.code()).isEqualTo("USD"));
            });
        }
    }

    @Nested
    class SearchAndLookup {

        @Test
        void searchReturnsQuotesAndNews() {
            var result = yf.search("apple");
            assertThat(result.quotes()).extracting(q -> q.symbol()).contains(Symbol.of("AAPL"));
            assertThat(result.news()).isNotEmpty()
                    .allSatisfy(n -> {
                        assertThat(n.title()).isPresent();
                        assertThat(n.link()).isPresent();
                    });
        }

        @Test
        void lookupByType() {
            assertThat(yf.lookup("apple", LookupType.EQUITY))
                    .extracting(q -> q.symbol()).contains(Symbol.of("AAPL"));
            assertThat(yf.lookup("spy", LookupType.ETF))
                    .extracting(q -> q.symbol()).contains(Symbol.of("SPY"));
            assertThat(yf.lookup("bitcoin", LookupType.CRYPTOCURRENCY))
                    .extracting(q -> q.symbol()).contains(Symbol.of("BTC-USD"));
            assertThat(yf.lookup("dow jones", LookupType.INDEX)).isNotEmpty();
            assertThat(yf.lookup("apple", LookupType.ALL)).isNotEmpty();
        }
    }

    @Nested
    class News {

        @ParameterizedTest
        @EnumSource(NewsTab.class)
        void everyTabServesCompleteItems(NewsTab tab) {
            var items = aapl.news(tab, 10);

            // Not hasSize(10): an item missing a required field is dropped, and one or two may be;
            // and Apple's press-release list is short (two entries on 2026-10-13, twelve on 2026-12-07).
            assertThat(items).hasSizeBetween(tab == NewsTab.PRESS_RELEASES ? 1 : 8, 10).allSatisfy(item -> {
                assertThat(item.title()).isNotBlank();
                assertThat(item.url()).isNotNull();
                assertThat(item.provider().name()).isNotBlank();
                assertThat(item.published()).isBefore(Instant.now().plus(Duration.ofDays(1)));
            });
        }

        @Test
        void defaultNewsIsTheNewsTab() {
            assertThat(aapl.news()).isNotEmpty();
        }

        /**
         * Without {@code mlRecsInput.count} Yahoo's stream stopped at ten entries; with it, and read
         * in pages of fifty, Apple's held 173 items on 2026-12-07, newest first. More than ten, not
         * more than fifty: a stream another client has just asked for 200 at once can serve only
         * its first fifty for a while (seen for META and PLUG).
         */
        @Test
        void aLargeCountIsServedInPagesNewestFirst() {
            var items = aapl.news(NewsTab.NEWS, 120);

            assertThat(items).as("past Yahoo's unsized stream of ten").hasSizeGreaterThan(10)
                    .extracting(NewsItem::id).doesNotHaveDuplicates();
            int inversions = 0;
            for (int i = 1; i < items.size(); i++) {
                if (items.get(i).published().isAfter(items.get(i - 1).published())) {
                    inversions++;
                }
            }
            assertThat(inversions).as("newest first, but for items updated after publication").isLessThanOrEqualTo(items.size() / 10);
        }

        @Test
        void countBoundsTheStream() {
            assertThat(aapl.news(NewsTab.NEWS, 3)).hasSizeBetween(1, 3);
        }

        @Test
        void unknownSymbolHasNoNews() {
            assertThat(yf.ticker("ZZZZNOTREAL").news()).isEmpty();
        }
    }

    @Nested
    class Calendars {

        @Test
        void earningsDatesReachBackAndForward() {
            var events = aapl.earningsDates();

            assertThat(events).hasSizeGreaterThan(100).isSortedAccordingTo(Comparator.comparing(EarningsEvent::time));
            Instant yearAgo = Instant.now().minus(Duration.ofDays(365));
            assertThat(events).as("the table is kept up to date, unlike the one Python asks")
                    .filteredOn(e -> e.time().isAfter(yearAgo) && e.epsActual().isPresent()).hasSizeBetween(3, 5)
                    .allSatisfy(e -> {
                        assertThat(e.timing()).contains(EarningsTiming.EXACT);
                        assertThat(e.epsEstimate()).isPresent();
                        assertThat(e.epsSurprise().orElseThrow().abs()).as("a fraction").isLessThan(new BigDecimal("0.5"));
                        assertThat(e.fiscalYear()).isPresent();
                        assertThat(e.fiscalPeriod().orElseThrow()).startsWith("Q");
                    });
        }

        @Test
        void earningsDatesOfMoreSymbolsThanOneRequestHolds() {
            // 201 symbols, two chunks: the largest one Yahoo must still accept.
            var symbols = new java.util.ArrayList<Symbol>();
            for (int i = 0; i < 199; i++) {
                symbols.add(Symbol.of("ZZZZNOTREAL" + i));
            }
            symbols.addAll(List.of(Symbol.of("AAPL"), Symbol.of("TTE.PA")));
            Instant now = Instant.now();

            var batch = yf.earningsDates(symbols, now.minus(Duration.ofDays(365)), now);

            assertThat(batch.failed()).isEmpty();
            assertThat(batch.get(Symbol.of("AAPL")).orElseThrow().orElseThrow()).hasSizeGreaterThan(2);
            assertThat(batch.get(Symbol.of("TTE.PA")).orElseThrow().orElseThrow()).isNotEmpty();
            assertThat(batch.outcomes().getFirst().orElseThrow()).isEmpty();
        }

        @Test
        void aBusyDayIsReadInPagesWithoutRepeats() {
            Instant from = Instant.parse("2026-10-29T04:00:00Z");

            var events = yf.earningsCalendar(from, from.plus(Duration.ofDays(1)));

            assertThat(events).as("about 750").hasSizeGreaterThan(500).doesNotHaveDuplicates();
            assertThat(events).extracting(e -> e.symbol().value()).contains("TTE.PA");
        }

        @Test
        void splitsOfAWeek() {
            var splits = yf.splitCalendar(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 9));

            assertThat(splits).hasSizeGreaterThan(20);
            assertThat(splits).filteredOn(s -> s.symbol().value().equals("CONCORDBIO.NS")).singleElement().satisfies(s -> {
                assertThat(s.date()).isEqualTo(LocalDate.of(2026, 11, 4));
                assertThat(s.ratio().orElseThrow().numerator()).isEqualByComparingTo("2");
            });
        }
    }

    @Nested
    class Ratings {

        @Test
        void topAnalystsListsEachFirmOnceBestScoreFirst() {
            var ticker = yf.ticker("AAPL");
            var ratings = ticker.topAnalysts(ticker.as(Equity.class));

            assertThat(ratings).hasSizeGreaterThan(5);
            assertThat(ratings).extracting(r -> r.firm()).doesNotHaveDuplicates();
            // Every field is optional: most rows carry them, and one that lacks a field is not drift.
            assertThat(ratings).filteredOn(r -> r.overallScore().isPresent() && r.rating().isPresent()
                    && r.date().isPresent()).hasSizeGreaterThan(ratings.size() / 2);
            assertThat(ratings).extracting(r -> r.overallScore().orElse(null)).filteredOn(Objects::nonNull).isSortedAccordingTo(Comparator.reverseOrder());
        }
    }

    @Nested
    class SectorsAndIndustries {

        @ParameterizedTest
        @EnumSource(SectorKey.class)
        void everySectorHasACompletePage(SectorKey key) {
            var sector = yf.sector(key);

            assertThat(sector.key()).isEqualTo(key);
            assertThat(sector.name()).isNotBlank();
            assertThat(sector.overview().companiesCount()).isPositive();
            assertThat(sector.overview().marketWeight()).isBetween(java.math.BigDecimal.ZERO, java.math.BigDecimal.ONE);
            assertThat(sector.benchmark().name()).isNotBlank();
            assertThat(sector.topCompanies()).hasSizeGreaterThan(40);
            assertThat(sector.topEtfs()).isNotEmpty();
            assertThat(sector.topMutualFunds()).isNotEmpty();
            assertThat(sector.industries()).hasSize(sector.industriesCount())
                    .allSatisfy(i -> assertThat(i.key()).isNotBlank());
            assertThat(sector.researchReports()).isNotEmpty();
        }

        @Test
        void aSectorsIndustryOpensWithItsKey() {
            var summary = yf.sector(SectorKey.TECHNOLOGY).industries().getFirst();

            var industry = yf.industry(summary.key());

            assertThat(industry.name()).isEqualTo(summary.name());
            assertThat(industry.sector()).contains(SectorKey.TECHNOLOGY);
            assertThat(industry.topCompanies()).isNotEmpty();
            assertThat(industry.topPerformingCompanies()).isNotEmpty();
            assertThat(industry.topGrowthCompanies()).isNotEmpty();
        }

        @Test
        void anEquitysKeysOpenItsSectorAndIndustry() {
            var profile = aapl.detail(aaplEquity).profile();

            assertThat(SectorKey.ofKey(profile.sectorKey())).contains(SectorKey.TECHNOLOGY);
            assertThat(yf.industry(profile.industryKey()).name()).isEqualTo(profile.industry());
        }

        @Test
        void anUnknownIndustryIsMissingData() {
            assertThatThrownBy(() -> yf.industry("no-such-industry"))
                    .isInstanceOf(io.github.dimazigel.yfinance.exception.YFMissingDataException.class);
        }
    }

    @Nested
    class Screens {

        @ParameterizedTest
        @EnumSource(PredefinedScreen.class)
        void everyPredefinedScreenAnswersWithClassifiedRows(PredefinedScreen screen) {
            var result = yf.screen(screen, ScreenOptions.defaults().withSize(10));

            assertThat(result.screen()).as("a saved screen describes itself").isPresent();
            assertThat(result.total()).isGreaterThanOrEqualTo(result.instruments().size());
            assertThat(result.instruments().failed()).isEmpty();
            // A day screen can be short outside trading hours, so only what came back is judged.
            var expected = screen.ordinal() < PredefinedScreen.CONSERVATIVE_FOREIGN_FUNDS.ordinal()
                    ? io.github.dimazigel.yfinance.instrument.AssetClass.EQUITY
                    : io.github.dimazigel.yfinance.instrument.AssetClass.MUTUAL_FUND;
            assertThat(result.instruments().values())
                    .allSatisfy(i -> assertThat(i.assetClass()).isIn(expected, io.github.dimazigel.yfinance.instrument.AssetClass.UNCLASSIFIED));
        }

        @Test
        void aCustomEquityQueryFiltersSortsAndPages() {
            var query = ScreenQuery.and(
                    ScreenQuery.eq(EquityScreenField.REGION, "us"),
                    ScreenQuery.eq(EquityScreenField.SECTOR, "Technology"),
                    ScreenQuery.gt(EquityScreenField.INTRADAYMARKETCAP, 100_000_000_000L));
            var byCap = ScreenOptions.defaults().withSize(3).sortedBy(EquityScreenField.INTRADAYMARKETCAP, false);

            var first = yf.screenEquities(query, byCap);
            var second = yf.screenEquities(query, byCap.withOffset(3));

            assertThat(first.total()).isGreaterThan(10);
            assertThat(first.instruments().values()).hasSize(3).allSatisfy(i -> assertThat(i).isInstanceOf(Equity.class));
            assertThat(first.instruments().values())
                    .as("every row carries a market cap (Yahoo withholds it by region; a screen on it should not)")
                    .allSatisfy(i -> assertThat(((Equity) i).valuation().marketCap()).as("%s marketCap", i.symbol()).isPresent());
            assertThat(first.instruments().values()).extracting(i -> ((Equity) i).valuation().marketCap().orElseThrow())
                    .isSortedAccordingTo(java.util.Comparator.reverseOrder())
                    .allSatisfy(cap -> assertThat(cap).isGreaterThan(java.math.BigDecimal.valueOf(100_000_000_000L)));
            assertThat(second.offset()).isEqualTo(3);
            assertThat(second.instruments().values()).extracting(i -> i.symbol())
                    .doesNotContainAnyElementsOf(first.instruments().values().stream().map(i -> i.symbol()).toList());
        }

        @Test
        void listingsOfAnIsinLeadWithThePrimaryListing() {
            var listings = yf.listings(io.github.dimazigel.yfinance.valueobject.Isin.of("US0378331005"));

            assertThat(listings.failed()).isEmpty();
            assertThat(listings.size()).isGreaterThan(5);
            assertThat(listings.outcomes().getFirst().symbol()).isEqualTo(Symbol.of("AAPL"));
            assertThat(listings.values().getFirst()).isInstanceOf(Equity.class);
        }

        @Test
        void anEtfIsinHasNoEquityListings() {
            assertThat(yf.listings(io.github.dimazigel.yfinance.valueobject.Isin.of("US78462F1030")).size()).isZero();
        }

        @Test
        void aCustomEtfQueryReturnsEtfs() {
            var result = yf.screenEtfs(ScreenQuery.eq(EtfScreenField.REGION, "us"),
                    ScreenOptions.defaults().withSize(25).sortedBy(EtfScreenField.FUNDNETASSETS, false));

            assertThat(result.total()).isGreaterThan(3000);
            assertThat(result.instruments().values()).hasSize(25)
                    .filteredOn(i -> i instanceof Etf).as("large US funds come complete").hasSizeGreaterThan(20);
            assertThat(yf.screenEtfs(ScreenQuery.eq(EtfScreenField.REGION, "us")).instruments().size())
                    .as("the default order works for ETFs too").isEqualTo(25);
        }

        @Test
        void aCustomFundQueryReturnsMutualFunds() {
            var result = yf.screenFunds(ScreenQuery.gte(FundScreenField.PERFORMANCERATINGOVERALL, 4),
                    ScreenOptions.defaults().withSize(5).sortedBy(FundScreenField.FUNDNETASSETS, false));

            assertThat(result.instruments().failed()).isEmpty();
            assertThat(result.instruments().values()).isNotEmpty()
                    .allSatisfy(i -> assertThat(i.assetClass()).isIn(io.github.dimazigel.yfinance.instrument.AssetClass.MUTUAL_FUND,
                            io.github.dimazigel.yfinance.instrument.AssetClass.UNCLASSIFIED));
        }
    }

    @Nested
    class Batch {

        @Test
        void instrumentsSkipsAnUnknownSymbolAndKeepsTheOthers() {
            var batch = yf.tickers("AAPL", "NO_SUCH_SYMBOL_XYZ").instruments();
            assertThat(batch.outcomes()).extracting(Outcome::symbol)
                    .containsExactly(Symbol.of("AAPL"), Symbol.of("NO_SUCH_SYMBOL_XYZ"));
            assertThat(batch.values()).singleElement().isInstanceOf(Equity.class);
            assertThat(batch.skipped()).singleElement().satisfies(s -> {
                assertThat(s.symbol()).isEqualTo(Symbol.of("NO_SUCH_SYMBOL_XYZ"));
                assertThat(s.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL);
                assertThatThrownBy(s::orElseThrow).isInstanceOf(YFDataException.class).hasMessageContaining("NO_SUCH_SYMBOL_XYZ");
            });
        }

        @Test
        void typedInstrumentsNarrowToOneClass() {
            var batch = yf.instruments(
                    List.of(Symbol.of("AAPL"), Symbol.of("SPY"), Symbol.of("NO_SUCH_SYMBOL_XYZ")), Equity.class);
            assertThat(batch.values()).extracting(Equity::symbol).containsExactly(Symbol.of("AAPL"));
            assertThat(batch.skipped()).extracting(Outcome.Skipped::symbol, Outcome.Skipped::reason)
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple(Symbol.of("SPY"), SkipReason.WRONG_ASSET_CLASS),
                            org.assertj.core.groups.Tuple.tuple(Symbol.of("NO_SUCH_SYMBOL_XYZ"), SkipReason.UNKNOWN_SYMBOL));
        }

        @Test
        void fetchFansOutAnyTickerMethod() {
            var dividends = yf.tickers("AAPL", "MSFT", "KO").withConcurrency(3).fetch(Ticker::dividends);
            assertThat(dividends.size()).isEqualTo(3);
            assertThat(dividends.failed()).isEmpty();
            assertThat(dividends.values()).allSatisfy(d -> assertThat(d).isNotEmpty());
        }

        @Test
        void instrumentsInOneRequestAcrossAssetClasses() {
            var batch = yf.instruments(List.of(Symbol.of("AAPL"), Symbol.of("^GSPC"), Symbol.of("EURUSD=X"),
                    Symbol.of("ES=F"), Symbol.of("SAP.DE"), Symbol.of("NO_SUCH_SYMBOL_XYZ")));
            assertThat(batch.values()).extracting(i -> i.symbol().value())
                    .containsExactly("AAPL", "^GSPC", "EURUSD=X", "ES=F", "SAP.DE"); // order kept, unknown skipped
            assertThat(batch.values()).allSatisfy(i -> assertThat(i.core().price()).isPositive());
            assertThat(batch.values()).extracting(i -> i.assetClass()).containsExactly(AssetClass.EQUITY,
                    AssetClass.INDEX, AssetClass.FX, AssetClass.FUTURE, AssetClass.EQUITY);
            assertThat(batch.get(Symbol.of("SAP.DE")).orElseThrow().orElseThrow().core().currency().code()).isEqualTo("EUR");
        }

        @Test
        void historiesAcrossAssetClasses() {
            // Index, crypto, FX and futures all share the chart endpoint but have different metadata.
            var tickers = yf.tickers(List.of(
                    Symbol.of("^GSPC"), Symbol.of("BTC-USD"), Symbol.of("EURUSD=X"), Symbol.of("ES=F")))
                    .withConcurrency(2);
            assertThat(tickers.symbols()).hasSize(4);
            assertThat(tickers.ticker(Symbol.of("BTC-USD")).symbol()).isEqualTo(Symbol.of("BTC-USD"));

            var results = tickers.histories(Range.ONE_MONTH, Interval.ONE_DAY);
            assertThat(results.size()).isEqualTo(4);
            assertThat(results.failed()).isEmpty();
            assertThat(results.values()).allSatisfy(h -> assertThat(h.bars()).as(h.metadata().symbol().value()).isNotEmpty());
            assertThat(results.get(Symbol.of("BTC-USD")).orElseThrow().orElseThrow().metadata().instrumentType())
                    .isEqualTo("CRYPTOCURRENCY");
            assertThat(results.get(Symbol.of("EURUSD=X")).orElseThrow().orElseThrow().metadata().currency().orElseThrow().code())
                    .isEqualTo("USD");
        }
    }

    @Nested
    class Configuration {

        @Test
        void clientCustomizerSeesEveryRequestIncludingTheHandshake() {
            var requests = new AtomicInteger();
            var config = EndpointConfig.production().withClientCustomizer(b -> b.addInterceptor(chain -> {
                requests.incrementAndGet();
                return chain.proceed(chain.request());
            }));
            try (var custom = YFinance.create(config)) {
                custom.ticker("AAPL").history(Range.FIVE_DAYS, Interval.ONE_DAY);
            }
            assertThat(requests.get()).as("cookie + crumb + chart").isGreaterThanOrEqualTo(3);
        }

        @Test
        void disabledRateLimitingStillWorks() {
            var config = EndpointConfig.production()
                    .withAdaptiveRateLimit(AdaptiveRateLimitConfig.disabled())
                    .withCallTimeout(Duration.ofSeconds(20));
            try (var plain = YFinance.create(config)) {
                assertThat(plain.ticker("AAPL").history(Range.FIVE_DAYS, Interval.ONE_DAY).bars()).isNotEmpty();
            }
        }
    }

    @Nested
    class Errors {

        @Test
        void unknownSymbolSurfacesYahooReasonNotTheEnvelope() {
            assertThatThrownBy(() -> yf.ticker("NO_SUCH_SYMBOL_XYZ").history(Range.ONE_MONTH, Interval.ONE_DAY))
                    .isInstanceOfSatisfying(YFSkippedException.class, e -> assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA))
                    .hasMessageContaining("NO_SUCH_SYMBOL_XYZ")
                    .satisfies(e -> assertThat(e.getMessage())
                            .as("Yahoo's description is shown verbatim, not a record toString or raw JSON")
                            .doesNotContain("ChartError[", "{\"chart\""));
        }

        @Test
        void unsupportedIntervalRangeComboSurfacesYahooReason() {
            // Yahoo only serves 1m bars for at most 8 days per request; it answers 422 (capture C6).
            assertThatThrownBy(() -> aapl.history(Range.THREE_MONTHS, Interval.ONE_MINUTE))
                    .isInstanceOfSatisfying(YFHttpException.class, e -> {
                        assertThat(e.status()).isEqualTo(422);
                        assertThat(e.yahooCode()).contains("Unprocessable Entity");
                    })
                    .hasMessageContaining("1m");
        }
    }
}
