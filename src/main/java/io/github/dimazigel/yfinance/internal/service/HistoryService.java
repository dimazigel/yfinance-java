package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.EventType;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.exception.YFGranularityMismatchException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.ChartApi;
import io.github.dimazigel.yfinance.internal.dto.YahooErrorCodes;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse;
import io.github.dimazigel.yfinance.internal.mapper.ChartMapper;
import io.github.dimazigel.yfinance.internal.mapper.NotFound;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.market.HistoryMetadata;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBarResampler;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Retrieves and maps price history from the chart endpoint.
 *
 * <p>30m bars are fetched as 15m and resampled, because Yahoo has returned 60m bars for 30m
 * requests (the same workaround Python yfinance applies). A non-empty answer whose
 * {@code meta.dataGranularity} names another interval than the one fetched throws
 * {@link YFGranularityMismatchException}; {@code 60m} and {@code 1h} count as one, and an absent or
 * unknown granularity passes.
 */
public final class HistoryService {

    /** {@code period1} for {@link Range#MAX} at 1d and coarser: 1900-01-01T00:00:00Z. */
    static final Instant EARLIEST = Instant.ofEpochSecond(-2_208_988_800L);

    /**
     * How far back {@link Range#MAX} reaches for each intraday interval, by the interval fetched.
     * Yahoo serves intraday bars only for the last N days, measured by its own clock, which runs
     * later than ours; the 60 d and 730 d limits therefore lose a day. C4 confirmed each cap.
     * {@code 30m} carries the 15m cap because it is fetched as 15m.
     */
    static final Map<Interval, Duration> MAX_LOOKBACK = maxLookback();

    /** Yahoo's two labels for one-hour bars. */
    private static final Set<Interval> HOURLY = EnumSet.of(Interval.SIXTY_MINUTES, Interval.ONE_HOUR);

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
                return fetch(symbol, query, query.interval());
            }
            PriceHistory fine = fetch(symbol, query, Interval.FIFTEEN_MINUTES);
            return new PriceHistory(
                    thirtyMinuteMetadata(fine.metadata()),
                    PriceBarResampler.resample(fine.bars(), Duration.ofMinutes(30)),
                    fine.dividends(),
                    fine.splits(),
                    fine.capitalGains());
        }
    }

    private PriceHistory fetch(Symbol symbol, HistoryQuery query, Interval interval) {
        String events = query.events().stream()
                .map(EventType::wireValue)
                .collect(Collectors.joining(","));
        // A query carries either an explicit period (start[, end]) or a range, never both. Yahoo
        // rejects period1 without period2, so an open-ended window ends now.
        Instant now = clock.instant();
        Instant start = query.start().orElse(null);
        Instant end = query.end().orElse(now);
        Range range = query.range().orElse(null);
        if (range == Range.MAX) {
            // Yahoo coarsens range=max (daily requests come back weekly or monthly), so MAX goes out
            // as the period it means: from 1900, or the fetched interval's lookback cap, to now.
            Duration cap = MAX_LOOKBACK.get(interval);
            start = cap == null ? EARLIEST : now.minus(cap);
            end = now;
            range = null;
        }
        ChartResponse response;
        try {
            response = api.chart(
                    symbol.value(),
                    interval.wireValue(),
                    start == null && range != null ? range.wireValue() : null,
                    start != null ? start.getEpochSecond() : null,
                    start != null ? end.getEpochSecond() : null,
                    query.includePrePost(),
                    events.isEmpty() ? null : events);
        } catch (YFHttpException e) {
            throw NotFound.fromHttp(e, symbol, YahooErrorCodes.CHART);
        }
        PriceHistory history = ChartMapper.toPriceHistory(response, symbol);
        checkGranularity(symbol, query.interval(), interval, history);
        return history;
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
        caps.put(Interval.ONE_MINUTE, Duration.ofDays(7));
        for (Interval fiftyNineDays : List.of(Interval.TWO_MINUTES, Interval.FIVE_MINUTES, Interval.FIFTEEN_MINUTES,
                Interval.THIRTY_MINUTES, Interval.NINETY_MINUTES)) {
            caps.put(fiftyNineDays, Duration.ofDays(59));
        }
        caps.put(Interval.SIXTY_MINUTES, Duration.ofDays(729));
        caps.put(Interval.ONE_HOUR, Duration.ofDays(729));
        return Collections.unmodifiableMap(caps);
    }
}
