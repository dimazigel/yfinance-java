package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.internal.api.ChartApi;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.node.ObjectNode;

/**
 * Short windows of a CME future, which Yahoo answers without bars (yfinance#3208), on ES=F's answers of
 * Friday 2027-01-01, a holiday: the current session is still Thursday the 31st's, and the 25th had none.
 */
class CmeWindowTest {

    private static final Symbol ES = Symbol.of("ES=F");
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final Instant NOW = Instant.parse("2027-01-01T08:31:00Z");

    private MockWebServer server;
    private HistoryService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private PriceHistory history(HistoryQuery query, String wide) {
        server.enqueue(Captures.chart("cme-short-1d").response());
        server.enqueue(Captures.chart(wide).response());
        return service.getHistory(ES, query);
    }

    private static List<String> days(PriceHistory history) {
        return history.bars().stream().map(bar -> LocalDate.ofInstant(bar.timestamp(), NEW_YORK).toString()).distinct().toList();
    }

    private static Instant midnight(String day) {
        return LocalDate.parse(day).atStartOfDay(NEW_YORK).toInstant();
    }

    @Test
    void aShortRangeIsAskedForAgainAndCutToItsSessions() throws Exception {
        PriceHistory history;
        try (var log = LogCapture.of(HistoryService.class)) {
            history = history(HistoryQuery.range(Range.FIVE_DAYS, Interval.ONE_DAY), "cme-wide-1d");
            assertThat(log.messages(Level.DEBUG)).anyMatch(m -> m.startsWith("No bars for a CME future"));
        }

        assertThat(history.metadata().previousClose()).as("the close before the window asked for, not the longer one's")
                .isEqualByComparingTo("7480.25");
        // Five weekdays back from the 31st, as Yahoo counts KC=F's 5d: the 25th is one of them.
        assertThat(days(history)).containsExactly("2026-12-28", "2026-12-29", "2026-12-30", "2026-12-31");
        assertThat(server.getRequestCount()).isEqualTo(2);
        assertThat(server.takeRequest().getRequestUrl().queryParameter("range")).isEqualTo("5d");
        HttpUrl wider = server.takeRequest().getRequestUrl();
        assertThat(wider.queryParameter("range")).isNull();
        assertThat(wider.queryParameter("interval")).isEqualTo("1d");
        assertThat(wider.queryParameter("period2")).isEqualTo(String.valueOf(NOW.getEpochSecond()));
        assertThat(wider.queryParameter("period1")).isEqualTo(String.valueOf(NOW.minus(Duration.ofDays(8).minusMinutes(1)).getEpochSecond()));
    }

    @Test
    void oneDayIsTheCurrentSession() {
        PriceHistory history = history(HistoryQuery.range(Range.ONE_DAY, Interval.ONE_HOUR), "cme-wide-1h");

        assertThat(days(history)).containsExactly("2026-12-31");
        assertThat(history.bars()).hasSizeGreaterThan(10);
    }

    @Test
    void anExplicitPeriodIsCutAtBothEnds() {
        PriceHistory daily = history(HistoryQuery.period(midnight("2026-12-29"), midnight("2026-12-31"), Interval.ONE_DAY), "cme-wide-1d");
        assertThat(days(daily)).containsExactly("2026-12-29", "2026-12-30");

        Instant start = Instant.parse("2026-12-29T15:00:00Z");
        Instant end = Instant.parse("2026-12-29T18:00:00Z");
        PriceHistory hourly = history(HistoryQuery.period(start, end, Interval.ONE_HOUR), "cme-wide-1h");
        assertThat(hourly.bars()).extracting(PriceBar::timestamp)
                .containsExactly(start, start.plus(Duration.ofHours(1)), start.plus(Duration.ofHours(2)));
    }

    @Test
    void anEndFarInTheFutureDoesNotMakeAShortWindowLong() {
        PriceHistory history = history(
                HistoryQuery.period(midnight("2026-12-30"), midnight("2027-02-01"), Interval.ONE_DAY), "cme-wide-1d");

        assertThat(days(history)).containsExactly("2026-12-30", "2026-12-31");
    }

