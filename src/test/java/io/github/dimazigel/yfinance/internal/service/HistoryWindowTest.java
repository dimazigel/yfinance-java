package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.exception.YFGranularityMismatchException;
import io.github.dimazigel.yfinance.internal.api.ChartApi;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.Consumer;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The rows Yahoo adds outside an explicit {@code [start, end)} window (yfinance#3091), on answers taken on
 * Tuesday 2026-12-22 before the US open: Monday the 21st is the latest completed session, and
 * {@code currentTradingPeriod} is already the 22nd's.
 */
class HistoryWindowTest {

    private static final Symbol AAPL = Symbol.of("AAPL");
    private static final Instant MONDAY_OPEN = Instant.parse("2026-12-21T14:30:00Z");
    /** When AAPL last traded: the stamp of Yahoo's live row in the captures. */
    private static final Instant MONDAY_LAST_TRADE = Instant.parse("2026-12-21T21:00:01Z");
    private static final Instant TUESDAY = Instant.parse("2026-12-22T05:00:00Z"); // midnight in New York
    private static final Instant WEDNESDAY = Instant.parse("2026-12-23T05:00:00Z");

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

    // --- the end of the window ---

    @Test
    void aPastIntradayWindowDoesNotEndWithALaterPrice() {
        // Monday 10:00 to 11:00 in New York; Yahoo adds Monday's 16:00 closing row, flat and without volume.
        var history = history("window-past-15m", "2026-12-21T15:00:00Z", "2026-12-21T16:00:00Z", Interval.FIFTEEN_MINUTES);

        assertThat(history.bars()).extracting(PriceBar::timestamp).containsExactly(
                Instant.parse("2026-12-21T15:00:00Z"), Instant.parse("2026-12-21T15:15:00Z"),
                Instant.parse("2026-12-21T15:30:00Z"), Instant.parse("2026-12-21T15:45:00Z"));
    }

    @Test
    void aPastThirtyMinuteWindowDoesNotEndWithALaterPrice() {
        var history = history("window-past-15m", "2026-12-21T15:00:00Z", "2026-12-21T16:00:00Z", Interval.THIRTY_MINUTES);

        assertThat(history.bars()).extracting(PriceBar::timestamp).containsExactly(
                Instant.parse("2026-12-21T15:00:00Z"), Instant.parse("2026-12-21T15:30:00Z"));
    }

    @Test
    void theBarStampedAtTheEndIsNotInTheWindow() {
        var history = history("window-end-1d", "2026-12-16T00:00:00Z", "2026-12-22T00:00:00Z", Interval.ONE_DAY);

        assertThat(history.bars()).hasSize(6);
        assertThat(history.bars().getLast().timestamp()).isEqualTo(Instant.parse("2026-12-21T00:00:00Z"));
    }

    @Test
    void theLiveRowAfterTheEndIsNotMergedIntoTheWeek() {
        // The week bar holds Monday; the row is Tuesday's trading, after the window's end.
        long monday = Captures.chart("window-end-1wk").json()
                .at("/chart/result/0/indicators/quote/0/volume/1").asLong();

        var history = history("window-end-1wk", "2026-12-14T00:00:00Z", "2026-12-22T00:00:00Z", Interval.ONE_WEEK);

        assertThat(history.bars()).hasSize(2);
        assertThat(history.bars().getLast().volume()).contains(monday);
    }

    @Test
    void anEventAfterTheEndIsNotInTheWindow() {
        // The window ends at the ex-date's midnight in New York; the dividend is stamped at that day's open.
        var before = history("window-event-1d", "2026-11-02T05:00:00Z", "2026-11-12T05:00:00Z", Interval.ONE_DAY);
        var including = history("window-event-1d", "2026-11-02T05:00:00Z", "2026-11-13T05:00:00Z", Interval.ONE_DAY);

        assertThat(before.dividends()).isEmpty();
        assertThat(before.bars()).hasSize(8);
        assertThat(including.dividends()).hasSize(1);
    }

    @Test
    void splitsAndCapitalGainsAfterTheEndAreNotInTheWindowEither() {
        Consumer<ObjectNode> addEvents = result -> {
            var events = (ObjectNode) result.get("events");
            events.putObject("splits").putObject("1794493800").put("date", 1794493800L)
                    .put("numerator", 2).put("denominator", 1).put("splitRatio", "2:1");
            events.putObject("capitalGains").putObject("1794493800").put("date", 1794493800L).put("amount", 1.5);
        };

        var before = history("window-event-1d", addEvents,
                HistoryQuery.period(at("2026-11-02T05:00:00Z"), at("2026-11-12T05:00:00Z"), Interval.ONE_DAY));
        var including = history("window-event-1d", addEvents,
                HistoryQuery.period(at("2026-11-02T05:00:00Z"), at("2026-11-13T05:00:00Z"), Interval.ONE_DAY));

        assertThat(before.splits()).isEmpty();
        assertThat(before.capitalGains()).isEmpty();
        assertThat(including.splits()).hasSize(1);
        assertThat(including.capitalGains()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"2026-12-21T17:00:00Z", "2026-12-21T21:00:00Z"}) // Monday noon, and the close: the row is a second later
    void theLiveRowOfASessionThatOpenedInTheWindowIsKept(Instant end) {
        // Yahoo stamps the row at the last trade, not at the open. The current session is already Tuesday's.
        var history = history("window-to-noon-1mo", b -> { },
                HistoryQuery.period(at("2026-12-21T05:00:00Z"), end, Interval.ONE_MONTH));

        assertThat(history.bars()).extracting(PriceBar::timestamp).containsExactly(MONDAY_LAST_TRADE);
    }

    @Test
    void theLiveRowOfASessionThatOpenedAtTheEndIsDropped() {
        var history = history("window-to-noon-1mo", b -> { },
                HistoryQuery.period(at("2026-12-20T05:00:00Z"), MONDAY_OPEN, Interval.ONE_MONTH));

        assertThat(history.bars()).isEmpty();
    }

    @Test
    void aWeekWhoseFirstSessionOpensAfterTheEndIsDropped() {
        // UTC midnight on Monday is 01:00 in Paris: after the week bar's stamp, before Monday's open.
        var history = history("no-close-tte-1wk", "2026-10-01T00:00:00Z", "2026-12-07T00:00:00Z", Interval.ONE_WEEK);

        assertThat(history.bars().getLast().timestamp()).isEqualTo(at("2026-11-29T23:00:00Z"));
    }

    @Test
    void aMonthWhoseFirstSessionOpensAtTheEndIsDropped() {
        // 1 December 00:00 UTC is 09:00 in Tokyo, the open; Yahoo answers with all of December.
        var history = history("window-utc-midnight-1mo", "2026-09-01T00:00:00Z", "2026-12-01T00:00:00Z", Interval.ONE_MONTH);

        assertThat(history.bars()).extracting(bar -> bar.timestamp().atZone(history.zoneId()).getMonthValue())
                .containsExactly(9, 10, 11);
    }

    @Test
    void aMissingCloseIsNotFilledWithAPriceFromAfterTheEnd() {
        // The week of Monday 7 December, which Yahoo serves without a close. Monday's price fills it; one
        // from Tuesday's session, in the same week but after the window, does not.
        var query = HistoryQuery.period(at("2026-10-01T00:00:00Z"), at("2026-12-08T00:00:00Z"), Interval.ONE_WEEK);
        Consumer<ObjectNode> tradedOnTuesday = result -> ((ObjectNode) result.get("meta"))
                .put("regularMarketTime", at("2026-12-08T09:10:00Z").getEpochSecond());

        assertThat(history("no-close-vod-1wk", b -> { }, query).bars().getLast().timestamp())
                .isEqualTo(at("2026-12-07T00:00:00Z"));
        assertThat(history("no-close-vod-1wk", tradedOnTuesday, query).bars().getLast().timestamp())
                .isEqualTo(at("2026-11-30T00:00:00Z"));
    }

    @Test
    void anIntradayRowStampedAtTheLastTradeIsJudgedByItsStamp() {
        // As for SPY that day: the closing row's stamp is regularMarketTime, but it holds no session.
        Consumer<ObjectNode> closedOnTheHour = result -> ((ObjectNode) result.get("meta"))
                .put("regularMarketTime", at("2026-12-21T21:00:00Z").getEpochSecond());

        var history = history("window-past-15m", closedOnTheHour, HistoryQuery.period(
                at("2026-12-21T15:00:00Z"), at("2026-12-21T16:00:00Z"), Interval.FIFTEEN_MINUTES));

        assertThat(history.bars()).hasSize(4);
    }

    // --- the start of the window ---

    @ParameterizedTest
    @CsvSource({"window-after-close-1d,ONE_DAY", "window-after-close-1wk,ONE_WEEK"})
    void theLiveRowOfASessionThatEndedBeforeTheStartIsDropped(String capture, Interval interval) {
        // Tuesday, asked for before Tuesday's open: Yahoo answers with Monday's row.
        assertThat(history(capture, b -> { }, HistoryQuery.period(TUESDAY, WEDNESDAY, interval)).bars()).isEmpty();
        assertThat(history(capture, b -> { }, HistoryQuery.of(interval).period(TUESDAY).build()).bars()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"window-after-close-1d,ONE_DAY", "window-after-close-1wk,ONE_WEEK"})
    void theLiveRowOfTheOpenSessionIsKeptWhenTheLastTradeIsBeforeTheStart(String capture, Interval interval) {
        // The same row as if stamped at 10:05 on Tuesday, for a window from 10:10: the session goes on.
        Consumer<ObjectNode> tradedOnTuesday = result -> {
            long trade = at("2026-12-22T15:05:00Z").getEpochSecond();
            ((ArrayNode) result.get("timestamp")).set(0, trade);
            ((ObjectNode) result.get("meta")).put("regularMarketTime", trade);
        };

        var history = history(capture, tradedOnTuesday,
                HistoryQuery.period(at("2026-12-22T15:10:00Z"), WEDNESDAY, interval));

        assertThat(history.bars()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({
        "2026-11-02T14:30:00Z, 2026-11-02T14:30:00Z",  // the open
        "2026-11-02T17:00:00Z, 2026-11-02T14:30:00Z",  // noon: the session is partly in the window
        "2026-11-02T20:59:00Z, 2026-11-02T14:30:00Z",  // a minute before the close
        "2026-11-03T00:00:00Z, 2026-11-03T14:30:00Z",  // UTC midnight is the evening after the close in New York
    })
    void aDayWhoseSessionEndedBeforeTheStartIsDropped(Instant start, Instant firstBar) {
        var history = history("window-event-1d", b -> { },
                HistoryQuery.period(start, at("2026-11-12T05:00:00Z"), Interval.ONE_DAY));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(firstBar);
    }

    @Test
    void aLiveRowIsDroppedOnTheEveningOfItsOwnSession() {
        // Before Yahoo moves currentTradingPeriod to the next day.
        Consumer<ObjectNode> stillMonday = result -> {
            var regular = (ObjectNode) result.at("/meta/currentTradingPeriod/regular");
            regular.put("start", MONDAY_OPEN.getEpochSecond()).put("end", at("2026-12-21T21:00:00Z").getEpochSecond());
        };

        var history = history("window-after-close-1d", stillMonday,
                HistoryQuery.period(at("2026-12-21T23:00:00Z"), WEDNESDAY, Interval.ONE_DAY));

        assertThat(history.bars()).isEmpty();
    }

    @Test
    void aFiveDayBarWhoseSessionEndedBeforeTheStartIsDropped() {
        Consumer<ObjectNode> fiveDay = result -> ((ObjectNode) result.get("meta")).put("dataGranularity", "5d");

        var history = history("window-event-1d", fiveDay,
                HistoryQuery.period(at("2026-11-03T00:00:00Z"), at("2026-11-12T05:00:00Z"), Interval.FIVE_DAYS));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(at("2026-11-03T14:30:00Z"));
    }

    @ParameterizedTest
    @CsvSource({"2026-12-16T18:00:00Z", "2026-12-16T23:59:30Z"}) // Yahoo writes a 24-hour session's end as 23:59
    void aDayOfARoundTheClockMarketIsKeptUntilMidnight(Instant start) {
        var history = history("window-end-1d", b -> { },
                HistoryQuery.period(start, at("2026-12-22T00:00:00Z"), Interval.ONE_DAY));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(at("2026-12-16T00:00:00Z"));
    }

    @Test
    void anEarlyCloseTodayDoesNotDropAFullDayPartlyInTheWindow() {
        // The length of a session is known for the current one only; on a half day it is three and a half hours.
        Consumer<ObjectNode> halfDay = result -> {
            var regular = (ObjectNode) result.at("/meta/currentTradingPeriod/regular");
            regular.put("end", regular.get("start").asLong() + 12_600);
        };

        var history = history("window-event-1d", halfDay,
                HistoryQuery.period(at("2026-11-02T19:30:00Z"), at("2026-11-12T05:00:00Z"), Interval.ONE_DAY));

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(at("2026-11-02T14:30:00Z"));
    }

    @Test
    void aWeekThatBeganBeforeTheStartIsKept() {
        var history = history("window-end-1wk", "2026-12-16T00:00:00Z", "2026-12-22T00:00:00Z", Interval.ONE_WEEK);

        assertThat(history.bars().getFirst().timestamp()).isEqualTo(at("2026-12-14T00:00:00Z"));
    }

    // --- what is not a window ---

    @Test
    void aRangeKeepsEveryRow() {
        assertThat(history("window-after-close-1d", b -> { }, HistoryQuery.range(Range.ONE_DAY, Interval.ONE_DAY)).bars())
                .hasSize(1);
        assertThat(history("window-past-15m", b -> { }, HistoryQuery.range(Range.MAX, Interval.FIFTEEN_MINUTES)).bars())
                .hasSize(5);
    }

    @Test
    void anOpenEndedWindowKeepsARowLaterThanOurClock() {
        // "Now" is this machine's clock; Yahoo's, which stamps the live row, may be ahead of it.
        service = new HistoryService(Fixtures.api(server, ChartApi.class),
                Clock.fixed(at("2026-12-21T16:00:00Z"), ZoneOffset.UTC));

        var history = history("window-past-15m", b -> { },
                HistoryQuery.of(Interval.FIFTEEN_MINUTES).period(at("2026-12-21T15:00:00Z")).build());

        assertThat(history.bars().getLast().timestamp()).isEqualTo(at("2026-12-21T21:00:00Z"));
    }

    @Test
    void aWrongGranularityStillThrowsWhenNoBarIsInTheWindow() {
        assertThatThrownBy(() -> history("max-range-1d", "1970-01-01T00:16:40Z", "1970-01-01T00:33:20Z", Interval.ONE_DAY))
                .isInstanceOf(YFGranularityMismatchException.class);
    }

    @Test
    void droppedRowsAreOneDebugLine() {
        try (var log = LogCapture.of(HistoryWindow.class)) {
            history("window-end-1wk", "2026-12-14T00:00:00Z", "2026-12-22T00:00:00Z", Interval.ONE_WEEK);

            assertThat(log.messages(Level.DEBUG)).containsExactly(
                    "Dropped 1 1wk bar(s) and 0 event(s) outside the window from 2026-12-14T00:00:00Z to 2026-12-22T00:00:00Z");
        }
    }

    @Test
    void aWindowThatHoldsEveryRowLogsNothing() {
        try (var log = LogCapture.of(HistoryWindow.class)) {
            history("window-event-1d", "2026-11-02T05:00:00Z", "2026-11-13T05:00:00Z", Interval.ONE_DAY);

            assertThat(log.messages(Level.DEBUG)).isEmpty();
        }
    }

    private static Instant at(String instant) {
        return Instant.parse(instant);
    }

    private PriceHistory history(String capture, String start, String end, Interval interval) {
        return history(capture, b -> { }, HistoryQuery.period(at(start), at(end), interval));
    }

    /** {@code query} answered with {@code capture}, its {@code chart.result[0]} changed by {@code edit}. */
    private PriceHistory history(String capture, Consumer<ObjectNode> edit, HistoryQuery query) {
        var body = Captures.chart(capture).json().deepCopy();
        edit.accept((ObjectNode) body.at("/chart/result/0"));
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString()));
        return service.getHistory(AAPL, query);
    }
}
