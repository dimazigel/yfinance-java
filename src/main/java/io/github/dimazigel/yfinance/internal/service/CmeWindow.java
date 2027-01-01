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
 * @param end its end as sent, now for a range or an open end
 */
record CmeWindow(Instant start, Instant end) {

    /** What the longer request spans: the most Yahoo serves at 1m (eight days), less a minute. */
    static final Duration SPAN = Duration.ofDays(8).minusMinutes(1);

    /** How much more than {@link #SPAN} ago a 5d range can begin: the days around a holiday without a session. */
    private static final Duration LONG_WEEKEND = Duration.ofDays(4);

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
            // Short for Yahoo although on the weekend after a holiday 5d can begin nine days ago. Much older
            // is a contract that no longer trades, and its bars may be past what Yahoo serves.
            return start.isBefore(now.minus(SPAN).minus(LONG_WEEKEND))
                    ? Optional.empty()
                    : Optional.of(new CmeWindow(start, now));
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
     * The request to send instead, at least {@link #SPAN} long: the end moves later as far as {@code now}, since Yahoo
     * does not count a span beyond it, and the start moves back by what is still missing. In that order,
     * because Yahoo serves intraday bars back to a limit that an earlier start might cross. An end in the
     * future becomes now, or the request would be longer than Yahoo allows at 1m.
     */
    CmeWindow widen(Interval interval, Instant now) {
        Instant until = end.isAfter(now) ? now : end;
        Instant latest = start.plus(SPAN).isBefore(now) ? start.plus(SPAN) : now;
        Instant to = latest.isAfter(until) ? latest : until;
        Instant from = to.minus(SPAN);
        // Only a 5d range reaches further back than SPAN; 1m then has to leave out its first hours.
        return new CmeWindow(from.isAfter(start) && interval != Interval.ONE_MINUTE ? start : from, to);
    }

    /**
     * {@code history}, the longer request's answer, without the bars before the window: as
     * {@link HistoryWindow} cuts a window Yahoo answered directly, and the bars only the longer request
     * brought, those whose period ended before the start.
     */
    PriceHistory trim(PriceHistory history, HistoryQuery query, Interval interval) {
        var bars = history.bars().stream()
                .filter(bar -> !bar.timestamp().isBefore(start)
                        || ChartBars.inPeriod(interval, bar.timestamp(), start, history.zoneId()))
                .toList();
        var builder = HistoryQuery.of(query.interval());
        HistoryQuery window = (query.end().isPresent() ? builder.period(start, end) : builder.period(start)).build();
        return HistoryWindow.clip(new PriceHistory(history.metadata(), bars, history.dividends(), history.splits(),
                history.capitalGains()), window, interval);
    }

    /**
     * The 1wk, 1mo or 3mo bars of the window's 1d {@code days}, holding those days only. Stamped as Yahoo's
     * are: at midnight of the week's Monday or the month's first day, a quarter at that of the window's first
     * month.
     */
    static List<PriceBar> coarse(List<PriceBar> days, Interval interval, ZoneId zone) {
        var groups = new TreeMap<LocalDate, List<PriceBar>>();
        for (PriceBar day : days) {
            LocalDate date = LocalDate.ofInstant(day.timestamp(), zone);
            LocalDate first = switch (interval) {
                case ONE_WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                case ONE_MONTH -> date.withDayOfMonth(1);
                case THREE_MONTHS -> LocalDate.ofInstant(days.getFirst().timestamp(), zone).withDayOfMonth(1);
                default -> throw new IllegalArgumentException("Not built from days: " + interval);
            };
            groups.computeIfAbsent(first, k -> new ArrayList<>()).add(day);
        }
        return groups.entrySet().stream()
                .map(group -> bar(group.getKey().atStartOfDay(zone).toInstant(), group.getValue()))
                .toList();
    }

    private static PriceBar bar(Instant timestamp, List<PriceBar> days) {
        PriceBar last = days.getLast();
        boolean volumes = days.stream().allMatch(day -> day.volume().isPresent());
        return new PriceBar(timestamp, days.getFirst().open(),
                days.stream().map(PriceBar::high).reduce(BigDecimal::max).orElseThrow(),
                days.stream().map(PriceBar::low).reduce(BigDecimal::min).orElseThrow(),
                last.close(), last.adjClose(),
                volumes ? Optional.of(days.stream().mapToLong(day -> day.volume().orElseThrow()).sum()) : Optional.empty());
    }
}
