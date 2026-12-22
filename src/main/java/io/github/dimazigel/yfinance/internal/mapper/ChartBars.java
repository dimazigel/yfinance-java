package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.market.HistoryMetadata;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.IsoFields;

/**
 * Rules about chart bars shared by {@link ChartMapper} (filling the last bar's missing close) and the
 * history service (folding Yahoo's live row into the bar it belongs to).
 */
public final class ChartBars {

    private ChartBars() {}

    /**
     * Whether {@code at} falls in the {@code interval} bar stamped {@code bar}, in the exchange
     * {@code zone}, never before it: 1d and 5d the same exchange-local date (Yahoo's 5d bars each hold
     * one session), 1wk the same ISO week-based year and week (a bar delayed to Tuesday by a holiday
     * does not reach the next Monday, as a seven-day window would), 1mo the same month, 3mo the three
     * months from the bar's own month (Yahoo aligns quarters to the window, not to the calendar).
     * Intraday intervals are never matched.
     */
    public static boolean inPeriod(Interval interval, Instant bar, Instant at, ZoneId zone) {
        if (at.isBefore(bar)) {
            return false;
        }
        ZonedDateTime start = bar.atZone(zone);
        ZonedDateTime when = at.atZone(zone);
        return switch (interval) {
            case ONE_DAY, FIVE_DAYS -> LocalDate.from(start).equals(LocalDate.from(when));
            case ONE_WEEK -> start.get(IsoFields.WEEK_BASED_YEAR) == when.get(IsoFields.WEEK_BASED_YEAR)
                    && start.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) == when.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            case ONE_MONTH -> YearMonth.from(start).equals(YearMonth.from(when));
            case THREE_MONTHS -> YearMonth.from(when).isBefore(YearMonth.from(start).plusMonths(3));
            default -> false;
        };
    }

    /**
     * When the session of {@code at}'s exchange-local date opens. Yahoo gives the open of the current session
     * only, which may be another day's, so its time of day is taken on {@code at}'s date.
     */
    public static Instant sessionOpen(Instant at, HistoryMetadata metadata) {
        ZoneId zone = metadata.timezone();
        return ZonedDateTime.of(at.atZone(zone).toLocalDate(),
                metadata.currentTradingPeriod().regular().start().atZone(zone).toLocalTime(), zone).toInstant();
    }

    /**
     * Compares two prices at the precision of Yahoo's bar columns, which are 32-bit floats written
     * out as doubles ({@code 81.05000305175781} for the {@code 81.05} that {@code meta} reports): two
     * prices that round to the same {@code float} are equal. Two bar values compare exactly as before,
     * since each is already a {@code float}'s rendering.
     */
    public static int comparePrices(BigDecimal a, BigDecimal b) {
        return Float.compare(a.floatValue(), b.floatValue());
    }
}
