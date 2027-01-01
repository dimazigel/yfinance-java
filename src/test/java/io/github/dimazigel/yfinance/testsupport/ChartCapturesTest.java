package io.github.dimazigel.yfinance.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Percentage.withPercentage;

import io.github.dimazigel.yfinance.testsupport.Captures.Capture;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pins what the 2.0 plan builds on in the chart captures (C1-C15, spec D19), so a bad capture fails
 * here instead of two tasks later as an unrelated failure.
 */
class ChartCapturesTest {

    private static final List<String> COARSE = List.of("5d", "1wk", "1mo", "3mo");
    private static final List<String> CAP_INTERVALS = List.of("1m", "2m", "5m", "15m", "90m", "60m", "1h");

    /**
     * AAPL during the regular session of Monday 2026-12-07 (about 09:43 New York), for the live row of
     * yfinance#3013: 1mo/1d, 3mo/5d, 3mo/1wk, 6mo/1mo and 1y/3mo.
     */
    static final List<String> OPEN_SESSION =
            Stream.of("1d", "5d", "1wk", "1mo", "3mo").map(i -> "open-session-" + i).toList();

    /**
     * AAPL between two US sessions, on 2026-12-08 about 13 hours after the 12-07 close: 1mo/1d and
     * 6mo/1mo, the December bar not yet holding the completed 12-07 session the live row carries.
     */
    static final List<String> CLOSED_SESSION = List.of("closed-session-1d", "closed-session-1mo");

    /**
     * TotalEnergies (TTE.PA) and Vodafone (VOD.L) between two European sessions, on 2026-12-08 before
     * the Paris and London open: 1mo/1d and 3mo/1wk, the bar of the completed 12-07 session served without a close.
     */
    static final List<String> NO_CLOSE = Stream.of("tte", "vod")
            .flatMap(sym -> Stream.of("1d", "1wk").map(i -> "no-close-" + sym + "-" + i))
            .toList();

    /**
     * Fixed windows asked for on 2026-12-22 before the US open, each answered with a bar or an event
     * that is not in it (yfinance#3091); {@code HistoryWindowTest} names the windows.
     */
    static final List<String> WINDOW = Stream.of("past-15m", "after-close-1d", "after-close-1wk", "to-noon-1mo",
            "end-1d", "end-1wk", "utc-midnight-1mo", "event-1d").map(id -> "window-" + id).toList();

    /**
     * ES=F on 2027-01-01 (yfinance#3208): {@code range=5d} at 1d, without bars, and a period of eight days
     * less a minute at 1h, 1d and 1wk.
     */
    static final List<String> CME = List.of("cme-short-1d", "cme-wide-1h", "cme-wide-1d", "cme-wide-1wk");

    /**
     * Answers short of something, on 2027-01-01: infinite adjusted closes (SSNLF), only a name (MT.PA), no
     * currency (LUCYW), no first trade date (SIWA.F).
     */
    static final List<String> ODD = Stream.of("infinity", "stub", "no-currency", "no-first-trade").map(id -> "odd-" + id + "-1d").toList();

    /** C12's case id. */
    static final String C12 = "vfiax-5y-1d";

    /** Every chart case id: the brief's 35, the 5 open-session, the 2 closed-session, the 4 no-close, the 8 window, the 4 CME and the 4 odd ones. */
    static final List<String> CASE_IDS = Stream.of(
                    Stream.of("max-range-1d", "max-period-1d", C12, "aapl-5y-1d", "aapl-10y-1d"),
                    CAP_INTERVALS.stream().flatMap(i -> Stream.of("cap-" + i + "-at", "cap-" + i + "-over")),
                    Stream.of("unknown", "aapl-3mo-1m", "delisted-ride", "aapl-5d-30m", "aapl-5d-60m", "aapl-5d-1h",
                            "aapl-weekend-1d", "misroute"),
                    COARSE.stream().map(i -> "aapl-2y-" + i),
                    COARSE.stream().map(i -> "aapl-max-" + i),
                    OPEN_SESSION.stream(),
                    CLOSED_SESSION.stream(),
                    NO_CLOSE.stream(),
                    WINDOW.stream(),
                    CME.stream(),
                    ODD.stream())
            .flatMap(s -> s)
            .toList();

    /** The captures later tasks consume as bar data (ledger P1): C2, C3, C10, C12, C13, C14, every C4 at-cap. */
    private static final List<String> DATA_CASES = Stream.of(
                    Stream.of("max-period-1d", "aapl-5y-1d", "aapl-10y-1d", "aapl-5d-30m", "aapl-5d-60m", "aapl-5d-1h", C12),
                    COARSE.stream().map(i -> "aapl-2y-" + i),
                    COARSE.stream().map(i -> "aapl-max-" + i),
                    CAP_INTERVALS.stream().map(i -> "cap-" + i + "-at"),
                    CLOSED_SESSION.stream(),
                    NO_CLOSE.stream(),
                    WINDOW.stream())
            .flatMap(s -> s)
            .toList();

