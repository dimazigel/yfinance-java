package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.EventType;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.ChartApi;
import io.github.dimazigel.yfinance.internal.dto.YahooErrorCodes;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse;
import io.github.dimazigel.yfinance.internal.mapper.ChartMapper;
import io.github.dimazigel.yfinance.internal.mapper.NotFound;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.market.HistoryQuery;
import io.github.dimazigel.yfinance.market.PriceBarResampler;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Retrieves and maps price history from the chart endpoint.
 *
 * <p>30m bars are fetched as 15m and resampled, because Yahoo returns 60m bars when asked for 30m
 * (the same workaround Python yfinance applies).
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
                    fine.metadata(),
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
        return ChartMapper.toPriceHistory(response, symbol);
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
