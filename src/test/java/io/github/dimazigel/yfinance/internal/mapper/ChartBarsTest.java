package io.github.dimazigel.yfinance.internal.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimazigel.yfinance.enums.Interval;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ChartBarsTest {

    @ParameterizedTest
    @CsvSource({
            // 1d and 5d: the same exchange-local date, not before the bar
            "1d, 2026-12-07T09:30, 2026-12-07T16:00, true",
            "1d, 2026-12-07T09:30, 2026-12-08T09:35, false",
            "1d, 2026-12-07T09:30, 2026-12-07T09:00, false",
            "5d, 2026-12-07T09:30, 2026-12-07T16:00, true",
            "5d, 2026-12-07T09:30, 2026-12-09T16:00, false",
            // 1wk: the same ISO week-based year and week in the exchange zone, the row not before the bar
            "1wk, 2024-01-02T00:00, 2024-01-05T13:00, true",
            "1wk, 2024-01-02T00:00, 2024-01-08T09:30, false",
            "1wk, 2024-12-30T00:00, 2025-01-02T13:00, true",     // ISO week 2025-W01 spans the new year
            "1wk, 2024-12-23T00:00, 2024-12-30T10:00, false",
            "1wk, 2024-01-08T00:00, 2024-01-07T13:00, false",    // a row before the bar is not inside it
            "1mo, 2026-12-01T00:00, 2026-12-31T15:00, true",
            "1mo, 2026-11-01T00:00, 2026-12-01T09:30, false",
            // 3mo: the three months from the bar's own month, whichever alignment Yahoo chose
            "3mo, 2026-11-01T00:00, 2027-01-29T13:00, true",
            "3mo, 2026-11-01T00:00, 2027-02-01T09:30, false",
            "3mo, 2026-09-01T00:00, 2026-11-27T13:00, true",
            "3mo, 2026-09-01T00:00, 2026-12-01T09:30, false",
            "3mo, 2026-03-01T00:00, 2026-02-27T13:00, false",
            // intraday: never a period to fill or fold into
            "1h, 2026-12-07T09:30, 2026-12-07T09:45, false",
            "15m, 2026-12-07T09:30, 2026-12-07T09:35, false"})
    void aTimeIsInsideTheBarWhenItFallsInTheBarsPeriod(String wire, String bar, String at, boolean inside) {
        ZoneId zone = ZoneId.of("America/New_York");

        assertThat(ChartBars.inPeriod(Interval.fromWire(wire),
                LocalDateTime.parse(bar).atZone(zone).toInstant(),
                LocalDateTime.parse(at).atZone(zone).toInstant(), zone)).isEqualTo(inside);
    }

    /** A Tokyo week bar starts on Sunday in New York, in the ISO week before: the exchange zone decides. */
    @Test
    void theExchangeZoneDecidesTheWeek() {
        Instant bar = Instant.parse("2024-01-07T15:00:00Z");   // Mon 01-08 00:00 in Tokyo, Sun 01-07 10:00 in New York
        Instant row = Instant.parse("2024-01-12T06:00:00Z");   // Fri 01-12 15:00 in Tokyo, Fri 01-12 01:00 in New York

        assertThat(ChartBars.inPeriod(Interval.ONE_WEEK, bar, row, ZoneId.of("Asia/Tokyo"))).isTrue();
        assertThat(ChartBars.inPeriod(Interval.ONE_WEEK, bar, row, ZoneId.of("America/New_York"))).isFalse();
    }

    /** A Paris daily bar stamped 09:00 local is 08:00Z; the 17:38 close the same day is inside it, in Paris. */
    @Test
    void theExchangeZoneDecidesTheDay() {
        Instant bar = Instant.parse("2026-12-07T08:00:00Z");
        Instant close = Instant.parse("2026-12-07T16:38:58Z");

        assertThat(ChartBars.inPeriod(Interval.ONE_DAY, bar, close, ZoneId.of("Europe/Paris"))).isTrue();
        assertThat(ChartBars.inPeriod(Interval.ONE_DAY, bar, close, ZoneId.of("Pacific/Kiritimati"))).isFalse();
    }

    /** TTE.PA's bar low 81.05000305175781 is the float 81.05, the price {@code meta} reports. */
    @Test
    void pricesCompareAtTheBarsFloatPrecision() {
        assertThat(ChartBars.comparePrices(new BigDecimal("81.05"), new BigDecimal("81.05000305175781"))).isZero();
        assertThat(ChartBars.comparePrices(new BigDecimal("81.04"), new BigDecimal("81.05000305175781"))).isNegative();
        assertThat(ChartBars.comparePrices(new BigDecimal("81.85"), new BigDecimal("81.8499984741211"))).isZero();
        assertThat(ChartBars.comparePrices(new BigDecimal("81.86"), new BigDecimal("81.8499984741211"))).isPositive();
    }
}