    @Test
    void everyCaseHasExactlyOneFile() {
        assertThat(CASE_IDS).hasSize(62).doesNotHaveDuplicates();
        CASE_IDS.forEach(id -> assertThat(Captures.chart(id).body()).as(id).isNotBlank());
        assertThat(Captures.options("options-unknown").body()).isNotBlank();
        assertThat(Captures.quoteSummary("qs-unknown").body()).isNotBlank();
    }

    /** The D2 stop rule: Yahoo serves coarse bars for MAX/1d and says so (any coarse label, ledger P4). */
    @Test
    void c1IsCoarseAndYahooSaysSo() {
        var c1 = Captures.chart("max-range-1d");
        assertThat(c1.status()).isEqualTo(200);
        assertThat(granularity(c1)).isIn(COARSE);
        assertThat(Captures.medianGapDays(c1.json())).isGreaterThan(4);
    }

    @Test
    void c2IsDailyFromANegativePeriod1WithDividendsAndSplits() {
        var c2 = Captures.chart("max-period-1d");
        assertThat(c2.status()).isEqualTo(200);
        assertThat(granularity(c2)).isEqualTo("1d");
        assertThat(Captures.medianGapDays(c2.json())).isLessThanOrEqualTo(4);
        assertThat(events(c2, "dividends")).isNotEmpty();
        assertThat(events(c2, "splits")).isNotEmpty();
    }

    /**
     * C12 carries dividends but no capitalGains event. None was observed on 2026-11-30 for VFIAX (5y,
     * 10y, max at 1d), FCNTX, DODGX, AGTHX (5y at 1d) or VWELX, FCNTX, AGTHX (10y at 1mo); that a
     * fund's gain distributions are folded into its dividends is inferred, not observed (AGTHX's
     * December amounts). The JSON round-trip test therefore builds its {@code CapitalGain} sample by
     * hand. A re-capture that brings the event back fails here, so the sample can come from it.
     */
    @Test
    void c12CarriesNoCapitalGainEvent() {
        var c12 = Captures.chart(C12);
        assertThat(events(c12, "dividends")).isNotEmpty();
        assertThat(c12.json().at("/chart/result/0/events/capitalGains").isMissingNode()).isTrue();
    }

    /** An empty 200, not an error envelope (which also lacks a timestamp; ledger P3). */
    @Test
    void c11IsAnEmptyWindow() {
        var c11 = Captures.chart("aapl-weekend-1d");
        assertThat(c11.status()).isEqualTo(200);
        assertThat(c11.json().at("/chart/result/0/meta").isObject()).isTrue();
        assertThat(c11.json().at("/chart/result/0/timestamp").isMissingNode()).isTrue();
    }

    /** The median bar gap needs two bars; an empty window (C11) or a single bar is an error, not 0. */
    @Test
    void medianGapDaysFailsOnFewerThanTwoBars() {
        var empty = Captures.chart("aapl-weekend-1d").json();
        var oneBar = JsonMapper.builder().build().readTree("{\"chart\":{\"result\":[{\"timestamp\":[1700000000]}]}}");
        assertThatThrownBy(() -> Captures.medianGapDays(empty))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("fewer than 2 bars");
        assertThatThrownBy(() -> Captures.medianGapDays(oneBar))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("fewer than 2 bars");
    }

    @Test
    void everyDataCaptureIsA200WithBarsAndAGranularity() {
        assertThat(DATA_CASES).hasSize(36);
        DATA_CASES.forEach(id -> {
            var capture = Captures.chart(id);
            assertThat(capture.status()).as(id).isEqualTo(200);
            assertThat(capture.json().at("/chart/result/0/timestamp").size()).as(id).isPositive();
            assertThat(granularity(capture)).as(id).isNotBlank();
        });
    }