    @Test
    void aStartDuringASessionKeepsItsDay() {
        PriceHistory history = history(HistoryQuery.of(Interval.ONE_DAY).period(Instant.parse("2026-12-30T15:00:00Z")).build(), "cme-wide-1d");

        assertThat(days(history)).containsExactly("2026-12-30", "2026-12-31");
    }

    /** Yahoo ends a week at the window's end too (KC=F), so an old window is the same whenever it is asked for. */
    @Test
    void weeksHoldOnlyTheDaysToTheEnd() {
        PriceHistory history = history(
                HistoryQuery.period(midnight("2026-12-28"), midnight("2026-12-30"), Interval.ONE_WEEK), "cme-wide-1d");

        assertThat(history.bars()).singleElement().satisfies(week -> {
            assertThat(week.low()).isEqualByComparingTo("7438");
            assertThat(week.close()).isEqualByComparingTo("7455");
        });
    }

    /** Only a CME future's zeros mean "no value": another symbol's close-only row keeps its close. */
    @Test
    void anotherSymbolsZeroRowIsKept() {
        ObjectNode body = (ObjectNode) Captures.chart("cme-wide-1wk").json();
        ((ObjectNode) body.at("/chart/result/0/meta")).remove("isCMEFuture");
        ((ObjectNode) body.at("/chart/result/0/meta")).put("dataGranularity", "1d");
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString()));

        assertThat(service.getHistory(ES, HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_DAY)).bars()).hasSize(3)
                .last().satisfies(bar -> assertThat(bar.close()).isEqualByComparingTo("7306"));
    }

    /** Yahoo's own first week would hold the 24th, which the longer request reaches and the window does not. */
    @Test
    void weeksNearNowAreBuiltFromTheWindowsDays() throws Exception {
        ObjectNode weekly = (ObjectNode) Captures.chart("cme-short-1d").json(); // as Yahoo labels its empty 1wk answer
        ((ObjectNode) weekly.at("/chart/result/0/meta")).put("dataGranularity", "1wk");
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(weekly.toString()));
        server.enqueue(Captures.chart("cme-wide-1d").response());

        PriceHistory history = service.getHistory(ES, HistoryQuery.range(Range.FIVE_DAYS, Interval.ONE_WEEK));

        assertThat(history.bars()).singleElement().satisfies(week -> {
            assertThat(week.timestamp()).isEqualTo(midnight("2026-12-28"));
            assertThat(week.open()).isEqualByComparingTo("7488.5");
            assertThat(week.high()).isEqualByComparingTo("7498");
            assertThat(week.low()).isEqualByComparingTo("7272");
            assertThat(week.close()).isEqualByComparingTo("7315.5");
            assertThat(week.volume()).as("the sum of its days, as in Yahoo's own 1wk bar").contains(4207958L);
        });
        assertThat(history.metadata().dataGranularity()).contains(Interval.ONE_WEEK);
        server.takeRequest();
        assertThat(server.takeRequest().getRequestUrl().queryParameter("interval")).isEqualTo("1d");
    }

    @Test
    void weeksHoldOnlyTheDaysFromTheStart() {
        PriceHistory history = history(HistoryQuery.of(Interval.ONE_WEEK).period(midnight("2026-12-31")).build(), "cme-wide-1d");

        assertThat(history.bars()).singleElement().satisfies(week -> {
            assertThat(week.timestamp()).isEqualTo(midnight("2026-12-28"));
            assertThat(week.open()).isEqualByComparingTo("7387.75");
        });
    }

    /**
     * The live row that ends a 1wk answer, all 0 but its close, is dropped: merged, it made the week's low 0.
     * Its close is the last trade, where the week, which holds the session, has the settlement, as the 1d bar.
     */
    @Test
    void aZeroLiveRowIsDropped() {
        server.enqueue(Captures.chart("cme-wide-1wk").response());

        PriceHistory history = service.getHistory(ES, HistoryQuery.range(Range.ONE_MONTH, Interval.ONE_WEEK));

        assertThat(days(history)).containsExactly("2026-12-21", "2026-12-28");
        PriceBar week = history.bars().getLast();
        assertThat(week.low()).isEqualByComparingTo("7272");
        assertThat(week.high()).isEqualByComparingTo("7498");
        assertThat(week.close()).isEqualByComparingTo("7315.5");
        assertThat(week.volume()).contains(4207958L);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    /**
     * From Saturday the 2nd on, 5d begins more than eight days ago: Friday the 25th, a holiday, is one of its
     * days. The request ends now, since trading starts again on Sunday evening; at 1m it begins later instead.
     */
    @ParameterizedTest
    @CsvSource({"ONE_HOUR, 2027-01-02T12:00:00Z", "ONE_HOUR, 2027-01-04T01:00:00Z", "ONE_MINUTE, 2027-01-04T01:00:00Z"})
    void fiveDaysOnTheWeekendAfterAHolidayIsAskedForAgain(Interval interval, Instant now) throws Exception {
        server.enqueue(Captures.chart("cme-short-1d").response());
        server.enqueue(Captures.chart("cme-short-1d").response());

        new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(now, ZoneOffset.UTC))
                .getHistory(ES, HistoryQuery.range(Range.FIVE_DAYS, interval));

        assertThat(server.getRequestCount()).isEqualTo(2);
        server.takeRequest();
        HttpUrl longer = server.takeRequest().getRequestUrl();
        Instant start = interval == Interval.ONE_MINUTE ? now.minus(CmeWindow.SPAN) : midnight("2026-12-25");
        assertThat(longer.queryParameter("period1")).isEqualTo(String.valueOf(start.getEpochSecond()));
        assertThat(longer.queryParameter("period2")).isEqualTo(String.valueOf(now.getEpochSecond()));
    }

    /** Its last session is too long ago: a second request could be past what Yahoo serves, which is an error. */
    @ParameterizedTest
    @CsvSource({"ONE_DAY", "FIVE_DAYS"})
    void aContractThatNoLongerTradesIsAskedForOnce(Range range) {
        server.enqueue(Captures.chart("cme-short-1d").response());

        var service = new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(NOW.plus(Duration.ofDays(70)), ZoneOffset.UTC));

        assertThat(service.getHistory(ES, HistoryQuery.range(range, Interval.FIFTEEN_MINUTES)).bars()).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    /** A month or quarter holds the window's days only, and is stamped at a month the window has. */
    @ParameterizedTest
    @CsvSource({"ONE_MONTH", "THREE_MONTHS"})
    void monthsAreBuiltFromTheWindowsDaysToo(Interval interval) throws Exception {
        PriceHistory history = history(HistoryQuery.range(Range.FIVE_DAYS, interval), "cme-wide-1d");

        assertThat(history.bars()).singleElement().satisfies(month -> {
            assertThat(month.timestamp()).isEqualTo(midnight("2026-12-01"));
            assertThat(month.open()).isEqualByComparingTo("7488.5");
            assertThat(month.low()).isEqualByComparingTo("7272");
            assertThat(month.close()).isEqualByComparingTo("7315.5");
        });
        server.takeRequest();
        assertThat(server.takeRequest().getRequestUrl().queryParameter("interval")).isEqualTo("1d");
    }

    /** Two days on either side of New Year: two months and two weeks, but one quarter, counted from December. */
    @ParameterizedTest
    @CsvSource({"ONE_WEEK, 2026-12-28 2027-01-04", "ONE_MONTH, 2026-12-01 2027-01-01", "THREE_MONTHS, 2026-12-01"})
    void daysAreGroupedByTheirPeriod(Interval interval, String stamps) {
        var days = List.of(day("2026-12-31", 10, 7L), day("2027-01-04", 20, 5L));

        List<PriceBar> bars = CmeWindow.coarse(days, interval, NEW_YORK);

        assertThat(bars).extracting(PriceBar::timestamp)
                .containsExactlyElementsOf(java.util.Arrays.stream(stamps.split(" ")).map(CmeWindowTest::midnight).toList());
        assertThat(bars.getLast().close()).isEqualByComparingTo("20");
    }

    @Test
    void aDayWithoutAVolumeLeavesTheSumUnknown() {
        var days = List.of(day("2026-12-30", 10, 7L), day("2026-12-31", 20, null));

        assertThat(CmeWindow.coarse(days, Interval.ONE_WEEK, NEW_YORK)).singleElement()
                .satisfies(week -> assertThat(week.volume()).isEmpty());
        assertThat(CmeWindow.coarse(List.of(), Interval.ONE_WEEK, NEW_YORK)).isEmpty();
    }

    private static PriceBar day(String date, int price, Long volume) {
        var value = java.math.BigDecimal.valueOf(price);
        return new PriceBar(midnight(date), value, value, value, value, java.util.Optional.of(value), java.util.Optional.ofNullable(volume));
    }

    @Test
    void thirtyMinuteBarsAreAskedForAgainAs15m() throws Exception {
        server.enqueue(Captures.chart("cme-short-1d").response());
        server.enqueue(Captures.chart("cme-short-1d").response());

        assertThat(service.getHistory(ES, HistoryQuery.range(Range.ONE_DAY, Interval.THIRTY_MINUTES)).bars()).isEmpty();

        server.takeRequest();
        assertThat(server.takeRequest().getRequestUrl().queryParameter("interval")).isEqualTo("15m");
    }

    @Test
    void anEmptyAnswerToTheLongerRequestIsAnEmptyHistory() {
        assertThat(history(HistoryQuery.range(Range.FIVE_DAYS, Interval.ONE_DAY), "cme-short-1d").bars()).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @ParameterizedTest
    @CsvSource({"ONE_MONTH", "MAX", "YEAR_TO_DATE"})
    void aLongRangeIsAskedForOnce(Range range) {
        server.enqueue(Captures.chart("cme-short-1d").response());

        assertThat(service.getHistory(ES, HistoryQuery.range(range, Interval.ONE_DAY)).bars()).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void anotherSymbolsEmptyAnswerIsAskedForOnce() {
        ObjectNode body = (ObjectNode) Captures.chart("cme-short-1d").json();
        ((ObjectNode) body.at("/chart/result/0/meta")).remove("isCMEFuture");
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString()));

        assertThat(service.getHistory(Symbol.of("KC=F"), HistoryQuery.range(Range.FIVE_DAYS, Interval.ONE_DAY)).bars()).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    /** In the first week of January {@code ytd} is a short range too: from midnight on the 1st. */
    @Test
    void yearToDateIsShortInTheFirstWeekOfJanuary() throws Exception {
        Instant monday = Instant.parse("2027-01-04T20:00:00Z");
        ObjectNode body = (ObjectNode) Captures.chart("cme-short-1d").json();
        ObjectNode regular = (ObjectNode) body.at("/chart/result/0/meta/currentTradingPeriod/regular");
        regular.put("start", midnight("2027-01-04").getEpochSecond()).put("end", midnight("2027-01-05").getEpochSecond() - 60);
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString()));
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody(body.toString()));

        new HistoryService(Fixtures.api(server, ChartApi.class), Clock.fixed(monday, ZoneOffset.UTC))
                .getHistory(ES, HistoryQuery.range(Range.YEAR_TO_DATE, Interval.ONE_DAY));

        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    /** The end moves later first, never past now; the start moves back by the rest. Days before now. */
    @ParameterizedTest
    @CsvSource({
        "27, 26, 27, 19",
        " 9,  8,  9,  1",
        " 5,  4,  8,  0",
        " 3,  0,  8,  0",
    })
    void theLongerRequestMovesItsEndFirst(int start, int end, int longerStart, int longerEnd) {
        CmeWindow longer = new CmeWindow(daysAgo(start), daysAgo(end)).widen(Interval.ONE_DAY, NOW);

        Duration minute = Duration.ofMinutes(1); // the span is eight days less one
        assertThat(longer.start()).isIn(daysAgo(longerStart), daysAgo(longerStart).plus(minute));
        assertThat(longer.end()).isIn(daysAgo(longerEnd), daysAgo(longerEnd).minus(minute));
        assertThat(Duration.between(longer.start(), longer.end())).isEqualTo(CmeWindow.SPAN);
    }

    @Test
    void anEndInTheFutureBecomesNow() {
        CmeWindow longer = new CmeWindow(daysAgo(1), NOW.plus(Duration.ofDays(2))).widen(Interval.ONE_DAY, NOW);

        assertThat(longer.end()).as("Yahoo refuses more than eight days at 1m, counted to the end sent").isEqualTo(NOW);
        assertThat(Duration.between(longer.start(), NOW)).isEqualTo(CmeWindow.SPAN);
    }

    private static Instant daysAgo(int days) {
        return NOW.minus(Duration.ofDays(days));
    }
}
