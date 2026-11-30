package io.github.dimazigel.yfinance.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.testsupport.Captures.Capture;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pins what the 2.0 plan builds on in the chart captures (C1-C15, spec D19), so a bad capture fails
 * here instead of two tasks later as an unrelated failure.
 */
class ChartCapturesTest {

    private static final List<String> COARSE = List.of("5d", "1wk", "1mo", "3mo");
    private static final List<String> CAP_INTERVALS = List.of("1m", "2m", "5m", "15m", "90m", "60m", "1h");

    /** C12's case id. */
    static final String C12 = "vfiax-5y-1d";

    /** Every chart case id of the brief: 35 in all. */
    static final List<String> CASE_IDS = Stream.of(
                    Stream.of("max-range-1d", "max-period-1d", C12, "aapl-5y-1d", "aapl-10y-1d"),
                    CAP_INTERVALS.stream().flatMap(i -> Stream.of("cap-" + i + "-at", "cap-" + i + "-over")),
                    Stream.of("unknown", "aapl-3mo-1m", "delisted-ride", "aapl-5d-30m", "aapl-5d-60m", "aapl-5d-1h",
                            "aapl-weekend-1d", "misroute"),
                    COARSE.stream().map(i -> "aapl-2y-" + i),
                    COARSE.stream().map(i -> "aapl-max-" + i))
            .flatMap(s -> s)
            .toList();

    /** The captures later tasks consume as bar data (ledger P1): C2, C3, C10, C12, C13, C14, every C4 at-cap. */
    private static final List<String> DATA_CASES = Stream.of(
                    Stream.of("max-period-1d", "aapl-5y-1d", "aapl-10y-1d", "aapl-5d-30m", "aapl-5d-60m", "aapl-5d-1h", C12),
                    COARSE.stream().map(i -> "aapl-2y-" + i),
                    COARSE.stream().map(i -> "aapl-max-" + i),
                    CAP_INTERVALS.stream().map(i -> "cap-" + i + "-at"))
            .flatMap(s -> s)
            .toList();

    @Test
    void everyCaseHasExactlyOneFile() {
        assertThat(CASE_IDS).hasSize(35).doesNotHaveDuplicates();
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
        assertThat(DATA_CASES).hasSize(22);
        DATA_CASES.forEach(id -> {
            var capture = Captures.chart(id);
            assertThat(capture.status()).as(id).isEqualTo(200);
            assertThat(capture.json().at("/chart/result/0/timestamp").size()).as(id).isPositive();
            assertThat(granularity(capture)).as(id).isNotBlank();
        });
    }

    private static String granularity(Capture capture) {
        return capture.json().at("/chart/result/0/meta/dataGranularity").asString("");
    }

    private static List<String> events(Capture capture, String kind) {
        return List.copyOf(capture.json().at("/chart/result/0/events/" + kind).propertyNames());
    }

}