    /**
     * After the Friday 2026-11-27 session closed, the 1wk/1mo/3mo answers end with a row stamped at
     * {@code regularMarketTime} inside the bar before it, and that bar already holds the session: its
     * volume is the daily volumes' sum through Friday and its close is the row's. HistoryService drops
     * the row (yfinance#3013). Not every post-close answer is like this: see
     * {@link #aCompletedSessionIsNotAlwaysInTheBarBeforeItYet()}.
     */
    @Test
    void aClosedSessionsLiveRowIsAlreadyInTheBarBeforeIt() {
        Bars daily = Bars.of(Captures.chart("aapl-10y-1d"));
        for (String id : List.of("aapl-2y-1wk", "aapl-2y-1mo", "aapl-2y-3mo", "aapl-max-1mo", "aapl-max-3mo")) {
            Bars coarse = Bars.of(Captures.chart(id));
            int bar = coarse.size() - 2;
            assertThat(coarse.timestamp(bar + 1)).as(id).isEqualTo(coarse.regularMarketTime());
            assertThat(coarse.volume(bar)).as(id)
                    .isEqualTo(daily.volumeBetween(coarse.timestamp(bar), coarse.regularMarketTime()));
            assertThat(coarse.close(bar)).as(id).isEqualTo(coarse.close(bar + 1));
        }
    }

    /**
     * While the session is open, the month and quarter bars stop at the last completed session: their
     * volume is 2026-12-01 to 12-04 and their close is Friday's, so HistoryService merges the live
     * row in. The 1wk answer has no live row on a Monday: the week bar starts that day.
     */
    @Test
    void anOpenSessionsLiveRowIsNotYetInTheBarBeforeIt() {
        Bars daily = Bars.of(Captures.chart("open-session-1d"));
        long today = daily.timestamp(daily.size() - 1);
        for (String id : List.of("open-session-1mo", "open-session-3mo")) {
            Bars coarse = Bars.of(Captures.chart(id));
            int bar = coarse.size() - 2;
            assertThat(coarse.timestamp(bar + 1)).as(id).isEqualTo(coarse.regularMarketTime());
            assertThat(coarse.regularMarketTime()).as(id).isBetween(coarse.regularStart(), coarse.regularEnd() - 1);
            assertThat(coarse.volume(bar)).as(id).isEqualTo(daily.volumeBetween(coarse.timestamp(bar), today - 1));
            assertThat(coarse.close(bar)).as(id).isEqualTo(daily.close(daily.size() - 2))
                    .isNotEqualTo(coarse.close(bar + 1));
        }
        Bars weekly = Bars.of(Captures.chart("open-session-1wk"));
        assertThat(weekly.timestamp(weekly.size() - 1)).isLessThan(weekly.regularMarketTime());
    }

    /**
     * Yahoo rolls a completed session into the coarse bar with a lag: on 2026-12-08, between two
     * sessions, the December 1mo bar still ended at Friday 12-04 (its close is the daily 12-04 close,
     * its volume within 0.1 % of the 1-4 December daily sum, Yahoo having revised the dailies since),
     * while the live row carried Monday's completed session at another close. HistoryService merges the
     * row in. The row's close is the daily 12-07 close; its volume is not (29,904,146 against
     * 29,988,900), so only the close can be compared.
     */
    @Test
    void aCompletedSessionIsNotAlwaysInTheBarBeforeItYet() {
        Bars daily = Bars.of(Captures.chart("closed-session-1d"));
        Bars monthly = Bars.of(Captures.chart("closed-session-1mo"));
        int bar = monthly.size() - 2;
        long monday = daily.timestamp(daily.size() - 1);
        assertThat(monthly.timestamp(bar + 1)).isEqualTo(monthly.regularMarketTime());
        assertThat(monthly.regularMarketTime()).isGreaterThan(monday).isLessThan(monthly.regularStart());
        assertThat(monthly.close(bar)).isEqualTo(daily.close(daily.size() - 2))
                .isNotEqualTo(monthly.close(bar + 1));
        assertThat(monthly.close(bar + 1)).isEqualTo(daily.close(daily.size() - 1));
        long throughFriday = daily.volumeBetween(monthly.timestamp(bar), monday - 1);
        assertThat((double) monthly.volume(bar)).isCloseTo((double) throughFriday, withPercentage(0.1));
    }

