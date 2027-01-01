package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFGranularityMismatchException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFSkippedException;
import io.github.dimazigel.yfinance.internal.api.ChartApi;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongPredicate;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

class HistoryServiceTest {

    private static final Symbol AAPL = Symbol.of("AAPL");
    private static final Symbol UNKNOWN = Symbol.of("NO_SUCH_SYMBOL_XYZ");
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final HistoryQuery ONE_MONTH_DAILY = HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build();
    /** Yahoo's description in C5 (and C7): {@code fixtures/chart/unknown.404.json}. */
    private static final String C5_DESCRIPTION = "No data found, symbol may be delisted";
    /** Yahoo's description in C6: {@code fixtures/chart/aapl-3mo-1m.422.json}. */
    private static final String C6_DESCRIPTION = "1m data not available for startTime=1787998172 and endTime=1796033372. "
            + "Only 8 days worth of 1m granularity data are allowed to be fetched per request.";
    /** The interval C1 ({@code fixtures/chart/max-range-1d.200.json}) reports for its coarse bars. */
    private static final Interval C1_SERVED = Interval.ONE_MONTH;
    /** The interval C10's 60m answer ({@code fixtures/chart/aapl-5d-60m.200.json}) reports: Yahoo labels it 1h. */
    private static final Interval C10_60M_SERVED = Interval.ONE_HOUR;

    private MockWebServer server;
    private HistoryService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new HistoryService(Fixtures.api(server, ChartApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void parsesBarsDividendsSplitsAndMetadata() throws Exception {
        server.enqueue(Captures.chart("max-period-1d").response());

        PriceHistory history = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build());

        // C2 is WHLR's whole daily history. Yahoo adjusts its prices for the 19 reverse splits that
        // followed, so the first bar's prices are in the hundreds of trillions.
        assertThat(history.bars()).hasSize(3527);
        var first = history.bars().getFirst();
        assertThat(first.timestamp()).isEqualTo(Instant.ofEpochSecond(1353335400));
        assertThat(first.open()).isEqualByComparingTo("117573119115264");
        assertThat(first.close()).isEqualByComparingTo("112870197035008");
        assertThat(first.adjClose().orElseThrow()).isEqualByComparingTo("64712066727936");
        assertThat(first.volume()).contains(0L);

        assertThat(history.dividends()).hasSize(55).first().satisfies(d -> {
            assertThat(d.amount()).isEqualByComparingTo("921773280000");
            assertThat(d.date()).isEqualTo(Instant.ofEpochSecond(1356618600));
        });
        assertThat(history.splits()).hasSize(19).first().satisfies(s -> {
            assertThat(s.numerator()).isEqualByComparingTo(new BigDecimal("1"));
            assertThat(s.denominator()).isEqualByComparingTo(new BigDecimal("8"));
            assertThat(s.ratio()).isEqualTo("1:8");
            assertThat(s.date()).isEqualTo(Instant.ofEpochSecond(1491226200));
        });

        var meta = history.metadata();
        assertThat(meta.currency().orElseThrow().code()).isEqualTo("USD");
        assertThat(meta.timezone()).isEqualTo(ZoneId.of("America/New_York"));
        assertThat(meta.symbol()).isEqualTo(Symbol.of("WHLR"));   // the captured symbol, not the requested one
        assertThat(meta.regularMarketPrice()).isEqualByComparingTo("1.6112");
    }

    @Test
    void metadataIsNonNull() {
        server.enqueue(Captures.chart("max-period-1d").response());

        var meta = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build()).metadata();

        assertThat(meta.currency().orElseThrow().code()).isEqualTo("USD");
        assertThat(meta.regularMarketTime()).isEqualTo(Instant.ofEpochSecond(1795802400));
        assertThat(meta.currentTradingPeriod().regular().start()).isEqualTo(Instant.ofEpochSecond(1796049000));
    }

