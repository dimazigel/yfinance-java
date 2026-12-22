package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.internal.mapper.ChartBars;
import io.github.dimazigel.yfinance.market.HistoryMetadata;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds an answer to the {@code [start, end)} window its query asked for (yfinance#3091). Yahoo adds
 * rows outside it (seen live on 2026-12-22):
 *
 * <ul>
 *   <li>its live row, the latest session stamped at the last trade ({@code meta.regularMarketTime}): after
 *       an intraday window of the past (flat, without volume, at a price from hours or weeks after the
 *       window), after a 5d, 1wk, 1mo or 3mo window, and as the only row of a daily or coarser window that
 *       starts after the latest session;
 *   <li>the 1d, 5d, 1wk or 1mo bar stamped exactly at the end;
 *   <li>the 1d or 5d bar of the day the start falls on, also when that day's session was over by then;
 *   <li>the dividends of the day after the last bar; splits and capital gains are cut the same way, though
 *       none was seen.
 * </ul>
 *
 * <p>Only an explicit bound cuts: a {@code range} (with {@code MAX}, which goes out as a period) has none,
 * and an open-ended window has no end, since "now" is this machine's clock and Yahoo's may be ahead of it.
 * Bars are taken by when they begin, so the last one can hold trades after the end, as Yahoo's own do.
 */
final class HistoryWindow {

    private static final Logger LOG = LoggerFactory.getLogger(HistoryWindow.class);

    /** The intervals at which Yahoo stamps the live row at the last trade although it holds a whole session. */
    private static final Set<Interval> DAILY_AND_COARSER = EnumSet.range(Interval.ONE_DAY, Interval.THREE_MONTHS);

    /** The intervals whose bars each hold one session. */
    private static final Set<Interval> SINGLE_SESSION = EnumSet.of(Interval.ONE_DAY, Interval.FIVE_DAYS);

    /**
     * The least a session is taken to last: London's eight and a half hours, longer than New York's, Tokyo's
     * or Hong Kong's. Yahoo gives the hours of the current session only, and on a half day those are too
     * short for the others: a full day partly in the window would be dropped.
     */
    private static final Duration FULL_SESSION = Duration.ofMinutes(510);

    /**
     * Added to every session's end: Yahoo writes a round-the-clock session's as 23:59, a minute early, and
     * for the others a bar kept a minute longer does no harm.
     */
    private static final Duration LAST_MINUTE = Duration.ofMinutes(1);

    private HistoryWindow() {}

    /**
     * {@code history}, fetched at {@code interval}, without the bars and events outside {@code query}'s
     * window. Call it before the live row is folded into the bar before it, or a row after the end becomes
     * part of a bar inside the window.
     */
    static PriceHistory clip(PriceHistory history, HistoryQuery query, Interval interval) {
        if (!query.hasPeriod()) {
            return history;
        }
        Instant start = query.start().orElseThrow();
        Instant end = query.end().orElse(Instant.MAX);
        HistoryMetadata meta = history.metadata();
        var clipped = new PriceHistory(
                meta,
                history.bars().stream()
                        .filter(bar -> begin(bar, interval, meta).isBefore(end)
                                && !overBefore(start, bar, interval, meta))
                        .toList(),
                before(end, history.dividends(), d -> d.date()),
                before(end, history.splits(), s -> s.date()),
                before(end, history.capitalGains(), c -> c.date()));
        int bars = history.bars().size() - clipped.bars().size();
        int events = events(history) - events(clipped);
        if (bars > 0 || events > 0) {
            LOG.atDebug().addKeyValue("bars", bars).addKeyValue("events", events)
                    .log("Dropped {} {} bar(s) and {} event(s) outside the window from {} to {}", bars,
                            interval.wireValue(), events, start, query.end().map(Instant::toString).orElse("now"));
        }
        return clipped;
    }

    /**
     * When {@code bar} begins. At 1d and coarser that is a session's open, which is not every timestamp:
     * the live row is stamped later, at the last trade, and a 1wk, 1mo or 3mo bar earlier, at midnight of
     * its first day. In Tokyo or Paris that midnight falls before midnight UTC, so a window ending there
     * would gain a whole period none of whose sessions opened in it. A first day without a session (a month
     * that begins on a Sunday) is not known here and counts as if it had one.
     */
    private static Instant begin(PriceBar bar, Interval interval, HistoryMetadata meta) {
        Instant at = bar.timestamp();
        Instant open = ChartBars.sessionOpen(at, meta);
        if (isLiveRow(bar, interval, meta)) {
            return open.isBefore(at) ? open : at;
        }
        boolean stampedAtMidnight = DAILY_AND_COARSER.contains(interval) && !SINGLE_SESSION.contains(interval);
        return stampedAtMidnight && open.isAfter(at) ? open : at;
    }

    /**
     * Whether all that {@code bar} holds was over by {@code start}: a live row stamped before the start,
     * unless its session is still open (the last trade may be minutes old), and a 1d or 5d bar whose session
     * had ended. Any other bar stamped before the start reaches into the window (a week that began before
     * it) and stays; no intraday bar that ended before the start was seen.
     */
    private static boolean overBefore(Instant start, PriceBar bar, Interval interval, HistoryMetadata meta) {
        Instant at = bar.timestamp();
        if (!at.isBefore(start)) {
            return false;
        }
        HistoryMetadata.TradingPeriod session = meta.currentTradingPeriod().regular();
        Instant close = session.end().plus(LAST_MINUTE);
        if (isLiveRow(bar, interval, meta)) {
            return at.isBefore(session.start()) || !close.isAfter(start);
        }
        if (!SINGLE_SESSION.contains(interval)) {
            return false;
        }
        Duration length = Duration.between(session.start(), close);
        return !at.plus(length.compareTo(FULL_SESSION) > 0 ? length : FULL_SESSION).isAfter(start);
    }

    private static boolean isLiveRow(PriceBar bar, Interval interval, HistoryMetadata meta) {
        return DAILY_AND_COARSER.contains(interval) && bar.timestamp().equals(meta.regularMarketTime());
    }

    private static <T> List<T> before(Instant end, List<T> events, Function<T, Instant> date) {
        return events.stream().filter(event -> date.apply(event).isBefore(end)).toList();
    }

    private static int events(PriceHistory history) {
        return history.dividends().size() + history.splits().size() + history.capitalGains().size();
    }
}