    /**
     * Between two European sessions Yahoo serves the bar of the completed session with open, high, low
     * and volume but no close or adjclose, and {@code meta} describes that session: its time falls in
     * the bar's day or ISO week in the exchange zone, its day high, low and volume are the bar's (the
     * high and low at the bars' float precision), and its price lies between them. ChartMapper takes that
     * price as the bar's close. TTE.PA's 1wk answer also ends with the live row at {@code
     * regularMarketTime}: the same open, high, low and volume, with the price as its close.
     */
    @Test
    void theLastSessionsBarLacksOnlyItsCloseAndMetaDescribesIt() {
        for (String id : NO_CLOSE) {
            JsonNode result = Captures.chart(id).json().at("/chart/result/0");
            JsonNode meta = result.get("meta");
            JsonNode quote = result.at("/indicators/quote/0");
            int size = result.get("timestamp").size();
            boolean liveRow = id.equals("no-close-tte-1wk");
            int bar = liveRow ? size - 2 : size - 1;
            assertThat(quote.get("close").get(bar).isNull()).as(id).isTrue();
            assertThat(result.at("/indicators/adjclose/0/adjclose").get(bar).isNull()).as(id).isTrue();
            for (String column : List.of("open", "high", "low", "volume")) {
                assertThat(quote.get(column).get(bar).isNumber()).as(id + " " + column).isTrue();
            }
            for (int i = 0; i < size; i++) {
                assertThat(quote.get("close").get(i).isNull()).as(id + " close %d", i).isEqualTo(i == bar);
            }

            ZoneId zone = ZoneId.of(meta.get("exchangeTimezoneName").asString());
            ZonedDateTime start = Instant.ofEpochSecond(result.get("timestamp").get(bar).asLong()).atZone(zone);
            ZonedDateTime at = Instant.ofEpochSecond(meta.get("regularMarketTime").asLong()).atZone(zone);
            assertThat(at).as(id).isAfter(start);
            if (granularity(Captures.chart(id)).equals("1d")) {
                assertThat(at.toLocalDate()).as(id).isEqualTo(start.toLocalDate());
            } else {
                assertThat(at.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)).as(id)
                        .isEqualTo(start.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
                assertThat(at.get(IsoFields.WEEK_BASED_YEAR)).as(id).isEqualTo(start.get(IsoFields.WEEK_BASED_YEAR));
            }

            float high = quote.get("high").get(bar).floatValue();
            float low = quote.get("low").get(bar).floatValue();
            float price = meta.get("regularMarketPrice").floatValue();
            assertThat(meta.get("regularMarketDayHigh").floatValue()).as(id).isEqualTo(high);
            assertThat(meta.get("regularMarketDayLow").floatValue()).as(id).isEqualTo(low);
            assertThat(quote.get("volume").get(bar).asLong()).as(id).isEqualTo(meta.get("regularMarketVolume").asLong());
            assertThat(price).as(id).isBetween(low, high);

            if (liveRow) {
                assertThat(result.get("timestamp").get(size - 1).asLong()).isEqualTo(meta.get("regularMarketTime").asLong());
                assertThat(quote.get("close").get(size - 1).floatValue()).isEqualTo(price);
                for (String column : List.of("open", "high", "low", "volume")) {
                    assertThat(quote.get(column).get(size - 1).doubleValue()).as(column)
                            .isEqualTo(quote.get(column).get(bar).doubleValue());
                }
            }
        }
    }

    /**
     * Every 5d bar is one session: its volume is the daily bar's at the same timestamp, so the live row is
     * no duplicate, except after a bar Yahoo served without a close, which {@code ChartMapper} handles.
     */
    @Test
    void everyFiveDayBarIsOneSession() {
        Bars daily = Bars.of(Captures.chart("aapl-10y-1d"));
        Bars fiveDay = Bars.of(Captures.chart("aapl-2y-5d"));
        for (int i = 0; i < fiveDay.size() - 1; i++) {
            assertThat(fiveDay.volume(i)).as("5d bar %d", fiveDay.timestamp(i))
                    .isEqualTo(daily.volumeBetween(fiveDay.timestamp(i), fiveDay.timestamp(i)));
        }
    }

    /** A chart answer's bar columns. */
    private record Bars(JsonNode result) {

        static Bars of(Capture capture) {
            return new Bars(capture.json().at("/chart/result/0"));
        }

        int size() {
            return result.get("timestamp").size();
        }

        long timestamp(int i) {
            return result.get("timestamp").get(i).asLong();
        }

        long volume(int i) {
            return result.at("/indicators/quote/0/volume").get(i).asLong();
        }

        double close(int i) {
            return result.at("/indicators/quote/0/close").get(i).asDouble();
        }

        long regularMarketTime() {
            return result.at("/meta/regularMarketTime").asLong();
        }

        long regularStart() {
            return result.at("/meta/currentTradingPeriod/regular/start").asLong();
        }

        long regularEnd() {
            return result.at("/meta/currentTradingPeriod/regular/end").asLong();
        }

        /** The summed volume of the bars stamped from {@code from} to {@code to}, both included. */
        long volumeBetween(long from, long to) {
            long sum = 0;
            for (int i = 0; i < size(); i++) {
                if (timestamp(i) >= from && timestamp(i) <= to) {
                    sum += volume(i);
                }
            }
            return sum;
        }
    }

    private static String granularity(Capture capture) {
        return capture.json().at("/chart/result/0/meta/dataGranularity").asString("");
    }

    private static List<String> events(Capture capture, String kind) {
        return List.copyOf(capture.json().at("/chart/result/0/events/" + kind).propertyNames());
    }

}
