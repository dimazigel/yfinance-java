package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.EventType;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.exception.YFGranularityMismatchException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.ChartApi;
import io.github.dimazigel.yfinance.internal.dto.YahooErrorCodes;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse;
import io.github.dimazigel.yfinance.internal.mapper.ChartBars;
import io.github.dimazigel.yfinance.internal.mapper.ChartMapper;
import io.github.dimazigel.yfinance.internal.mapper.NotFound;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.market.HistoryMetadata;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceBarResampler;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Retrieves and maps price history from the chart endpoint.
 *
 * <p>30m bars are fetched as 15m and resampled, because Yahoo has returned 60m bars for 30m
 * requests (the same workaround Python yfinance applies). The 30-minute boundaries are counted from
 * each day's regular session open ({@code meta.tradingPeriods}), so a market that opens at 09:15 gets
 * bars at 09:15 and 09:45, and bars at or after that day's close are counted from the close, so Yahoo's
 * closing row is not folded into the last bar. When the window has a start (an explicit
 * period, or {@link Range#MAX}'s lookback) that is not on a 30-minute boundary, the 30m bars stamped
 * before it are dropped, so the first 30m bar is whole and none is stamped
 * before the start. A non-empty answer whose
 * {@code meta.dataGranularity} names another interval than the one fetched throws
 * {@link YFGranularityMismatchException}; {@code 60m} and {@code 1h} count as one, and an absent or
 * unknown granularity passes. The rows and events Yahoo adds outside an explicit {@code [start, end)}
 * period are then dropped (see {@link HistoryWindow}). A short window of a CME future, which Yahoo answers
 * without bars, is asked for again as a longer one and cut back (see {@link CmeWindow}). A 1wk, 1mo or 3mo answer that ends with Yahoo's separate live row
 * inside the last bar's period loses that row: dropped when the bar's close is the row's (the bar
 * taken to hold its session), merged into the bar otherwise (see {@code withoutLiveRow}). The bar of
 * the latest completed session that Yahoo serves without a close reaches this point with
 * {@code meta.regularMarketPrice} as its close. At 1d and 5d {@code ChartMapper} has already dropped
 * the live row after it, on the bar's exchange date and so the bar's session; at 1wk, 1mo and 3mo the
 * row reaches the fold above like any other.
 */
public final class HistoryService {

    /** {@code period1} for {@link Range#MAX} at 1d and coarser: 1900-01-01T00:00:00Z. */
    static final Instant EARLIEST = Instant.ofEpochSecond(-2_208_988_800L);

    /**
     * How far back {@link Range#MAX} reaches for each intraday interval, by the interval fetched.
     * Yahoo serves intraday bars only for the last N days, measured by its own clock, which runs
     * later than ours; the 60 d and 730 d limits therefore lose a day. C4 confirmed each cap.
     * {@code 1m} is limited by the length of the request instead, eight days, and asks for a minute less,
     * the span CME futures need to get bars at all ({@link CmeWindow}). C4 recorded {@code 1m} at seven days; the live MAX tests cover this length.
     * {@code 30m} carries the 15m cap because it is fetched as 15m.
     */
    static final Map<Interval, Duration> MAX_LOOKBACK = maxLookback();

    private static final Logger LOG = LoggerFactory.getLogger(HistoryService.class);

    /** The length of a 30m bar, which the 30m path builds from 15m bars. */
    private static final Duration THIRTY_MINUTES = Duration.ofMinutes(30);

    private static final long FIFTEEN_MINUTES = Duration.ofMinutes(15).toSeconds();

    /** Yahoo's two labels for one-hour bars. */
    private static final Set<Interval> HOURLY = EnumSet.of(Interval.SIXTY_MINUTES, Interval.ONE_HOUR);

    /** The intervals whose answer can end with a live row inside the bar before it; see {@link #withoutLiveRow}. */
    private static final Set<Interval> LIVE_ROW_INTERVALS =
            EnumSet.of(Interval.ONE_WEEK, Interval.ONE_MONTH, Interval.THREE_MONTHS);

    private final ChartApi api;
    private final Clock clock;

    public HistoryService(ChartApi api) {
        this(api, Clock.systemUTC());
    }

    public HistoryService(ChartApi api, Clock clock) {
        this.api = Objects.requireNonNull(api, "api");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public PriceHistory getHistory(Symbol symbol, HistoryQuery query) {
        try (var ignored = LogContext.scope("history", symbol)) {
            if (query.interval() != Interval.THIRTY_MINUTES) {
                return fetch(symbol, query, query.interval(), window(query, query.interval())).history();
            }
            Window window = window(query, Interval.FIFTEEN_MINUTES);
            Fetched fetched = fetch(symbol, query, Interval.FIFTEEN_MINUTES, window);
            PriceHistory fine = fetched.history();
            List<PriceBar> bars = thirtyMinuteBars(fine.bars(),
                    fine.metadata().currentTradingPeriod().regular(), fetched.sessions(), fine.zoneId());
            if (window.start() != null) {
                bars = fromStart(bars, window.start());
            }
            return new PriceHistory(
                    thirtyMinuteMetadata(fine.metadata()),
                    bars,
                    fine.dividends(),
                    fine.splits(),
                    fine.capitalGains());
        }
    }

    /**
     * What goes on the wire for {@code query} fetched at {@code interval}: a period ({@code start} set)
     * or a range ({@code range} set), never both.
     */
    private record Window(@Nullable Instant start, Instant end, @Nullable Range range) {}

    private Window window(HistoryQuery query, Interval interval) {
        // A query carries either an explicit period (start[, end]) or a range, never both. Yahoo
        // rejects period1 without period2, so an open-ended window ends now.
        Instant now = clock.instant();
        Range range = query.range().orElse(null);
        if (range == Range.MAX) {
            // Yahoo coarsens range=max (daily requests come back weekly or monthly), so MAX goes out
            // as the period it means: from 1900, or the fetched interval's lookback cap, to now.
            Duration cap = MAX_LOOKBACK.get(interval);
            return new Window(cap == null ? EARLIEST : now.minus(cap), now, null);
        }
        return new Window(query.start().orElse(null), query.end().orElse(now), range);
    }

    /**
     * The 30m bars of the 15m {@code bars}, their boundaries counted from each day's session open
     * (yfinance#3096): NSE opens at 09:15, TASE at 09:50. A day's session is the one in {@code sessions}
     * that starts on the bar's date in the exchange's zone, else {@code current} when that one does; a day
     * with neither keeps {@code current}'s grid. Bars at or after their day's close are counted from the
     * close instead: NSE's session ends halfway through a bucket, and the row Yahoo adds at 15:30 must not
     * overwrite the 15:15 bar's close. Only for a close a whole number of 15m bars after the open, so no
     * bar is stamped between two 15m ones.
     */
    private static List<PriceBar> thirtyMinuteBars(List<PriceBar> bars, HistoryMetadata.TradingPeriod current,
            List<HistoryMetadata.TradingPeriod> sessions, ZoneId zone) {
        var byDay = new HashMap<LocalDate, HistoryMetadata.TradingPeriod>();
        byDay.put(LocalDate.ofInstant(current.start(), zone), current);
        sessions.forEach(session -> byDay.put(LocalDate.ofInstant(session.start(), zone), session));
        var out = new ArrayList<PriceBar>();
        int from = 0;
        for (int to = 1; to <= bars.size(); to++) {
            Instant anchor = anchor(bars.get(from).timestamp(), current, byDay, zone);
            if (to == bars.size() || offset(anchor) != offset(anchor(bars.get(to).timestamp(), current, byDay, zone))) {
                out.addAll(PriceBarResampler.resample(bars.subList(from, to), THIRTY_MINUTES, anchor));
                from = to;
            }
        }
        return out;
    }

    /** The instant the boundaries around the bar at {@code at} are counted from. */
    private static Instant anchor(Instant at, HistoryMetadata.TradingPeriod current,
            Map<LocalDate, HistoryMetadata.TradingPeriod> byDay, ZoneId zone) {
        HistoryMetadata.TradingPeriod session = byDay.get(LocalDate.ofInstant(at, zone));
        if (session == null) {
            return current.start();
        }
        boolean closed = !at.isBefore(session.end())
                && Duration.between(session.start(), session.end()).toSeconds() % FIFTEEN_MINUTES == 0;
        return closed ? session.end() : session.start();
    }

    /** Where {@code anchor} puts the boundaries within a half hour. */
    private static long offset(Instant anchor) {
        return Math.floorMod(anchor.getEpochSecond(), THIRTY_MINUTES.toSeconds());
    }

    /**
     * The 30m {@code bars} stamped at or after {@code start} (as sent, in whole seconds): a bucket that
     * begins before the start may lack its first 15m bar, whichever edge rule Yahoo applies to
     * {@code period1}, and would come back as a whole 30m bar with the wrong open, high, low or volume.
     */
    private static List<PriceBar> fromStart(List<PriceBar> bars, Instant start) {
        Instant from = Instant.ofEpochSecond(start.getEpochSecond());
        List<PriceBar> kept = bars.stream().filter(bar -> !bar.timestamp().isBefore(from)).toList();
        if (kept.size() < bars.size()) {
            LOG.atDebug().log("Dropped {} 30m bar(s) stamped before the start {}", bars.size() - kept.size(), start);
        }
        return kept;
    }

    /** A mapped answer, with each day's regular session where Yahoo sends them. */
    private record Fetched(PriceHistory history, List<HistoryMetadata.TradingPeriod> sessions) {}

    private Fetched fetch(Symbol symbol, HistoryQuery query, Interval interval, Window window) {
        ChartResponse response = request(symbol, query, interval, window);
        PriceHistory history = ChartMapper.toPriceHistory(response, symbol, query.end().orElse(Instant.MAX));
        if (history.bars().isEmpty() && ChartMapper.isCmeFuture(response, symbol)) {
            Optional<CmeWindow> wanted = CmeWindow.of(query, history.metadata(), clock.instant());
            if (wanted.isPresent()) {
                return fetchLonger(symbol, query, interval, wanted.get(), history.metadata());
            }
        }
        checkGranularity(symbol, query.interval(), interval, history);
        PriceHistory inWindow = HistoryWindow.clip(history, query, interval);
        return new Fetched(withoutLiveRow(inWindow, interval), ChartMapper.regularSessions(response, symbol));
    }

    /**
     * The bars of {@code wanted}, a window of a CME future Yahoo answered without bars, from one longer
     * request, under the {@code metadata} of that first answer: it describes the window asked for (the
     * previous close is the one before it). 1wk, 1mo and 3mo bars are built from 1d ones: in Yahoo's own the
     * first and last week hold the days of the longer request, a month is whole whatever was asked for, and
     * a quarter begins with the longer request's month.
     */
    private Fetched fetchLonger(Symbol symbol, HistoryQuery query, Interval interval, CmeWindow wanted, HistoryMetadata metadata) {
        CmeWindow longer = wanted.widen(interval, clock.instant());
        Interval fetched = LIVE_ROW_INTERVALS.contains(interval) ? Interval.ONE_DAY : interval;
        LOG.atDebug().log("No bars for a CME future from {} to {}: asking for {} bars from {} to {} instead",
                wanted.start(), wanted.end(), fetched.wireValue(), longer.start(), longer.end());
        ChartResponse response = request(symbol, query, fetched, new Window(longer.start(), longer.end(), null));
        PriceHistory history = ChartMapper.toPriceHistory(response, symbol, query.end().orElse(Instant.MAX));
        checkGranularity(symbol, query.interval(), fetched, history);
        PriceHistory inWindow = wanted.trim(history, query, fetched);
        List<PriceBar> bars = fetched == interval ? inWindow.bars() : CmeWindow.coarse(inWindow.bars(), interval, inWindow.zoneId());
        return new Fetched(
                withoutLiveRow(new PriceHistory(metadata, bars, inWindow.dividends(), inWindow.splits(),
                        inWindow.capitalGains()), interval),
                ChartMapper.regularSessions(response, symbol));
    }

    private ChartResponse request(Symbol symbol, HistoryQuery query, Interval interval, Window window) {
        String events = query.events().stream()
                .map(EventType::wireValue)
                .collect(Collectors.joining(","));
        Instant start = window.start();
        Range range = window.range();
        try {
            return api.chart(
                    symbol.value(),
                    interval.wireValue(),
                    start == null && range != null ? range.wireValue() : null,
                    start != null ? start.getEpochSecond() : null,
                    start != null ? window.end().getEpochSecond() : null,
                    query.includePrePost(),
                    events.isEmpty() ? null : events);
        } catch (YFHttpException e) {
            throw NotFound.fromHttp(e, symbol, YahooErrorCodes.CHART);
        }
    }

    /**
     * {@code history} without Yahoo's separate live row (yfinance#3013): a 1wk, 1mo or 3mo answer can end
     * with a row stamped at the last trade time, inside the period of the bar before it, carrying the
     * latest session (an open one, or the last completed one). Yahoo rolls a completed session into the
     * coarse bar with a lag of hours to days, and not for every interval at once: after the Friday
     * 2026-11-27 close the bars held the session, while thirteen hours after the 2026-12-07 close the
     * December 1mo and 3mo bars of AAPL, TTE.PA, MC.PA, VOD.L and WHLR still stopped at 12-04, and Tokyo
     * and Hong Kong 1mo bars lacked a session their 1wk bars held. The time of day therefore says
     * nothing; the test is the close. The row is inside the bar's period by {@link ChartBars#inPeriod},
     * and the closes are compared at the bars' float precision ({@link ChartBars#comparePrices}). When
     * the bar's close is the row's, the bar is taken to hold the row's session and the row is dropped
     * (also when {@code ChartMapper} filled the bar's missing close with {@code meta.regularMarketPrice}
     * and the row's close is that price); otherwise the row is merged in as one more session: the
     * bar's timestamp and open, the higher high, the lower low, the row's close and adjClose, and the
     * summed volume, absent unless both are present.
     *
     * <p>Known limitation: the row's close is the last price of Yahoo's quote, which can differ from
     * the session's close in Yahoo's bars (after the 12-07 close WHLR's row had 0.4438 and volume
     * 295,024, its daily bar 0.4440 and 303,800). A bar that already holds the session but closes at such a
     * different price gets the session merged a second time: its volume counts the session twice and
     * its close is the row's. That was preferred to dropping by any other rule, because a wrong merge
     * inflates one session's volume and nudges the close, while a wrong drop leaves the bar a whole
     * completed session stale. Conversely, a row whose price equals the close of a bar that does not
     * hold its session yet is dropped, leaving the bar one session behind until the price moves.
     *
     * <p>Known gap: Yahoo can also lag an earlier session, which no rule here can see. On 2026-12-08,
     * after the Tokyo close, the December 1mo bars of 7203.T and 9984.T still stopped at 12-04 although
     * their 1wk bars held 12-07; the row (whose close and volume matched that day's daily bar) was
     * merged correctly, but the resulting bar lacks 12-07's volume, high and low, with the right close.
     * Only the daily bars show the missing session, and repairing it would cost a second request per
     * history; it is left as Yahoo serves it, as upstream yfinance does.
     * 1d and 5d are left alone: their bars each hold one session, so a row is never merged into one; the
     * one same-day pair the mapping admits, a bar without a close followed by its live row, is resolved
     * in {@code ChartMapper}, which drops the row. Events are separate lists and stay as they are.
     */
    private static PriceHistory withoutLiveRow(PriceHistory history, Interval interval) {
        List<PriceBar> bars = history.bars();
        if (!LIVE_ROW_INTERVALS.contains(interval) || bars.size() < 2) {
            return history;
        }
        PriceBar bar = bars.get(bars.size() - 2);
        PriceBar row = bars.getLast();
        if (!ChartBars.inPeriod(interval, bar.timestamp(), row.timestamp(), history.zoneId())) {
            return history;
        }
        List<PriceBar> kept = new ArrayList<>(bars.subList(0, bars.size() - 2));
        if (ChartBars.comparePrices(bar.close(), row.close()) == 0) {
            kept.add(bar);
            LOG.atDebug().log("Dropped Yahoo's live row at {}: the {} bar of {} already holds it",
                    row.timestamp(), interval.wireValue(), bar.timestamp());
        } else {
            kept.add(new PriceBar(bar.timestamp(), bar.open(), bar.high().max(row.high()), bar.low().min(row.low()),
                    row.close(), row.adjClose(), bar.volume().flatMap(v -> row.volume().map(w -> v + w))));
            LOG.atDebug().log("Merged Yahoo's live row at {} into the {} bar of {}, which does not hold it yet",
                    row.timestamp(), interval.wireValue(), bar.timestamp());
        }
        return new PriceHistory(history.metadata(), kept, history.dividends(), history.splits(),
                history.capitalGains());
    }

    /**
     * Throws when Yahoo reports serving another interval than {@code fetched}. An empty history
     * (a weekend, a holiday) and an absent or unknown granularity pass: nothing was served at a
     * wrong granularity, and an unknown one must not fail the history.
     */
    private static void checkGranularity(Symbol symbol, Interval requested, Interval fetched, PriceHistory history) {
        Optional<Interval> served = history.metadata().dataGranularity();
        if (!history.bars().isEmpty() && served.isPresent() && !sameGranularity(fetched, served.get())) {
            throw new YFGranularityMismatchException(symbol, requested, fetched, served.get());
        }
    }

    /** Whether {@code served} bars are those {@code fetched} asked for; {@code 60m} and {@code 1h} are one duration. */
    static boolean sameGranularity(Interval fetched, Interval served) {
        return fetched == served || (HOURLY.contains(fetched) && HOURLY.contains(served));
    }

    /** The 15m fetch's metadata, describing the resampled 30m bars; an absent granularity stays absent. */
    private static HistoryMetadata thirtyMinuteMetadata(HistoryMetadata m) {
        return new HistoryMetadata(m.symbol(), m.currency(), m.exchangeName(), m.fullExchangeName(),
                m.instrumentType(), m.timezone(), m.firstTradeDate(), m.regularMarketPrice(), m.previousClose(),
                m.regularMarketTime(), m.priceHint(), m.dataGranularity().map(g -> Interval.THIRTY_MINUTES),
                m.validRanges(), m.currentTradingPeriod(), m.hasPrePostMarketData());
    }

    private static Map<Interval, Duration> maxLookback() {
        var caps = new EnumMap<Interval, Duration>(Interval.class);
        caps.put(Interval.ONE_MINUTE, Duration.ofDays(8).minusMinutes(1));
        for (Interval fiftyNineDays : List.of(Interval.TWO_MINUTES, Interval.FIVE_MINUTES, Interval.FIFTEEN_MINUTES,
                Interval.THIRTY_MINUTES, Interval.NINETY_MINUTES)) {
            caps.put(fiftyNineDays, Duration.ofDays(59));
        }
        caps.put(Interval.SIXTY_MINUTES, Duration.ofDays(729));
        caps.put(Interval.ONE_HOUR, Duration.ofDays(729));
        return Collections.unmodifiableMap(caps);
    }
}