    @Test
    void incompleteMetadataThrows() {
        // Every required field except the exchange's name is present.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":{\"symbol\":\"AAPL\","
                        + "\"currency\":\"USD\",\"fullExchangeName\":\"NasdaqGS\",\"instrumentType\":\"EQUITY\","
                        + "\"firstTradeDate\":345479400,\"regularMarketTime\":1700172800,"
                        + "\"exchangeTimezoneName\":\"America/New_York\",\"regularMarketPrice\":190.5,"
                        + "\"chartPreviousClose\":186.9,\"priceHint\":2,\"hasPrePostMarketData\":true,"
                        + "\"currentTradingPeriod\":{"
                        + "\"pre\":{\"start\":1700126400,\"end\":1700146200},"
                        + "\"regular\":{\"start\":1700146200,\"end\":1700169600},"
                        + "\"post\":{\"start\":1700169600,\"end\":1700184000}}},"
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[1.2],\"low\":[0.9],\"close\":[1.1]}]}}],"
                        + "\"error\":null}}"));

        assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build()))
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("incomplete: exchangeName");
    }

    private PriceHistory odd(String id, String symbol) {
        server.enqueue(Captures.chart("odd-" + id).response());
        return service.getHistory(Symbol.of(symbol), HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build());
    }

    @Test
    void aHistoryWithoutACurrencyOrAFirstTradeDateKeepsItsBars() {
        PriceHistory warrant = odd("no-currency-1d", "LUCYW");
        assertThat(warrant.bars()).hasSizeGreaterThan(10);
        assertThat(warrant.metadata().currency()).isEmpty();
        assertThat(warrant.metadata().firstTradeDate()).isPresent();

        PriceHistory etf = odd("no-first-trade-1d", "SIWA.F");
        assertThat(etf.bars()).isNotEmpty();
        assertThat(etf.metadata().firstTradeDate()).isEmpty();
        assertThat(etf.metadata().currency().orElseThrow().code()).isEqualTo("EUR");
    }

    @Test
    void anAnswerThatOnlyNamesTheSymbolIsNoData() {
        assertThatThrownBy(() -> odd("stub-1d", "MT.PA")).isInstanceOfSatisfying(YFSkippedException.class,
                e -> assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA));
    }

    @Test
    void anInfiniteAdjustedCloseIsAbsentAndTheBarKept() {
        server.enqueue(Captures.chart("odd-infinity-1d").response());
        try (var log = LogCapture.ofLibrary()) {
            PriceHistory history = service.getHistory(Symbol.of("SSNLF"), HistoryQuery.of(Interval.ONE_DAY)
                    .period(Instant.parse("2011-12-15T00:00:00Z"), Instant.parse("2012-01-05T00:00:00Z")).build());

            var without = history.bars().stream().filter(b -> b.adjClose().isEmpty()).toList();
            assertThat(without).isNotEmpty().hasSizeLessThan(history.bars().size()).allSatisfy(b -> {
                assertThat(b.timestamp()).isBefore(Instant.parse("2011-12-28T00:00:00Z"));
                assertThat(b.close()).isPositive();
            });
            assertThat(log.messages(Level.DEBUG))
                    .contains(without.size() + " of " + history.bars().size() + " bars have no adjusted close");
        }
    }

    @Test
    void unknownCurrencyCodeIsPreservedRatherThanDropped() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("XYZ", "AAPL", "America/New_York") + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[1.2],\"low\":[0.9],\"close\":[1.1]}]}}],"
                        + "\"error\":null}}"));

        var history = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build());

        assertThat(history.metadata().currency().orElseThrow().code()).isEqualTo("XYZ");
        assertThat(history.metadata().currency().orElseThrow().iso()).isEmpty();
    }

    @Test
    void invalidTimezoneMakesMetadataIncomplete() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "AAPL", "Not/A_Zone") + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[1.2],\"low\":[0.9],\"close\":[1.1]}]}}],"
                        + "\"error\":null}}"));

        assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build()))
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("timezone");
    }

    @Test
    void sendsRangeIntervalAndEventParams() throws Exception {
        server.enqueue(Captures.chart("max-period-1d").response());

        service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build());

        RecordedRequest req = server.takeRequest();
        var url = req.getRequestUrl();
        assertThat(url.encodedPath()).isEqualTo("/v8/finance/chart/AAPL");
        assertThat(url.queryParameter("range")).isEqualTo("1mo");
        assertThat(url.queryParameter("interval")).isEqualTo("1d");
        assertThat(url.queryParameter("events")).isEqualTo("div,splits,capitalGains");
    }

    @ParameterizedTest
    @EnumSource(names = {"ONE_DAY", "FIVE_DAYS", "ONE_WEEK", "ONE_MONTH", "THREE_MONTHS"})
    void maxSendsAPeriodFrom1900ForDailyAndCoarser(Interval interval) throws Exception {
        var url = sent(HistoryQuery.range(Range.MAX, interval));

        assertThat(url.queryParameter("range")).isNull();
        assertThat(url.queryParameter("period1")).isEqualTo("-2208988800");
        assertThat(url.queryParameter("period2")).isEqualTo(String.valueOf(NOW.getEpochSecond()));
        assertThat(url.queryParameter("interval")).isEqualTo(interval.wireValue());
    }

    @ParameterizedTest
    @CsvSource({"ONE_MINUTE,P7DT23H59M", "TWO_MINUTES,P59D", "FIVE_MINUTES,P59D", "FIFTEEN_MINUTES,P59D",
            "NINETY_MINUTES,P59D", "SIXTY_MINUTES,P729D", "ONE_HOUR,P729D"})
    void maxSendsTheLookbackCapForIntraday(Interval interval, Duration cap) throws Exception {
        var url = sent(HistoryQuery.range(Range.MAX, interval));

        assertThat(url.queryParameter("range")).isNull();
        assertThat(url.queryParameter("period1"))
                .isEqualTo(String.valueOf(NOW.minus(cap).getEpochSecond()));
        assertThat(url.queryParameter("period2")).isEqualTo(String.valueOf(NOW.getEpochSecond()));
        assertThat(url.queryParameter("interval")).isEqualTo(interval.wireValue());
    }

    @Test
    void everyIntradayIntervalHasALookbackCap() {
        assertThat(HistoryService.MAX_LOOKBACK).containsOnlyKeys(Interval.ONE_MINUTE, Interval.TWO_MINUTES,
                Interval.FIVE_MINUTES, Interval.FIFTEEN_MINUTES, Interval.THIRTY_MINUTES, Interval.SIXTY_MINUTES,
                Interval.NINETY_MINUTES, Interval.ONE_HOUR);
        assertThat(HistoryService.MAX_LOOKBACK.get(Interval.THIRTY_MINUTES))
                .isEqualTo(HistoryService.MAX_LOOKBACK.get(Interval.FIFTEEN_MINUTES));
        assertThat(HistoryService.EARLIEST).isEqualTo(Instant.parse("1900-01-01T00:00:00Z"));
    }

    @Test
    void thirtyMinuteMaxFetches15mWithThe15mCap() throws Exception {
        var url = sent(HistoryQuery.range(Range.MAX, Interval.THIRTY_MINUTES));

        assertThat(url.queryParameter("interval")).isEqualTo("15m");
        assertThat(url.queryParameter("range")).isNull();
        assertThat(url.queryParameter("period1"))
                .isEqualTo(String.valueOf(NOW.minus(Duration.ofDays(59)).getEpochSecond()));
        assertThat(url.queryParameter("period2")).isEqualTo(String.valueOf(NOW.getEpochSecond()));
    }

    /**
     * Sends {@code query} for AAPL through a service on a clock fixed at {@link #NOW}, answering with
     * the capture whose granularity matches the fetched interval, and returns the URL it sent.
     */
    private HttpUrl sent(HistoryQuery query) throws InterruptedException {
        String fetched = query.interval() == Interval.THIRTY_MINUTES ? "15m" : query.interval().wireValue();
        String capture = switch (fetched) {
            case "1d" -> "max-period-1d";                                   // C2
            case "5d", "1wk", "1mo", "3mo" -> "aapl-max-" + fetched;        // C14
            default -> "cap-" + fetched + "-at";                            // C4 at the cap
        };
        server.enqueue(Captures.chart(capture).response());

        new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(NOW, ZoneOffset.UTC)).getHistory(AAPL, query);

        return server.takeRequest().getRequestUrl();
    }

    @Test
    void sendsPeriodParamsWhenStartEndGiven() throws Exception {
        server.enqueue(Captures.chart("max-period-1d").response());

        service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY)
                .period(Instant.ofEpochSecond(1000), Instant.ofEpochSecond(2000)).build());

        var url = server.takeRequest().getRequestUrl();
        assertThat(url.queryParameter("period1")).isEqualTo("1000");
        assertThat(url.queryParameter("period2")).isEqualTo("2000");
        assertThat(url.queryParameter("range")).isNull();
    }

    @Test
    void openEndedPeriodDefaultsEndToNow() throws Exception {
        // Yahoo rejects period1 without period2 ("start date cannot be after end date ... endDate = -1"),
        // so an open-ended window must send the current time, like Python yfinance does.
        var fixedNow = Instant.ofEpochSecond(1_800_000_000L);
        var clocked = new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(fixedNow, ZoneOffset.UTC));
        server.enqueue(Captures.chart("max-period-1d").response());

        clocked.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).period(Instant.ofEpochSecond(1000)).build());

        var url = server.takeRequest().getRequestUrl();
        assertThat(url.queryParameter("period1")).isEqualTo("1000");
        assertThat(url.queryParameter("period2")).isEqualTo("1800000000");
    }

    @Test
    void emptyEventsSetOmitsEventsParam() throws Exception {
        server.enqueue(Captures.chart("max-period-1d").response());

        service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).events(Set.of()).build());

        assertThat(server.takeRequest().getRequestUrl().queryParameter("events")).isNull();
    }

    @Test
    void incompleteChartEventsAreDroppedAndLogged() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "AAPL", "America/New_York") + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"events\":{\"dividends\":{\"1699000000\":{\"date\":1699000000},"
                        + "\"1698000000\":{\"amount\":0.24,\"date\":1698000000}}},"
                        + "\"indicators\":{\"quote\":[{\"open\":[187.0],\"high\":[189.0],\"low\":[186.5],\"close\":[188.0],\"volume\":[1]}]}}],\"error\":null}}"));

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build());

            assertThat(history.dividends()).hasSize(1);
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m)
                    .isEqualTo("Dropped a dividend event without a complete date and value (date=1699000000)"));
        }
    }

    @Test
    void barsWithAnyNullOhlcAreDropped() {
        // A row with just one missing OHLC value (here: open) is dropped, same as an all-null row.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "AAPL", "America/New_York") + ","
                        + "\"timestamp\":[1700000000,1700000060,1700000120],"
                        + "\"indicators\":{\"quote\":[{"
                        + "\"open\":[187.0,null,189.1],"
                        + "\"high\":[189.0,190.0,191.2],"
                        + "\"low\":[186.5,187.9,188.0],"
                        + "\"close\":[188.0,189.2,190.5],"
                        + "\"volume\":[50000000,48000000,52000000]}]}}],\"error\":null}}"));

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build());

            assertThat(history.bars()).hasSize(2);
            assertThat(log.messages(Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Dropped 1 of 3 bars without a complete OHLC"));
        }
    }

    @Test
    void skipsAllNullBarsAndKeepsMissingVolumeAsNull() {
        // Yahoo pads intraday responses with all-null rows (halts, pre-open) and sometimes
        // omits volume. All-null rows must be dropped; missing volume must NOT become 0.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "AAPL", "America/New_York") + ","
                        + "\"timestamp\":[1700000000,1700000060,1700000120],"
                        + "\"indicators\":{\"quote\":[{"
                        + "\"open\":[187.0,null,189.1],"
                        + "\"high\":[189.0,null,191.2],"
                        + "\"low\":[186.5,null,188.0],"
                        + "\"close\":[188.0,null,190.5],"
                        + "\"volume\":[50000000,null,null]}]}}],\"error\":null}}"));

        var history = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build());

        assertThat(history.bars()).hasSize(2); // all-null row dropped
        assertThat(history.bars().getFirst().volume()).contains(50_000_000L);
        assertThat(history.bars().getLast().volume()).isEmpty(); // missing, not zero
        assertThat(history.bars().getLast().close()).isEqualByComparingTo("190.5");
    }

    @Test
    void aNonNumericVolumeFailsTheResponseAsMalformed() {
        // D18 drops a numeric count that is not a whole long; a string that is no number at all
        // stays malformed JSON, as for every BigDecimal field.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "AAPL", "America/New_York") + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[1.2],\"low\":[0.9],\"close\":[1.1],"
                        + "\"volume\":[\"N/A\"]}]}}],\"error\":null}}"));

        assertThatThrownBy(() -> service.getHistory(AAPL, ONE_MONTH_DAILY))
                .isExactlyInstanceOf(YFDataException.class)
                .hasMessage("Yahoo Finance returned malformed JSON for /v8/finance/chart/AAPL");
    }

    @Test
    void unknownSymbolIsSkippedWithYahoosDescription() {
        // C5 at its recorded status: 404 with the chart "Not Found" envelope.
        server.enqueue(Captures.chart("unknown").response());

        assertThatThrownBy(() -> service.getHistory(UNKNOWN, ONE_MONTH_DAILY))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.symbol()).isEqualTo(UNKNOWN);
                    assertThat(e.field()).isEqualTo(C5_DESCRIPTION);
                    assertThat(e).hasCauseInstanceOf(YFHttpException.class);
                    assertThat(((YFHttpException) e.getCause()).status()).isEqualTo(404);
                    assertThat(e.isRetryable()).isFalse();
                });
    }

    @Test
    void theSameEnvelopeAt2xxIsSkippedWithoutCause() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(Captures.chart("unknown").body()));

        assertThatThrownBy(() -> service.getHistory(UNKNOWN, ONE_MONTH_DAILY))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.field()).isEqualTo(C5_DESCRIPTION);
                    assertThat(e).hasNoCause();
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 200})
    void aNotFoundEnvelopeWithoutDescriptionIsSkippedWithItsCode(int status) {
        // 404 exercises NotFound.fromHttp's fallback, 200 the ChartMapper check's.
        server.enqueue(new MockResponse().setResponseCode(status).setBody(
                "{\"chart\":{\"result\":null,\"error\":{\"code\":\"Not Found\",\"description\":null}}}"));

        assertThatThrownBy(() -> service.getHistory(UNKNOWN, ONE_MONTH_DAILY))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.field()).isEqualTo("Not Found");
                    if (status == 404) {
                        assertThat(e).hasCauseInstanceOf(YFHttpException.class);
                    } else {
                        assertThat(e).hasNoCause();
                    }
                });
    }

    @Test
    void aDelistedSymbolIsSkippedLikeAnUnknownOne() {
        // C7 (RIDE) answered byte for byte what C5 answered.
        server.enqueue(Captures.chart("delisted-ride").response());

        assertThatThrownBy(() -> service.getHistory(Symbol.of("RIDE"), ONE_MONTH_DAILY))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.field()).isEqualTo(C5_DESCRIPTION);
                    assertThat(e).hasCauseInstanceOf(YFHttpException.class);
                });
    }

    @Test
    void thirtyMinuteUnknownSymbolIsSkippedUnwrapped() {
        server.enqueue(Captures.chart("unknown").response());

        assertThatThrownBy(() -> service.getHistory(UNKNOWN, HistoryQuery.of(Interval.THIRTY_MINUTES).range(Range.ONE_DAY).build()))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.field()).isEqualTo(C5_DESCRIPTION);
                    assertThat(e).hasCauseInstanceOf(YFHttpException.class);
                });
    }

    @Test
    void otherChartEnvelopeErrorsStayDataOrHttpErrors() {
        // C6 (1m over three months) at 200: the generic envelope rule, Yahoo's description verbatim.
        var c6 = Captures.chart("aapl-3mo-1m");
        server.enqueue(new MockResponse().setResponseCode(200).setBody(c6.body()));

        assertThatThrownBy(() -> service.getHistory(AAPL, ONE_MONTH_DAILY))
                .isExactlyInstanceOf(YFDataException.class)
                .hasMessage("Yahoo error for AAPL: " + C6_DESCRIPTION);

        // C6 at its recorded status, 422: an HTTP error that keeps Yahoo's code.
        server.enqueue(c6.response());

        assertThatThrownBy(() -> service.getHistory(AAPL, ONE_MONTH_DAILY))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e).isExactlyInstanceOf(YFHttpException.class);
                    assertThat(e.status()).isEqualTo(422);
                    assertThat(e.yahooEnvelope()).contains("chart");
                    assertThat(e.yahooCode()).contains("Unprocessable Entity");
                    assertThat(e.yahooDescription()).contains(C6_DESCRIPTION);
                });
    }

    @Test
    void notFoundElsewhereStaysAnHttpException() {
        server.enqueue(new MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html")
                .setBody("<!doctype html><html><body>Not Found</body></html>"));
        assertHttpError(404, Optional.empty());

        // A "Not Found" under the generic finance envelope (Yahoo's screener miss) is not the chart's.
        server.enqueue(new MockResponse().setResponseCode(404).setBody(Fixtures.load("screener/predefined_unknown.json")));
        assertHttpError(404, Optional.of("finance"));

        // C15: a misrouted chart path answers a plain-text 404.
        var misroute = Captures.chart("misroute");
        server.enqueue(misroute.response());
        assertHttpError(misroute.status(), Optional.empty());

        // The chart envelope's "Not Found" counts only at 404.
        server.enqueue(new MockResponse().setResponseCode(400).setBody(Captures.chart("unknown").body()));
        assertHttpError(400, Optional.of("chart"));

        // A 404 under the chart envelope counts only with the "Not Found" code.
        server.enqueue(new MockResponse().setResponseCode(404).setBody(
                "{\"chart\":{\"result\":null,\"error\":{\"code\":\"Bad Request\",\"description\":\"Invalid input\"}}}"));
        assertHttpError(404, Optional.of("chart"));
    }

    private void assertHttpError(int status, Optional<String> envelope) {
        assertThatThrownBy(() -> service.getHistory(UNKNOWN, ONE_MONTH_DAILY))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e).isExactlyInstanceOf(YFHttpException.class);
                    assertThat(e.status()).isEqualTo(status);
                    assertThat(e.yahooEnvelope()).isEqualTo(envelope);
                });
    }

    @Test
    void thirtyMinuteBarsAreFetchedAs15mAndResampled() throws Exception {
        // Yahoo has returned 60m bars for 30m requests, so (like yfinance) fetch 15m and resample.
        long t0 = 1_699_999_200L; // 30m bucket boundary
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "AAPL", "America/New_York") + ","
                        + "\"timestamp\":[" + t0 + "," + (t0 + 900) + "," + (t0 + 1800) + "],"
                        + "\"indicators\":{\"quote\":[{"
                        + "\"open\":[10,11,12],\"high\":[12,13,12.5],\"low\":[9,10,11.5],"
                        + "\"close\":[11,12,12.2],\"volume\":[100,50,70]}]}}],\"error\":null}}"));

        var history = service.getHistory(AAPL, HistoryQuery.of(Interval.THIRTY_MINUTES).range(Range.ONE_DAY).build());

        assertThat(server.takeRequest().getRequestUrl().queryParameter("interval")).isEqualTo("15m");
        assertThat(history.bars()).hasSize(2);
        assertThat(history.bars().getFirst().timestamp()).isEqualTo(Instant.ofEpochSecond(t0));
        assertThat(history.bars().getFirst().high()).isEqualByComparingTo("13");
        assertThat(history.bars().getFirst().close()).isEqualByComparingTo("12");
        assertThat(history.bars().getFirst().volume()).contains(150L);
        assertThat(history.metadata().dataGranularity()).isEmpty();   // absent stays absent on the 30m path
    }

    @Test
    void thirtyMinuteErrorPropagatesUnchanged() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":null,\"error\":{\"code\":\"Unprocessable Entity\","
                        + "\"description\":\"15m data not available for startTime=1 and endTime=2.\"}}}"));

        assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.of(Interval.THIRTY_MINUTES).range(Range.ONE_DAY).build()))
                .isExactlyInstanceOf(YFDataException.class)
                .hasMessage("Yahoo error for AAPL: 15m data not available for startTime=1 and endTime=2.")
                .hasNoCause();
    }

    @Test
    void thirtyMinuteHttpErrorKeepsItsStatus() throws Exception {
        // Yahoo's real answer to an over-limit 15m request: HTTP 422 with the error envelope.
        server.enqueue(Captures.chart("cap-15m-over").response());

        assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.of(Interval.THIRTY_MINUTES).range(Range.ONE_DAY).build()))
                .isExactlyInstanceOf(YFHttpException.class)
                .hasMessageContaining("15m data not available")
                .satisfies(e -> {
                    YFHttpException http = (YFHttpException) e;
                    assertThat(http.status()).isEqualTo(422);
                    assertThat(http.isRetryable()).isFalse();
                });
        assertThat(server.takeRequest().getRequestUrl().queryParameter("interval")).isEqualTo("15m");
    }

    @Test
    void blankMetaSymbolFallsBackToRequestedSymbol() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("USD", "  ", "America/New_York") + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[2.0],\"low\":[0.5],\"close\":[1.5]}]}}],"
                        + "\"error\":null}}"));

        var history = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build());

        assertThat(history.metadata().symbol()).isEqualTo(AAPL);
    }

    @Test
    void metadataCarriesGranularityRangesAndTradingPeriods() {
        server.enqueue(Captures.chart("max-period-1d").response());

        var meta = service.getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build()).metadata();

        assertThat(meta.regularMarketTime()).isEqualTo(Instant.ofEpochSecond(1795802400));
        assertThat(meta.priceHint()).isEqualTo(4);
        assertThat(meta.hasPrePostMarketData()).isTrue();
        assertThat(meta.dataGranularity()).contains(Interval.ONE_DAY);
        assertThat(meta.validRanges()).containsExactly(Range.ONE_DAY, Range.FIVE_DAYS, Range.ONE_MONTH,
                Range.THREE_MONTHS, Range.SIX_MONTHS, Range.ONE_YEAR, Range.TWO_YEARS, Range.FIVE_YEARS,
                Range.TEN_YEARS, Range.YEAR_TO_DATE, Range.MAX);
        var periods = meta.currentTradingPeriod();
        assertThat(periods.regular().start()).isEqualTo(Instant.ofEpochSecond(1796049000));
        assertThat(periods.regular().end()).isEqualTo(Instant.ofEpochSecond(1796072400));
        assertThat(periods.pre().end()).isEqualTo(periods.regular().start());
        assertThat(periods.post().start()).isEqualTo(periods.regular().end());
    }

    @Test
    void unknownRangeIsDroppedAndLoggedAtDebug() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + fullMeta("GBp", "BP.L", "Europe/London", "[\"1d\",\"bogus\"]") + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[1.2],\"low\":[0.9],\"close\":[1.1]}]}}],"
                        + "\"error\":null}}"));

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(Symbol.of("BP.L"), HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_DAY).build());

            assertThat(history.metadata().validRanges()).containsExactly(Range.ONE_DAY);
            assertThat(log.messages(Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Unknown range \"bogus\"; ignored"));
        }
    }

    @Test
    void aCoarseAnswerToADailyRequestThrows() {
        // C1: WHLR's range=max&interval=1d answer, coarse bars that Yahoo labels as such.
        server.enqueue(Captures.chart("max-range-1d").response());

        assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.range(Range.MAX, Interval.ONE_DAY)))
                .isInstanceOfSatisfying(YFGranularityMismatchException.class, e -> {
                    assertThat(e.symbol()).isEqualTo(AAPL);   // the requested symbol, not the capture's WHLR
                    assertThat(e.requested()).isEqualTo(Interval.ONE_DAY);
                    assertThat(e.fetched()).isEqualTo(Interval.ONE_DAY);
                    assertThat(e.served()).isEqualTo(C1_SERVED);
                    assertThat(e).hasMessage("Yahoo served " + C1_SERVED.wireValue() + " bars for AAPL, requested 1d");
                    assertThat(e.isRetryable()).isFalse();
                });
    }

    @Test
    void anExplicitPeriodDailyQueryServedCoarseBarsAlsoThrows() {
        // Review Focus 1: the check guards every fetch, not only MAX.
        server.enqueue(Captures.chart("max-range-1d").response());

        var query = HistoryQuery.of(Interval.ONE_DAY)
                .period(Instant.parse("2015-01-01T00:00:00Z"), Instant.parse("2026-11-01T00:00:00Z")).build();

        assertThatThrownBy(() -> service.getHistory(AAPL, query))
                .isInstanceOfSatisfying(YFGranularityMismatchException.class, e -> {
                    assertThat(e.requested()).isEqualTo(Interval.ONE_DAY);
                    assertThat(e.served()).isEqualTo(C1_SERVED);
                });
    }

    @Test
    void sixtyMinutesAndOneHourAreTheSameGranularity() {
        // C10: both captures are labelled 1h, so the inline bodies carry the other direction (P19).
        server.enqueue(Captures.chart("aapl-5d-60m").response());
        assertThat(service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.ONE_HOUR)).bars()).isNotEmpty();

        server.enqueue(Captures.chart("aapl-5d-1h").response());
        assertThat(service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.SIXTY_MINUTES)).bars()).isNotEmpty();

        server.enqueue(oneBar(metaWithGranularity("\"1h\"")));
        assertThat(service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.SIXTY_MINUTES)).metadata()
                .dataGranularity()).contains(Interval.ONE_HOUR);

        server.enqueue(oneBar(metaWithGranularity("\"60m\"")));
        assertThat(service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.ONE_HOUR)).metadata()
                .dataGranularity()).contains(Interval.SIXTY_MINUTES);

        assertThat(HistoryService.sameGranularity(Interval.SIXTY_MINUTES, Interval.ONE_HOUR)).isTrue();
        assertThat(HistoryService.sameGranularity(Interval.ONE_HOUR, Interval.SIXTY_MINUTES)).isTrue();
        assertThat(HistoryService.sameGranularity(Interval.ONE_HOUR, Interval.NINETY_MINUTES)).isFalse();
        assertThat(HistoryService.sameGranularity(Interval.ONE_DAY, Interval.ONE_WEEK)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"5d", "1wk", "1mo", "3mo"})
    void coarseIntervalsPassOnTheirCapturedLabels(String wire) {
        Interval interval = Interval.fromWire(wire);

        server.enqueue(Captures.chart("aapl-2y-" + wire).response());   // C13
        var ranged = service.getHistory(AAPL, HistoryQuery.range(Range.TWO_YEARS, interval));
        assertThat(ranged.bars()).isNotEmpty();
        assertThat(ranged.metadata().dataGranularity()).contains(interval);

        server.enqueue(Captures.chart("aapl-max-" + wire).response());  // C14
        var max = service.getHistory(AAPL, HistoryQuery.range(Range.MAX, interval));
        assertThat(max.bars()).isNotEmpty();
        assertThat(max.metadata().dataGranularity()).contains(interval);
    }

    /**
     * Yahoo ends a coarse chart with a separate row stamped at {@code regularMarketTime}, inside the
     * bar before it (yfinance#3013). In these captures, taken after the Friday 2026-11-27 session had
     * closed, that bar already holds the session: its volume is the sum of the daily bars through
     * Friday ({@code ChartCapturesTest}), so the row is dropped, not added a second time. A closed
     * session is not always in the bar yet: see {@link #aCompletedSessionTheBarDoesNotHoldYetIsMergedIn()}.
     */
    @ParameterizedTest
    @CsvSource({
            "aapl-2y-1wk,  1wk, 1795410000, 176828300",
            "aapl-2y-1mo,  1mo, 1793505600, 943140600",
            "aapl-2y-3mo,  3mo, 1793505600, 943140600",
            "aapl-max-1mo, 1mo, 1793505600, 943140600",
            "aapl-max-3mo, 3mo, 1788235200, 2720241300"})
    void aClosedSessionsLiveRowIsDroppedBecauseTheBarBeforeItHoldsIt(
            String capture, String wire, long lastBar, long volume) {
        JsonNode result = Captures.chart(capture).json().at("/chart/result/0");
        long liveRow = result.at("/meta/regularMarketTime").asLong();
        server.enqueue(Captures.chart(capture).response());

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(AAPL, HistoryQuery.range(Range.TWO_YEARS, Interval.fromWire(wire)));

            assertThat(history.bars()).hasSize(result.get("timestamp").size() - 1)
                    .noneMatch(bar -> bar.timestamp().getEpochSecond() == liveRow);
            PriceBar last = history.bars().getLast();
            assertThat(last.timestamp()).isEqualTo(Instant.ofEpochSecond(lastBar));
            assertThat(last.volume()).contains(volume);
            assertThat(last.close()).isEqualByComparingTo("358.5400085449219");
            assertThat(history.dividends()).hasSize(result.at("/events/dividends").size());
            assertThat(log.messages(Level.DEBUG)).contains("Dropped Yahoo's live row at " + Instant.ofEpochSecond(liveRow)
                    + ": the " + wire + " bar of " + Instant.ofEpochSecond(lastBar) + " already holds it");
        }
    }

    /**
     * While the session is open the month and quarter bars stop at the last completed session: the
     * December bar is 2026-12-01 to 12-04 (its volume is their daily sum, its close Friday's), so the
     * live row is merged into it as one more session.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1mo", "3mo"})
    void anOpenSessionsLiveRowIsMergedIntoTheBarItBelongsTo(String wire) {
        JsonNode result = Captures.chart("open-session-" + wire).json().at("/chart/result/0");
        server.enqueue(Captures.chart("open-session-" + wire).response());

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(AAPL, HistoryQuery.range(Range.ONE_YEAR, Interval.fromWire(wire)));

            assertThat(history.bars()).hasSize(result.get("timestamp").size() - 1);
            PriceBar last = history.bars().getLast();
            assertThat(last.timestamp()).isEqualTo(Instant.parse("2026-12-01T05:00:00Z"));
            assertThat(last.open()).isEqualByComparingTo("350.989990234375");          // the bar's
            assertThat(last.high()).isEqualByComparingTo("352.30999755859375");        // the bar's, above the live 352.10
            assertThat(last.low()).isEqualByComparingTo("343.7200012207031");          // the bar's, below the live 347.445
            assertThat(last.close()).isEqualByComparingTo("351.9700012207031");        // the live row's
            assertThat(last.adjClose().orElseThrow()).isEqualByComparingTo("351.9700012207031");
            assertThat(last.volume()).contains(137_185_900L + 3_311_532L);
            assertThat(log.messages(Level.DEBUG)).contains("Merged Yahoo's live row at 2026-12-07T14:43:02Z into the "
                    + wire + " bar of 2026-12-01T05:00:00Z, which does not hold it yet");
        }
    }

    /**
     * Thirteen hours after the 2026-12-07 close the December 1mo bar still stopped at 12-04 (its close
     * is Friday's, {@code ChartCapturesTest}), and the live row carried the completed Monday session:
     * the closes differ, so the row is merged in, as during the session. The merged close is the
     * 7 December close of the daily capture taken at the same time.
     */
    @Test
    void aCompletedSessionTheBarDoesNotHoldYetIsMergedIn() {
        JsonNode result = Captures.chart("closed-session-1mo").json().at("/chart/result/0");
        JsonNode daily = Captures.chart("closed-session-1d").json().at("/chart/result/0");
        server.enqueue(Captures.chart("closed-session-1mo").response());

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(AAPL, HistoryQuery.range(Range.SIX_MONTHS, Interval.ONE_MONTH));

            assertThat(history.bars()).hasSize(result.get("timestamp").size() - 1)
                    .noneMatch(bar -> bar.timestamp().equals(Instant.parse("2026-12-07T21:00:01Z")));
            PriceBar last = history.bars().getLast();
            assertThat(last.timestamp()).isEqualTo(Instant.parse("2026-12-01T05:00:00Z"));
            assertThat(last.timestamp().atZone(ZoneId.of("America/New_York")).toLocalDateTime())
                    .isEqualTo(LocalDateTime.parse("2026-12-01T00:00"));
            assertThat(last.open()).isEqualByComparingTo("350.989990234375");          // the bar's
            assertThat(last.high()).isEqualByComparingTo("352.30999755859375");        // the bar's, above the row's 352.16
            assertThat(last.low()).isEqualByComparingTo("343.7200012207031");          // the bar's, below the row's 345.33
            assertThat(last.close()).isEqualByComparingTo("349.4599914550781")        // the row's
                    .isEqualByComparingTo(daily.at("/indicators/quote/0/close").get(daily.get("timestamp").size() - 1)
                            .decimalValue());
            assertThat(last.adjClose().orElseThrow()).isEqualByComparingTo("349.4599914550781");
            assertThat(last.volume()).contains(137_185_900L + 29_904_146L);
            assertThat(log.messages(Level.DEBUG)).contains("Merged Yahoo's live row at 2026-12-07T21:00:01Z into the"
                    + " 1mo bar of 2026-12-01T05:00:00Z, which does not hold it yet");
        }
    }

    /**
     * Each 5d bar is one session, not five (every 5d bar's volume is one daily bar's,
     * {@code ChartCapturesTest}), so the live row is a session no bar holds and is kept as it is.
     */
    @ParameterizedTest
    @ValueSource(strings = {"aapl-2y-5d", "aapl-max-5d", "open-session-5d"})
    void fiveDayAnswersKeepTheirLiveRow(String capture) {
        JsonNode result = Captures.chart(capture).json().at("/chart/result/0");
        server.enqueue(Captures.chart(capture).response());

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.TWO_YEARS, Interval.FIVE_DAYS));

        assertThat(history.bars()).hasSize(result.get("timestamp").size());
        assertThat(history.bars().getLast().timestamp().getEpochSecond())
                .isEqualTo(result.at("/meta/regularMarketTime").asLong());
    }

    /** On a Monday the in-progress week bar starts that day and Yahoo sends no separate row. */
    @Test
    void anOpenWeekWithoutALiveRowIsUnchanged() {
        JsonNode result = Captures.chart("open-session-1wk").json().at("/chart/result/0");
        server.enqueue(Captures.chart("open-session-1wk").response());

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.THREE_MONTHS, Interval.ONE_WEEK));

        assertThat(history.bars()).hasSize(result.get("timestamp").size());
        assertThat(history.bars().getLast().timestamp()).isEqualTo(Instant.parse("2026-12-07T05:00:00Z"));
        assertThat(history.bars().getLast().volume()).contains(3_309_348L);
    }

    /**
     * Hand-built, as no capture has a holiday week: after New Year's Day 2024 the week bar starts on
     * Tuesday 01-02, and a row on Monday 01-08 is the next ISO week, not the same seven days.
     */
    @Test
    void aRowInTheWeekAfterAHolidayDelayedWeekBarIsKept() {
        long tuesday = Instant.parse("2024-01-02T05:00:00Z").getEpochSecond();
        long nextMonday = Instant.parse("2024-01-08T19:00:00Z").getEpochSecond();
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + metaWithGranularity("\"1wk\"") + ","
                        + "\"timestamp\":[" + tuesday + "," + nextMonday + "],"
                        + "\"indicators\":{\"quote\":[{\"open\":[187.0,182.0],\"high\":[188.4,185.6],"
                        + "\"low\":[180.2,181.5],\"close\":[181.2,185.5],\"volume\":[210000000,59000000]}]}}],"
                        + "\"error\":null}}"));

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_WEEK));

        assertThat(history.bars()).extracting(bar -> bar.timestamp().getEpochSecond()).containsExactly(tuesday, nextMonday);
        assertThat(history.bars().getLast().volume()).contains(59_000_000L);
    }

    /**
     * Between two European sessions Yahoo served the 2026-12-07 bar of TTE.PA and VOD.L without a close
     * (and adjclose), at 1d and 1wk; {@code meta} carries that session: its time falls in the bar's
     * period and its price is the session's close ({@code ChartCapturesTest}). The bar is kept with that
     * price as its close and adjusted close. TTE.PA's 1wk answer also ends with the live row, whose close
     * is that price: it is dropped, not merged, so the week's volume is not counted twice.
     */
    @ParameterizedTest
    @CsvSource({
            "no-close-tte-1d,  1d,  2026-12-07T08:00:00Z, 81.05,  2384619",
            "no-close-vod-1d,  1d,  2026-12-07T08:00:00Z, 108.45, 28993769",
            "no-close-vod-1wk, 1wk, 2026-12-07T00:00:00Z, 108.45, 28993769",
            "no-close-tte-1wk, 1wk, 2026-12-06T23:00:00Z, 81.05,  2384619"})
    void theLastSessionsBarWithoutACloseGetsTheRegularMarketPrice(
            String capture, String wire, Instant stamp, BigDecimal price, long volume) {
        JsonNode result = Captures.chart(capture).json().at("/chart/result/0");
        int index = noCloseIndex(result);
        JsonNode quote = result.at("/indicators/quote/0");
        boolean liveRow = index < result.get("timestamp").size() - 1;
        server.enqueue(Captures.chart(capture).response());

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(Symbol.of("X"), HistoryQuery.range(Range.THREE_MONTHS, Interval.fromWire(wire)));

            assertThat(history.bars()).hasSize(index + 1);
            PriceBar last = history.bars().getLast();
            assertThat(last.timestamp()).isEqualTo(stamp)
                    .isEqualTo(Instant.ofEpochSecond(result.get("timestamp").get(index).asLong()));
            assertThat(last.close()).isEqualByComparingTo(price)
                    .isEqualByComparingTo(result.at("/meta/regularMarketPrice").decimalValue());
            assertThat(last.adjClose()).hasValueSatisfying(adj -> assertThat(adj).isEqualByComparingTo(price));
            assertThat(last.open()).isEqualByComparingTo(quote.get("open").get(index).decimalValue());
            assertThat(last.high()).isEqualByComparingTo(quote.get("high").get(index).decimalValue());
            assertThat(last.low()).isEqualByComparingTo(quote.get("low").get(index).decimalValue());
            assertThat(last.volume()).contains(volume);
            assertThat(log.messages(Level.DEBUG))
                    .contains("Filled the missing close of the " + wire + " bar of " + stamp
                            + " with the regular market price " + price)
                    .noneMatch(m -> m.startsWith("Dropped") && m.endsWith("bars without a complete OHLC"));
            if (liveRow) {
                Instant row = Instant.ofEpochSecond(result.get("timestamp").get(index + 1).asLong());
                assertThat(row).isEqualTo(Instant.parse("2026-12-07T16:38:58Z"));
                assertThat(history.bars()).noneMatch(bar -> bar.timestamp().equals(row));
                assertThat(log.messages(Level.DEBUG)).contains("Dropped Yahoo's live row at " + row
                        + ": the 1wk bar of " + stamp + " already holds it");
            }
        }
    }

    /** {@code meta.regularMarketTime} a week later is outside the bar's day and week: the bar is dropped as before. */
    @ParameterizedTest
    @ValueSource(strings = {"no-close-tte-1d", "no-close-vod-1d", "no-close-vod-1wk", "no-close-tte-1wk"})
    void aBarWithoutACloseIsDroppedWhenTheMarketTimeIsOutsideItsPeriod(String capture) {
        ObjectNode body = (ObjectNode) Captures.chart(capture).json();
        ObjectNode meta = (ObjectNode) body.at("/chart/result/0/meta");
        meta.put("regularMarketTime", meta.get("regularMarketTime").asLong() + Duration.ofDays(7).toSeconds());

        assertNoCloseBarDropped(capture, body);
    }

    /** A price outside the bar's low and high is not its session's close: the bar is dropped as before. */
    @ParameterizedTest
    @CsvSource({
            "no-close-tte-1d,  high, 0.01", "no-close-tte-1d,  low, -0.01",
            "no-close-vod-1wk, high, 0.01", "no-close-vod-1wk, low, -0.01",
            "no-close-tte-1wk, high, 0.01"})
    void aBarWithoutACloseIsDroppedWhenTheMarketPriceIsOutsideItsRange(String capture, String edge, BigDecimal step) {
        ObjectNode body = (ObjectNode) Captures.chart(capture).json();
        JsonNode result = body.at("/chart/result/0");
        BigDecimal bound = result.at("/indicators/quote/0/" + edge).get(noCloseIndex(result)).decimalValue();
        ((ObjectNode) result.get("meta")).put("regularMarketPrice", bound.add(step));

        assertNoCloseBarDropped(capture, body);
    }

    /** Without a granularity, or at an intraday one (here the daily capture relabelled 1h), no period holds the market time. */
    @ParameterizedTest
    @CsvSource({"absent, 1d", "1h, 1h"})
    void aBarWithoutACloseIsDroppedWithoutADailyOrCoarserGranularity(String granularity, String requested) {
        ObjectNode body = (ObjectNode) Captures.chart("no-close-tte-1d").json();
        ObjectNode meta = (ObjectNode) body.at("/chart/result/0/meta");
        if (granularity.equals("absent")) {
            meta.remove("dataGranularity");
        } else {
            meta.put("dataGranularity", granularity);
        }

        assertNoCloseBarDropped("no-close-tte-1d", body, Interval.fromWire(requested));
    }

    /**
     * VOD.L's 1wk answer with the close missing from the week of 11-30 instead, the 12-07 week bar
     * complete, and {@code meta}'s time moved into the 11-30 week (its price is inside that bar's range):
     * the bar without a close is neither the last nor followed by a row in its own week, so it is dropped.
     */
    @Test
    void aBarWithoutACloseIsDroppedWhenItIsNotTheLastSession() {
        ObjectNode body = (ObjectNode) Captures.chart("no-close-vod-1wk").json();
        JsonNode result = body.at("/chart/result/0");
        int last = result.get("timestamp").size() - 1;
        ArrayNode close = (ArrayNode) result.at("/indicators/quote/0/close");
        ArrayNode adjClose = (ArrayNode) result.at("/indicators/adjclose/0/adjclose");
        close.set(last, close.get(last - 1));
        adjClose.set(last, adjClose.get(last - 1));
        close.set(last - 1, JsonNodeFactory.instance.nullNode());
        adjClose.set(last - 1, JsonNodeFactory.instance.nullNode());
        long previousWeek = result.get("timestamp").get(last - 1).asLong();
        ((ObjectNode) result.get("meta")).put("regularMarketTime", previousWeek + Duration.ofDays(4).toSeconds());

        try (var log = LogCapture.ofLibrary()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody(body.toString()));
            var history = service.getHistory(Symbol.of("VOD.L"), HistoryQuery.range(Range.THREE_MONTHS, Interval.ONE_WEEK));

            assertThat(history.bars()).hasSize(last)
                    .noneMatch(bar -> bar.timestamp().getEpochSecond() == previousWeek);
            assertThat(history.bars().getLast().timestamp())
                    .isEqualTo(Instant.ofEpochSecond(result.get("timestamp").get(last).asLong()));
            assertThat(log.messages(Level.DEBUG)).noneMatch(m -> m.startsWith("Filled"));
        }
    }

    /**
     * Derived from the 1wk capture {@code no-close-tte-1wk} relabelled 1d and 5d (no 1d or 5d capture
     * has shown it: at 5d, hourly attempts between the sessions of 2026-12-08 and 12-09 always got the
     * bar with its close): the bar stamped 2026-12-07 00:00 Paris without a close, then Yahoo's live row at
     * 17:38:58 Paris the same day. The fill's guards make the bar that session, so the row is the session
     * a second time and is dropped by the mapper: one bar for 12-07, at the bar's stamp, with the bar's
     * volume. {@code withoutLiveRow} never merges at 1d or 5d, so without this the session would appear twice.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1d", "5d"})
    void theLiveRowAfterABarWhoseCloseWasFilledIsDroppedAtDailyIntervals(String wire) {
        ObjectNode body = relabelledTte1wk(wire);
        JsonNode result = body.at("/chart/result/0");
        int index = noCloseIndex(result);
        Instant stamp = Instant.parse("2026-12-06T23:00:00Z");
        Instant row = Instant.parse("2026-12-07T16:38:58Z");
        server.enqueue(new MockResponse().setResponseCode(200).setBody(body.toString()));

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(Symbol.of("X"), HistoryQuery.range(Range.THREE_MONTHS, Interval.fromWire(wire)));

            assertThat(history.bars()).hasSize(index + 1).noneMatch(bar -> bar.timestamp().equals(row));
            PriceBar last = history.bars().getLast();
            assertThat(last.timestamp()).isEqualTo(stamp);
            assertThat(last.close()).isEqualByComparingTo("81.05");
            assertThat(last.adjClose()).hasValueSatisfying(adj -> assertThat(adj).isEqualByComparingTo("81.05"));
            assertThat(last.volume()).contains(2_384_619L);
            assertThat(log.messages(Level.DEBUG))
                    .contains("Filled the missing close of the " + wire + " bar of " + stamp
                            + " with the regular market price 81.05")
                    .contains("Dropped Yahoo's live row at " + row + ": the " + wire + " bar of " + stamp
                            + " already holds it")
                    .noneMatch(m -> m.startsWith("Dropped") && m.endsWith("bars without a complete OHLC"));
        }
    }

    /**
     * The same derived 1d and 5d answers with {@code meta.regularMarketPrice} above the bar's high: the
     * guards fail, so the bar without a close is dropped as before and the live row is kept as the session.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1d", "5d"})
    void theLiveRowIsKeptWhenTheBarBeforeItCannotBeFilled(String wire) {
        ObjectNode body = relabelledTte1wk(wire);
        JsonNode result = body.at("/chart/result/0");
        BigDecimal high = result.at("/indicators/quote/0/high").get(noCloseIndex(result)).decimalValue();
        ((ObjectNode) result.get("meta")).put("regularMarketPrice", high.add(new BigDecimal("0.01")));
        Instant row = Instant.parse("2026-12-07T16:38:58Z");

        assertNoCloseBarDropped("no-close-tte-1wk as " + wire, body, Interval.fromWire(wire));

        server.enqueue(new MockResponse().setResponseCode(200).setBody(body.toString()));
        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(Symbol.of("X"), HistoryQuery.range(Range.THREE_MONTHS, Interval.fromWire(wire)));

            PriceBar last = history.bars().getLast();
            assertThat(last.timestamp()).isEqualTo(row);
            assertThat(last.close()).isEqualByComparingTo("81.05000305175781");
            assertThat(last.volume()).contains(2_384_619L);
            assertThat(log.messages(Level.DEBUG)).noneMatch(m -> m.startsWith("Dropped Yahoo's live row"));
        }
    }

    /**
     * At a coarse interval the bar without a close need not hold the live row's session (Yahoo rolls a
     * completed session into a coarse bar with a lag), so {@code ChartMapper} leaves the row to
     * {@code withoutLiveRow}, which merges it when its close differs from the filled one. Derived from
     * {@code no-close-tte-1wk} (also relabelled 1mo: the week bar before it is in November; at 3mo the weeks before it would share the quarter) with the
     * row's close and adjclose moved to 81.20, inside the bar's range, while {@code meta.regularMarketPrice}
     * stays 81.05.
     */
    @ParameterizedTest
    @ValueSource(strings = {"1wk", "1mo"})
    void theLiveRowAfterAFilledCoarseBarIsMergedWhenItsCloseDiffers(String wire) {
        ObjectNode body = relabelledTte1wk(wire);
        JsonNode result = body.at("/chart/result/0");
        int last = result.get("timestamp").size() - 1;
        ((ArrayNode) result.at("/indicators/quote/0/close")).set(last, new BigDecimal("81.20"));
        ((ArrayNode) result.at("/indicators/adjclose/0/adjclose")).set(last, new BigDecimal("81.20"));
        Instant stamp = Instant.parse("2026-12-06T23:00:00Z");
        Instant row = Instant.parse("2026-12-07T16:38:58Z");
        server.enqueue(new MockResponse().setResponseCode(200).setBody(body.toString()));

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(Symbol.of("X"), HistoryQuery.range(Range.THREE_MONTHS, Interval.fromWire(wire)));

            assertThat(history.bars()).noneMatch(bar -> bar.timestamp().equals(row));
            PriceBar merged = history.bars().getLast();
            assertThat(merged.timestamp()).isEqualTo(stamp);
            assertThat(merged.close()).isEqualByComparingTo("81.20");
            assertThat(merged.adjClose()).hasValueSatisfying(adj -> assertThat(adj).isEqualByComparingTo("81.20"));
            assertThat(merged.volume()).contains(2 * 2_384_619L);
            assertThat(log.messages(Level.DEBUG))
                    .contains("Filled the missing close of the " + wire + " bar of " + stamp
                            + " with the regular market price 81.05")
                    .contains("Merged Yahoo's live row at " + row + " into the " + wire + " bar of " + stamp
                            + ", which does not hold it yet")
                    .noneMatch(m -> m.startsWith("Dropped Yahoo's live row"));
        }
    }

    /** {@code no-close-tte-1wk} labelled {@code wire}, after checking that its bar and live row share the Paris date 2026-12-07. */
    private static ObjectNode relabelledTte1wk(String wire) {
        ObjectNode body = (ObjectNode) Captures.chart("no-close-tte-1wk").json();
        JsonNode result = body.at("/chart/result/0");
        JsonNode timestamps = result.get("timestamp");
        int last = timestamps.size() - 1;
        assertThat(noCloseIndex(result)).isEqualTo(last - 1);
        ZoneId paris = ZoneId.of(result.at("/meta/exchangeTimezoneName").asString());
        assertThat(paris).isEqualTo(ZoneId.of("Europe/Paris"));
        for (int i : new int[] {last - 1, last}) {
            assertThat(Instant.ofEpochSecond(timestamps.get(i).asLong()).atZone(paris).toLocalDate())
                    .isEqualTo(LocalDate.of(2026, 12, 7));
        }
        ((ObjectNode) result.get("meta")).put("dataGranularity", wire);
        return body;
    }

    private void assertNoCloseBarDropped(String capture, JsonNode body) {
        Interval interval = Interval.fromWire(Captures.chart(capture).json().at("/chart/result/0/meta/dataGranularity").asString());
        assertNoCloseBarDropped(capture, body, interval);
    }

    /** The answer {@code body}, derived from {@code capture}, comes back without its bar lacking a close, and without a fill. */
    private void assertNoCloseBarDropped(String capture, JsonNode body, Interval interval) {
        JsonNode result = body.at("/chart/result/0");
        int index = noCloseIndex(result);
        Instant stamp = Instant.ofEpochSecond(result.get("timestamp").get(index).asLong());
        int total = result.get("timestamp").size();
        server.enqueue(new MockResponse().setResponseCode(200).setBody(body.toString()));

        try (var log = LogCapture.ofLibrary()) {
            var history = service.getHistory(Symbol.of("X"), HistoryQuery.range(Range.THREE_MONTHS, interval));

            assertThat(history.bars()).as(capture).hasSize(total - 1)
                    .noneMatch(bar -> bar.timestamp().equals(stamp));
            assertThat(log.messages(Level.DEBUG)).as(capture)
                    .contains("Dropped 1 of " + total + " bars without a complete OHLC")
                    .noneMatch(m -> m.startsWith("Filled"));
        }
    }

    /** The index of the one bar in a no-close capture whose close is null. */
    private static int noCloseIndex(JsonNode result) {
        JsonNode close = result.at("/indicators/quote/0/close");
        List<Integer> nulls = new ArrayList<>();
        for (int i = 0; i < close.size(); i++) {
            if (close.get(i).isNull()) {
                nulls.add(i);
            }
        }
        assertThat(nulls).hasSize(1);
        return nulls.getFirst();
    }

    @Test
    void absentOrUnknownGranularityPasses() {
        // Both bodies carry a bar, so the empty-window skip does not hide the check.
        server.enqueue(oneBar(fullMeta("USD", "AAPL", "America/New_York")));
        var absent = service.getHistory(AAPL, HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_WEEK));
        assertThat(absent.bars()).hasSize(1);
        assertThat(absent.metadata().dataGranularity()).isEmpty();

        server.enqueue(oneBar(metaWithGranularity("\"7m\"")));
        var unknown = service.getHistory(AAPL, HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_WEEK));
        assertThat(unknown.bars()).hasSize(1);
        assertThat(unknown.metadata().dataGranularity()).isEmpty();
    }

    @Test
    void anEmptyWindowSkipsTheCheck() {
        // C11 is a weekend window labelled 1d with no bars; a 1wk request would otherwise mismatch (P18).
        server.enqueue(Captures.chart("aapl-weekend-1d").response());

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_WEEK));

        assertThat(history.bars()).isEmpty();
        assertThat(history.metadata().dataGranularity()).contains(Interval.ONE_DAY);
    }

    @Test
    void thirtyMinutePathChecksAgainst15mAndReports30m() throws Exception {
        // C4 at the 15m cap answers the 15m fetch.
        server.enqueue(Captures.chart("cap-15m-at").response());

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        assertThat(server.takeRequest().getRequestUrl().queryParameter("interval")).isEqualTo("15m");
        assertThat(history.bars()).isNotEmpty();
        assertThat(history.metadata().dataGranularity()).contains(Interval.THIRTY_MINUTES);
    }

    /** Yahoo's edge rule for an intraday {@code period1}: the captures do not record which one it applies. */
    enum EdgeRule {
        /** Bars stamped at or after {@code period1}. */
        FROM_PERIOD1 {
            @Override
            boolean keeps(long barStart, long period1) {
                return barStart >= period1;
            }
        },
        /** Those, plus the 15m bar that contains {@code period1}. */
        CONTAINING_PERIOD1 {
            @Override
            boolean keeps(long barStart, long period1) {
                return barStart + 900 > period1;
            }
        };

        abstract boolean keeps(long barStart, long period1);
    }

    @ParameterizedTest
    @CsvSource({"15:10,FROM_PERIOD1", "15:10,CONTAINING_PERIOD1", "15:20,FROM_PERIOD1", "15:20,CONTAINING_PERIOD1"})
    void thirtyMinuteMaxStartingMidSlotReturnsOnlyWholeBuckets(String time, EdgeRule edge) throws Exception {
        // D1 starts a 30m MAX 59 days before the clock. This clock puts that start mid-slot on 2026-11-25, inside
        // C4's 15m answer (cap-15m-at); the server answers from period1 under either edge rule. A bucket missing
        // its first 15m bar must not come back as a 30m bar: the first bar equals Yahoo's own 30m bar (C10).
        Instant start = Instant.parse("2026-11-25T" + time + ":00Z");
        serveFifteenMinuteCaptureFromPeriod1(edge);

        var history = new HistoryService(Fixtures.api(server, ChartApi.class),
                Clock.fixed(start.plus(Duration.ofDays(59)), ZoneOffset.UTC))
                .getHistory(AAPL, HistoryQuery.range(Range.MAX, Interval.THIRTY_MINUTES));

        assertThat(server.takeRequest().getRequestUrl().queryParameter("period1"))
                .isEqualTo(String.valueOf(start.getEpochSecond()));
        assertThat(history.bars().getFirst().timestamp()).isEqualTo(Instant.parse("2026-11-25T15:30:00Z"));
        assertIsYahoosThirtyMinuteBar(history.bars().getFirst());
    }

    @Test
    void thirtyMinutePeriodStartingMidSlotReturnsOnlyWholeBucketsFromTheStart() throws Exception {
        // The same rule for an explicit [start, end): no bar stamped before start, and no partial first bucket.
        Instant start = Instant.parse("2026-11-25T15:20:00Z");
        serveFifteenMinuteCaptureFromPeriod1(EdgeRule.CONTAINING_PERIOD1);

        var history = service.getHistory(AAPL,
                HistoryQuery.period(start, Instant.parse("2026-11-26T00:00:00Z"), Interval.THIRTY_MINUTES));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(Instant.parse("2026-11-25T15:30:00Z"));
        assertIsYahoosThirtyMinuteBar(history.bars().getFirst());
    }

    @Test
    void thirtyMinuteWindowStartingOnABucketBoundaryKeepsItsFirstBucket() throws Exception {
        Instant start = Instant.parse("2026-11-25T15:00:00Z");
        serveFifteenMinuteCaptureFromPeriod1(EdgeRule.FROM_PERIOD1);

        var history = new HistoryService(Fixtures.api(server, ChartApi.class),
                Clock.fixed(start.plus(Duration.ofDays(59)), ZoneOffset.UTC))
                .getHistory(AAPL, HistoryQuery.range(Range.MAX, Interval.THIRTY_MINUTES));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(start);
        assertIsYahoosThirtyMinuteBar(history.bars().getFirst());
    }

    /** Answers every request with C4's 15m capture, cut to the bars {@code edge} serves from the request's {@code period1}. */
    private void serveFifteenMinuteCaptureFromPeriod1(EdgeRule edge) {
        JsonNode capture = Captures.chart("cap-15m-at").json();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                long period1 = Long.parseLong(request.getRequestUrl().queryParameter("period1"));
                return new MockResponse().setHeader("Content-Type", "application/json")
                        .setBody(barsWhere(capture, barStart -> edge.keeps(barStart, period1)).toString());
            }
        });
    }

    /** A copy of a chart answer that keeps the bars whose timestamp passes {@code keep}. */
    private static JsonNode barsWhere(JsonNode chart, LongPredicate keep) {
        JsonNode copy = chart.deepCopy();
        var result = (ObjectNode) copy.at("/chart/result/0");
        JsonNode timestamps = result.get("timestamp");
        var kept = new ArrayList<Integer>();
        for (int i = 0; i < timestamps.size(); i++) {
            if (keep.test(timestamps.get(i).asLong())) {
                kept.add(i);
            }
        }
        result.set("timestamp", only(timestamps, kept));
        var quote = (ObjectNode) result.at("/indicators/quote/0");
        for (String field : List.copyOf(quote.propertyNames())) {
            quote.set(field, only(quote.get(field), kept));
        }
        return copy;
    }

    private static ArrayNode only(JsonNode array, List<Integer> indices) {
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        indices.forEach(i -> out.add(array.get(i)));
        return out;
    }

    /** Asserts {@code bar} equals the bar at its timestamp in Yahoo's own 30m answer (C10, {@code aapl-5d-30m}). */
    private static void assertIsYahoosThirtyMinuteBar(PriceBar bar) {
        JsonNode result = Captures.chart("aapl-5d-30m").json().at("/chart/result/0");
        JsonNode timestamps = result.get("timestamp");
        JsonNode quote = result.at("/indicators/quote/0");
        for (int i = 0; i < timestamps.size(); i++) {
            if (timestamps.get(i).asLong() == bar.timestamp().getEpochSecond()) {
                assertThat(bar.open()).isEqualByComparingTo(quote.get("open").get(i).decimalValue());
                assertThat(bar.high()).isEqualByComparingTo(quote.get("high").get(i).decimalValue());
                assertThat(bar.low()).isEqualByComparingTo(quote.get("low").get(i).decimalValue());
                assertThat(bar.close()).isEqualByComparingTo(quote.get("close").get(i).decimalValue());
                assertThat(bar.volume()).contains(quote.get("volume").get(i).asLong());
                return;
            }
        }
        throw new AssertionError("no 30m bar at " + bar.timestamp() + " in aapl-5d-30m");
    }

    @ParameterizedTest
    @CsvSource({"reliance,09:15", "teva-ta,09:50"})
    void thirtyMinuteBarsStartAtTheSessionOpen(String symbol, LocalTime open) {
        // yfinance#3096: sessions that open off the half-hour. The resampled bars are Yahoo's own 30m bars.
        server.enqueue(Captures.chart(symbol + "-5d-15m").response());
        JsonNode yahoo = Captures.chart(symbol + "-5d-30m").json().at("/chart/result/0");

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        assertThat(history.bars().getFirst().timestamp().atZone(history.zoneId()).toLocalTime()).isEqualTo(open);
        var expected = new ArrayList<Instant>();
        JsonNode closes = yahoo.at("/indicators/quote/0/close");
        for (int i = 0; i < closes.size(); i++) {
            if (!closes.get(i).isNull()) { // TASE closes early on Friday and pads the day with null bars
                expected.add(Instant.ofEpochSecond(yahoo.get("timestamp").get(i).asLong()));
            }
        }
        assertThat(history.bars()).extracting(PriceBar::timestamp).containsExactlyElementsOf(expected);
        JsonNode quote = yahoo.at("/indicators/quote/0");
        int bar = 0;
        for (int i = 0; i < closes.size(); i++) {
            if (!closes.get(i).isNull()) {
                PriceBar actual = history.bars().get(bar++);
                assertThat(actual.open()).isEqualByComparingTo(quote.get("open").get(i).decimalValue());
                assertThat(actual.close()).isEqualByComparingTo(closes.get(i).decimalValue());
            }
        }
    }

    @Test
    void thirtyMinuteRowAtTheSessionsEndStaysItsOwnBar() {
        // NSE's last bar (15:15) is half a bucket; Yahoo adds a row at the 15:30 close, at another price.
        server.enqueue(Captures.chart("reliance-5d-15m").response());

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        var last = history.bars().getLast();
        var beforeIt = history.bars().get(history.bars().size() - 2);
        assertThat(last.timestamp()).isEqualTo(Instant.parse("2026-12-18T10:00:00Z"));
        assertThat(last.close()).isEqualByComparingTo("1246");
        assertThat(beforeIt.timestamp()).isEqualTo(Instant.parse("2026-12-18T09:45:00Z"));
        assertThat(beforeIt.close()).isEqualByComparingTo("1256");
        assertThat(beforeIt.volume()).contains(880263L);
    }

    @Test
    void thirtyMinutePeriodStartingMidSlotCutsAtTheSessionsBoundary() {
        // 14 December, 09:20 in Mumbai: the first whole bar is 09:45, not the epoch grid's 09:30.
        server.enqueue(Captures.chart("reliance-5d-15m").response());
        Instant start = Instant.parse("2026-12-14T03:50:00Z");

        var history = service.getHistory(AAPL,
                HistoryQuery.period(start, Instant.parse("2026-12-19T00:00:00Z"), Interval.THIRTY_MINUTES));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(Instant.parse("2026-12-14T04:15:00Z"));
    }

    @ParameterizedTest
    @CsvSource({"2026-12-18T09:50:00Z", "2026-12-18T10:00:00Z"})   // 15:20 and 15:30 in Mumbai
    void thirtyMinutePeriodStartingAtTheCloseKeepsTheClosingRow(Instant start) {
        server.enqueue(Captures.chart("reliance-5d-15m").response());

        var history = service.getHistory(AAPL,
                HistoryQuery.period(start, Instant.parse("2026-12-19T00:00:00Z"), Interval.THIRTY_MINUTES));

        assertThat(history.bars()).extracting(PriceBar::timestamp)
                .containsExactly(Instant.parse("2026-12-18T10:00:00Z"));
    }

    @Test
    void thirtyMinuteEarlyCloseTodayLeavesEarlierDaysOnTheOpenGrid() {
        // The capture, told that the 18th's session ends at 14:00 in Mumbai, off the open's grid.
        server.enqueue(reliance(meta -> session(meta, 4).put("end", epoch("2026-12-18T08:30:00Z"))));
        JsonNode yahoo = Captures.chart("reliance-5d-30m").json().at("/chart/result/0/timestamp");
        Instant nextDay = Instant.parse("2026-12-15T00:00:00Z");

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        var expected = new ArrayList<Instant>();
        yahoo.forEach(t -> expected.add(Instant.ofEpochSecond(t.asLong())));
        expected.removeIf(t -> !t.isBefore(nextDay));
        assertThat(history.bars()).extracting(PriceBar::timestamp).filteredOn(t -> t.isBefore(nextDay))
                .containsExactlyElementsOf(expected);
    }

    @Test
    void thirtyMinuteCloseOffTheQuarterHourMovesNoBoundary() {
        server.enqueue(reliance(meta -> session(meta, 4).put("end", epoch("2026-12-18T09:55:00Z"))));   // 15:25 in Mumbai

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        assertThat(history.bars()).allMatch(bar -> bar.timestamp().getEpochSecond() % 900 == 0);
    }

    @Test
    void thirtyMinuteBoundariesFollowEachDaysOwnOpen() {
        // The capture, told that the 14th opened at 09:00 in Mumbai instead of 09:15.
        server.enqueue(reliance(meta -> session(meta, 0).put("start", epoch("2026-12-14T03:30:00Z"))));

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(Instant.parse("2026-12-14T03:30:00Z"));
        assertThat(history.bars()).extracting(PriceBar::timestamp).contains(Instant.parse("2026-12-15T03:45:00Z"));
    }

    @Test
    void thirtyMinuteClosingRowStaysSeparateWhenTheCurrentSessionIsTheNextOne() {
        server.enqueue(reliance(meta -> ((ObjectNode) meta.at("/currentTradingPeriod/regular"))
                .put("start", epoch("2026-12-21T03:45:00Z")).put("end", epoch("2026-12-21T10:00:00Z"))));

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        assertThat(history.bars().getLast().timestamp()).isEqualTo(Instant.parse("2026-12-18T10:00:00Z"));
    }

    @Test
    void thirtyMinuteBoundariesComeFromTheRegularSessionsWithPrePostAskedFor() {
        // With pre/post data meta.tradingPeriods is {pre, regular, post}; the 14th's open is moved 15 minutes.
        JsonNode capture = Captures.chart("aapl-5d-15m-prepost").json().deepCopy();
        var monday = (ObjectNode) capture.at("/chart/result/0/meta/tradingPeriods/regular/0/0");
        long open = monday.path("start").asLong();
        monday.put("start", open + 900);
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(capture.toString()));

        var history = service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES));

        assertThat(history.bars()).filteredOn(bar -> bar.timestamp().getEpochSecond() < open + 6 * 3600)
                .isNotEmpty()
                .allMatch(bar -> bar.timestamp().getEpochSecond() % 1800 == 900);
    }

    /** RELIANCE's 15m capture with its {@code meta} edited. */
    private static MockResponse reliance(Consumer<ObjectNode> edit) {
        JsonNode capture = Captures.chart("reliance-5d-15m").json().deepCopy();
        edit.accept((ObjectNode) capture.at("/chart/result/0/meta"));
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(capture.toString());
    }

    /** The {@code day}-th regular session of a chart answer's {@code meta.tradingPeriods}. */
    private static ObjectNode session(ObjectNode meta, int day) {
        return (ObjectNode) meta.at("/tradingPeriods/" + day + "/0");
    }

    private static long epoch(String instant) {
        return Instant.parse(instant).getEpochSecond();
    }

    @Test
    void thirtyMinuteMismatchNamesRequestedFetchedAndServed() {
        // C10's 60m answer (labelled 1h) answering the 15m fetch.
        server.enqueue(Captures.chart("aapl-5d-60m").response());

        assertThatThrownBy(() -> service.getHistory(AAPL, HistoryQuery.range(Range.FIVE_DAYS, Interval.THIRTY_MINUTES)))
                .isInstanceOfSatisfying(YFGranularityMismatchException.class, e -> {
                    assertThat(e.requested()).isEqualTo(Interval.THIRTY_MINUTES);
                    assertThat(e.fetched()).isEqualTo(Interval.FIFTEEN_MINUTES);
                    assertThat(e.served()).isEqualTo(C10_60M_SERVED);
                    assertThat(e).hasMessage("Yahoo served " + C10_60M_SERVED.wireValue()
                            + " bars for AAPL, requested 30m (fetched as 15m)");
                    assertThat(e.isRetryable()).isFalse();
                });
    }

    @Test
    void requestsRunInsideALogContextScope() throws Exception {
        var seen = new HashMap<String, String>();
        var api = Fixtures.apis(server, chain -> {
            seen.putAll(MDC.getCopyOfContextMap());
            return chain.proceed(chain.request());
        }).chart();
        server.enqueue(Captures.chart("max-period-1d").response());

        new HistoryService(api).getHistory(AAPL, HistoryQuery.of(Interval.ONE_DAY).range(Range.ONE_MONTH).build());

        assertThat(seen).containsEntry("yf.op", "history").containsEntry("yf.symbol", "AAPL");
        assertThat(MDC.get("yf.op")).isNull(); // cleared once the call returns
    }


    /** A 200 chart answer with {@code meta} and one complete bar. */
    private static MockResponse oneBar(String meta) {
        return new MockResponse().setResponseCode(200).setBody(
                "{\"chart\":{\"result\":[{\"meta\":" + meta + ","
                        + "\"timestamp\":[1700000000],"
                        + "\"indicators\":{\"quote\":[{\"open\":[1.0],\"high\":[1.2],\"low\":[0.9],\"close\":[1.1]}]}}],"
                        + "\"error\":null}}");
    }

    /** {@link #fullMeta(String, String, String)} for AAPL in USD with {@code dataGranularity} set to the JSON value given. */
    private static String metaWithGranularity(String granularityJson) {
        String meta = fullMeta("USD", "AAPL", "America/New_York");
        return meta.substring(0, meta.length() - 1) + ",\"dataGranularity\":" + granularityJson + "}";
    }

    /** A complete, valid chart {@code meta} object with an empty {@code validRanges}. */
    private static String fullMeta(String currency, String symbol, String timezone) {
        return fullMeta(currency, symbol, timezone, "[]");
    }

    /** As above, but with an explicit {@code validRanges} JSON array. */
    private static String fullMeta(String currency, String symbol, String timezone, String validRangesJson) {
        return "{\"currency\":\"" + currency + "\",\"symbol\":\"" + symbol + "\","
                + "\"exchangeName\":\"NMS\",\"fullExchangeName\":\"NasdaqGS\",\"instrumentType\":\"EQUITY\","
                + "\"firstTradeDate\":345479400,\"regularMarketTime\":1700172800,"
                + "\"exchangeTimezoneName\":\"" + timezone + "\",\"regularMarketPrice\":190.5,"
                + "\"chartPreviousClose\":186.9,\"priceHint\":2,\"hasPrePostMarketData\":true,"
                + "\"validRanges\":" + validRangesJson + ","
                + "\"currentTradingPeriod\":{"
                + "\"pre\":{\"start\":1700126400,\"end\":1700145000},"
                + "\"regular\":{\"start\":1700145000,\"end\":1700168400},"
                + "\"post\":{\"start\":1700168400,\"end\":1700184000}}}";
    }
}
