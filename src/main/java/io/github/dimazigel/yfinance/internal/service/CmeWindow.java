package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.internal.mapper.ChartBars;
import io.github.dimazigel.yfinance.market.HistoryMetadata;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/**
 * A short window of a CME Group future, asked for again as a longer one (yfinance#3208). Since 2026-12-31
 * Yahoo answers these symbols (CME, CBOT, NYMEX, COMEX) with metadata and no bars when the request spans
 * seven days or less, at every interval and however old the window; from 7.01 days on it answers in full.
 * {@link #start} is where the window the query means begins, {@link #widen} the longer request, and
 * {@link #trim} what of its answer belongs to the window.
 *
 * @param start the wanted window's start, inclusive
 * @param end its end, now for an open one; a range's sessions are all before its end
 */
record CmeWindow(Instant start, Instant end) {

    /** What the longer request spans: the most Yahoo serves at 1m (eight days), less a minute. */
    static final Duration SPAN = Duration.ofDays(8).minusMinutes(1);

    /**
     * The window {@code query} means, sent at {@code now}; empty when it is long enough up to now that
     * widening would change nothing. A range's start is the one Yahoo uses for other futures (KC=F): the first day of the
     * range, at midnight in the exchange's zone, counted back from the current session's day.
     */
    static Optional<CmeWindow> of(HistoryQuery query, HistoryMetadata meta, Instant now) {
        Range range = query.range().orElse(null);
        Instant start = range == null ? query.start().orElseThrow() : start(range, meta).orElse(null);
        if (start == null) {
            return Optional.empty();
        }
        if (range == Range.ONE_DAY || range == Range.FIVE_DAYS) {
            // Short whatever the clock says: on the weekend after a holiday 5d can begin nine days ago.
            Instant reach = start.plus(SPAN);
            return Optional.of(new CmeWindow(start, reach.isBefore(now) ? reach : now));
        }
        Instant end = query.end().orElse(now);
        Instant counted = end.isAfter(now) ? now : end;
        return Duration.between(start, counted).compareTo(SPAN) >= 0
                ? Optional.empty()
                : Optional.of(new CmeWindow(start, end));
    }

    /** Empty for a range that is always longer than {@link #SPAN}. */
    private static Optional<Instant> start(Range range, HistoryMetadata meta) {
        LocalDate session = LocalDate.ofInstant(meta.currentTradingPeriod().regular().start(), meta.timezone());
        LocalDate first = switch (range) {
            case ONE_DAY -> session;
            case FIVE_DAYS -> weekdaysBack(session, 4);
            case YEAR_TO_DATE -> session.withDayOfYear(1);
            default -> null;
        };
        return Optional.ofNullable(first).map(day -> day.atStartOfDay(meta.timezone()).toInstant());
    }

    private static LocalDate weekdaysBack(LocalDate day, int count) {
        LocalDate date = day;
        for (int left = count; left > 0;) {
            date = date.minusDays(1);
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                left--;
            }
        }
        return date;
    }

    /**
     * The request to send instead, {@link #SPAN} long: the end moves later as far as {@code now}, since Yahoo
     * does not count a span beyond it, and the start moves back by what is still missing. In that order,
     * because Yahoo serves intraday bars back to a limit that an earlier start might cross. An end in the
     * future becomes now, or the request would be longer than Yahoo allows at 1m.
     */
    CmeWindow widen(Instant now) {
        Instant latest = start.plus(SPAN).isBefore(now) ? start.plus(SPAN) : now;
        Instant from = latest.minus(SPAN);
        Instant until = end.isAfter(now) ? now : end;
        return new CmeWindow(from.isBefore(start) ? from : start, latest.isAfter(until) ? latest : until);
    }

    /**
     * {@code history}, the longer request's answer, without the bars before the window: as
     * {@link HistoryWindow} cuts a window Yahoo answered directly, and the bars only the longer request
     * brought, those whose period ended before the start.
     */
    PriceHistory trim(PriceHistory history, HistoryQuery query, Interval interval) {
        // Yahoo counts quarters from the request's first month, which may be one before the window.
        Interval period = interval == Interval.THREE_MONTHS ? Interval.ONE_MONTH : interval;
        var bars = history.bars().stream()
                .filter(bar -> !bar.timestamp().isBefore(start)
                        || ChartBars.inPeriod(period, bar.timestamp(), start, history.zoneId()))
                .toList();
        var builder = HistoryQuery.of(query.interval());
        HistoryQuery window = (query.end().isPresent() ? builder.period(start, end) : builder.period(start)).build();
        return HistoryWindow.clip(new PriceHistory(history.metadata(), bars, history.dividends(), history.splits(),
                history.capitalGains()), window, interval);
    }

    /**
     * The 1wk bars of the 1d {@code days}, each stamped at its Monday's midnight and holding only the days of
     * the window, as Yahoo's are.
     */
    static List<PriceBar> weeks(List<PriceBar> days, ZoneId zone) {
        var weeks = new TreeMap<Instant, List<PriceBar>>();
        for (PriceBar day : days) {
            LocalDate monday = LocalDate.ofInstant(day.timestamp(), zone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            weeks.computeIfAbsent(monday.atStartOfDay(zone).toInstant(), k -> new ArrayList<>()).add(day);
        }
        return weeks.entrySet().stream().map(week -> week(week.getKey(), week.getValue())).toList();
    }

    private static PriceBar week(Instant monday, List<PriceBar> days) {
        PriceBar last = days.getLast();
        boolean volumes = days.stream().allMatch(day -> day.volume().isPresent());
        return new PriceBar(monday, days.getFirst().open(),
                days.stream().map(PriceBar::high).reduce(BigDecimal::max).orElseThrow(),
                days.stream().map(PriceBar::low).reduce(BigDecimal::min).orElseThrow(),
                last.close(), last.adjClose(),
                volumes ? Optional.of(days.stream().mapToLong(day -> day.volume().orElseThrow()).sum()) : Optional.empty());
    }
}
