package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.AdjClose;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.ChartEvents;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.ChartMeta;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.ChartResult;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.CurrentTradingPeriod;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.Quote;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse.TradingPeriod;
import io.github.dimazigel.yfinance.market.CapitalGain;
import io.github.dimazigel.yfinance.market.Dividend;
import io.github.dimazigel.yfinance.market.HistoryMetadata;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.market.Split;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** Maps the raw {@link ChartResponse} into the clean {@link PriceHistory} model. */
public final class ChartMapper {

    private static final Logger LOG = LoggerFactory.getLogger(ChartMapper.class);

    /** The granularities whose bars each hold one session: a live row on a bar's exchange date is that bar's session. */
    private static final Set<Interval> SINGLE_SESSION = EnumSet.of(Interval.ONE_DAY, Interval.FIVE_DAYS);

    /** Field names {@link #mapMetadata} reports as missing when {@code meta} itself is absent. */
    private static final List<String> REQUIRED_META_FIELDS = List.of(
            "currency", "exchangeName", "fullExchangeName", "instrumentType", "timezone", "firstTradeDate",
            "regularMarketPrice", "previousClose", "regularMarketTime", "priceHint", "currentTradingPeriod",
            "hasPrePostMarketData");

    private ChartMapper() {}

    public static PriceHistory toPriceHistory(ChartResponse response, Symbol requested) {
        return toPriceHistory(response, requested, Instant.MAX);
    }

    /**
     * As {@link #toPriceHistory(ChartResponse, Symbol)}, for a window that ends at {@code end}: a missing
     * close is not filled with the price of a session that opened at or after it.
     */
    public static PriceHistory toPriceHistory(ChartResponse response, Symbol requested, Instant end) {
        var chart = response.chart();
        if (chart == null) {
            throw new YFDataException("Malformed chart response for " + requested);
        }
        NotFound.throwIfNotFound(chart.error(), requested);
        ChartResult result = MapperSupport.firstResult(chart.result(), chart.error(), "chart data", requested);
        HistoryMetadata metadata = mapMetadata(result.meta(), requested);
        return new PriceHistory(
                metadata,
                mapBars(result, metadata, end),
                mapDividends(result.events()),
                mapSplits(result.events()),
                mapCapitalGains(result.events()));
    }

    /**
     * Each day's regular session from {@code meta.tradingPeriods}, in Yahoo's order; empty when the answer
     * carries none, as for daily bars. A period without both times is skipped. Call after
     * {@link #toPriceHistory}, which rejects an answer without a result.
     */
    public static List<HistoryMetadata.TradingPeriod> regularSessions(ChartResponse response, Symbol requested) {
        var chart = Objects.requireNonNull(response.chart());
        ChartMeta meta = MapperSupport.firstResult(chart.result(), chart.error(), "chart data", requested).meta();
        JsonNode periods = meta == null ? null : meta.tradingPeriods();
        if (periods == null) {
            return List.of();
        }
        var sessions = new ArrayList<HistoryMetadata.TradingPeriod>();
        for (JsonNode day : periods.isArray() ? periods : periods.path("regular")) {
            for (JsonNode period : day) {
                JsonNode start = period.path("start");
                JsonNode end = period.path("end");
                if (start.isIntegralNumber() && end.isIntegralNumber()) {
                    sessions.add(new HistoryMetadata.TradingPeriod(
                            Instant.ofEpochSecond(start.asLong()), Instant.ofEpochSecond(end.asLong())));
                }
            }
        }
        return List.copyOf(sessions);
    }

    /** Whether Yahoo marks the answer as a CME Group future's. Call after {@link #toPriceHistory}, as above. */
    public static boolean isCmeFuture(ChartResponse response, Symbol requested) {
        var chart = Objects.requireNonNull(response.chart());
        ChartMeta meta = MapperSupport.firstResult(chart.result(), chart.error(), "chart data", requested).meta();
        return meta != null && Boolean.TRUE.equals(meta.isCMEFuture());
    }

    /**
     * Builds the history metadata, or throws when any field but {@code dataGranularity} is absent:
     * unlike a quote or detail, a price history has no downgrade tier to fall back to.
     */
    private static HistoryMetadata mapMetadata(@Nullable ChartMeta meta, Symbol requested) {
        if (meta == null) {
            throw new YFDataException("chart metadata incomplete: " + String.join(", ", REQUIRED_META_FIELDS));
        }

        var missing = new ArrayList<String>();

        QuoteCurrency currency = currencyOrNull(meta.currency());
        if (currency == null) {
            missing.add("currency");
        }
        String exchangeName = meta.exchangeName();
        if (exchangeName == null) {
            missing.add("exchangeName");
        }
        String fullExchangeName = meta.fullExchangeName();
        if (fullExchangeName == null) {
            missing.add("fullExchangeName");
        }
        String instrumentType = meta.instrumentType();
        if (instrumentType == null) {
            missing.add("instrumentType");
        }
        ZoneId timezone = MapperSupport.zoneId(meta.exchangeTimezoneName());
        if (timezone == null) {
            missing.add("timezone");
        }
        Instant firstTradeDate = MapperSupport.epochSecond(meta.firstTradeDate());
        if (firstTradeDate == null) {
            missing.add("firstTradeDate");
        }
        BigDecimal regularMarketPrice = meta.regularMarketPrice();
        if (regularMarketPrice == null) {
            missing.add("regularMarketPrice");
        }
        BigDecimal previousClose = meta.chartPreviousClose();
        if (previousClose == null) {
            missing.add("previousClose");
        }
        Instant regularMarketTime = MapperSupport.epochSecond(meta.regularMarketTime());
        if (regularMarketTime == null) {
            missing.add("regularMarketTime");
        }
        Integer priceHint = meta.priceHint();
        if (priceHint == null) {
            missing.add("priceHint");
        }
        HistoryMetadata.TradingPeriods currentTradingPeriod = mapTradingPeriods(meta.currentTradingPeriod());
        if (currentTradingPeriod == null) {
            missing.add("currentTradingPeriod");
        }
        Boolean hasPrePostMarketData = meta.hasPrePostMarketData();
        if (hasPrePostMarketData == null) {
            missing.add("hasPrePostMarketData");
        }

        if (!missing.isEmpty()) {
            throw new YFDataException("chart metadata incomplete: " + String.join(", ", missing));
        }

        return new HistoryMetadata(
                MapperSupport.symbolOr(meta.symbol(), requested),
                Objects.requireNonNull(currency), // missing names collected above
                Objects.requireNonNull(exchangeName),
                Objects.requireNonNull(fullExchangeName),
                Objects.requireNonNull(instrumentType),
                Objects.requireNonNull(timezone),
                Objects.requireNonNull(firstTradeDate),
                Objects.requireNonNull(regularMarketPrice),
                Objects.requireNonNull(previousClose),
                Objects.requireNonNull(regularMarketTime),
                Objects.requireNonNull(priceHint),
                Optional.ofNullable(MapperSupport.interval(meta.dataGranularity())),
                MapperSupport.ranges(meta.validRanges()),
                Objects.requireNonNull(currentTradingPeriod),
                Objects.requireNonNull(hasPrePostMarketData));
    }

    /** {@code null} unless {@code code} is a non-blank currency code (ISO or not, e.g. {@code GBp}). */
    private static @Nullable QuoteCurrency currencyOrNull(@Nullable String code) {
        return code == null || code.isBlank() ? null : QuoteCurrency.of(code);
    }

    /** All three sessions or nothing: a partial day is not a usable trading calendar. */
    private static HistoryMetadata.@Nullable TradingPeriods mapTradingPeriods(@Nullable CurrentTradingPeriod ctp) {
        if (ctp == null) {
            return null;
        }
        var pre = mapTradingPeriod(ctp.pre());
        var regular = mapTradingPeriod(ctp.regular());
        var post = mapTradingPeriod(ctp.post());
        if (pre == null || regular == null || post == null) {
            return null;
        }
        return new HistoryMetadata.TradingPeriods(pre, regular, post);
    }

    private static HistoryMetadata.@Nullable TradingPeriod mapTradingPeriod(@Nullable TradingPeriod p) {
        if (p == null || p.start() == null || p.end() == null) {
            return null;
        }
        return new HistoryMetadata.TradingPeriod(Instant.ofEpochSecond(p.start()), Instant.ofEpochSecond(p.end()));
    }

    /**
     * The bars with a complete OHLC, in Yahoo's order. A bar missing any OHLC value, or a CME
     * future's with 0 in their place ({@link #zeroRange}; the live row of a 1wk, 1mo or 3mo answer keeps its
     * close for the bar it belongs to), is dropped, with
     * one exception: the bar of the latest completed session, which Yahoo can serve with open, high,
     * low and volume but no close (seen for Paris and London listings between two sessions, at 1d and
     * 1wk), gets {@code meta.regularMarketPrice} as its close and adjusted close (nothing after it to
     * adjust for) when {@link #closeOfLastSession} accepts it. When that bar is the last but one at 1d
     * or 5d, the last row is Yahoo's live row on the bar's exchange date and, by the fill's own guards,
     * that bar's session: the row is dropped (one DEBUG line), so the answer does not hold the session
     * twice. Upstream yfinance keeps the live row at 1d and merges it at 5d; this keeps the bar, stamped
     * at the session's open, with the bar's volume. At 1wk, 1mo and 3mo the guards do not make the bar
     * hold the row's session (Yahoo rolls a completed session into a coarse bar with a lag), so the row
     * is kept and {@code HistoryService} drops or merges it by its close, as for a bar Yahoo served with
     * one. When the guards fail, the bar is dropped and the row kept, as for any other bar.
     */
    private static List<PriceBar> mapBars(ChartResult result, HistoryMetadata metadata, Instant end) {
        var timestamps = result.timestamp();
        if (timestamps == null || result.indicators() == null
                || result.indicators().quote() == null
                || result.indicators().quote().isEmpty()) {
            return List.of();
        }
        Quote quote = result.indicators().quote().getFirst();
        List<AdjClose> adjCloses = result.indicators().adjclose();
        List<@Nullable BigDecimal> adjClose = adjCloses != null && !adjCloses.isEmpty()
                ? adjCloses.getFirst().adjclose()
                : null;

        boolean cmeFuture = result.meta() != null && Boolean.TRUE.equals(result.meta().isCMEFuture());
        int fillable = lastSessionIndex(timestamps, quote, metadata);
        boolean singleSession = metadata.dataGranularity().filter(SINGLE_SESSION::contains).isPresent();
        int last = timestamps.size() - 1;
        var bars = new ArrayList<PriceBar>(timestamps.size());
        int dropped = 0;
        int droppedVolumes = 0;
        boolean filledBeforeRow = false;
        for (int i = 0; i < timestamps.size(); i++) {
            if (i == last && filledBeforeRow) {
                // The 1d or 5d live row after the bar whose close was just filled: on the bar's exchange
                // date, so by the fill's guards that bar's session; keeping it would hold the session twice.
                Instant bar = Instant.ofEpochSecond(timestamps.get(last - 1));
                LOG.atDebug().log("Dropped Yahoo's live row at {}: the {} bar of {} already holds it",
                        Instant.ofEpochSecond(timestamps.get(last)),
                        metadata.dataGranularity().orElseThrow().wireValue(), bar); // singleSession requires it
                continue;
            }
            BigDecimal open = at(quote.open(), i);
            BigDecimal high = at(quote.high(), i);
            BigDecimal low = at(quote.low(), i);
            BigDecimal close = at(quote.close(), i);
            BigDecimal reportedAdjClose = at(adjClose, i);
            if (i == fillable && open != null && high != null && low != null && close == null) {
                close = closeOfLastSession(timestamps.get(i), high, low, metadata, end);
                reportedAdjClose = close;
                filledBeforeRow = close != null && i == last - 1 && singleSession;
            }
            boolean closeOnly = cmeFuture && open != null && high != null && low != null && close != null
                    && zeroRange(open, high, low, close);
            if (closeOnly && i == last && rowInLastBar(bars, timestamps, metadata)) {
                open = close; // HistoryService folds the row into the bar before it, which takes its close
                high = close;
                low = close;
                closeOnly = false;
            }
            if (open == null || high == null || low == null || close == null || closeOnly) {
                // Yahoo pads intraday series with all-null rows (halts, pre-open) and occasionally
                // omits just one OHLC value; either way the candle is not usable, unless it is the
                // last session's bar without its close that closeOfLastSession fills.
                dropped++;
                continue;
            }
            BigDecimal reportedVolume = at(quote.volume(), i);
            Long volume = MapperSupport.count(reportedVolume);
            if (reportedVolume != null && volume == null) {
                droppedVolumes++;
            }
            bars.add(new PriceBar(
                    Instant.ofEpochSecond(timestamps.get(i)),
                    open, high, low, close,
                    Optional.ofNullable(reportedAdjClose),
                    Optional.ofNullable(volume)));
        }
        if (dropped > 0) {
            LOG.atDebug().addKeyValue("dropped", dropped).addKeyValue("total", timestamps.size())
                    .log("Dropped {} of {} bars without a complete OHLC", dropped, timestamps.size());
        }
        if (droppedVolumes > 0) {
            // Out of the bars kept: a dropped bar's volume is not reported twice.
            LOG.atDebug().addKeyValue("dropped", droppedVolumes).addKeyValue("total", bars.size())
                    .log("Dropped volume of {} of {} bars: not a whole number in range", droppedVolumes, bars.size());
        }
        return List.copyOf(bars);
    }

    /**
     * The index of the bar that may get its close from {@code meta}: the last bar when its close is
     * missing, or the last but one when its close is missing and the last bar is Yahoo's live row
     * inside its period (seen at 1wk, possible at 1d and 5d); {@code -1} otherwise, and for an absent
     * granularity. An intraday granularity is not excluded here: its last bar without a close is still
     * returned, and {@link #closeOfLastSession} then rejects the fill, because
     * {@link ChartBars#inPeriod} is false at every intraday interval (so is the live-row test for the
     * last but one).
     */
    private static int lastSessionIndex(List<Long> timestamps, Quote quote, HistoryMetadata metadata) {
        int last = timestamps.size() - 1;
        if (last < 0 || metadata.dataGranularity().isEmpty()) {
            return -1;
        }
        if (at(quote.close(), last) == null) {
            return last;
        }
        if (last >= 1 && at(quote.close(), last - 1) == null
                && ChartBars.inPeriod(metadata.dataGranularity().get(), Instant.ofEpochSecond(timestamps.get(last - 1)),
                        Instant.ofEpochSecond(timestamps.get(last)), metadata.timezone())) {
            return last - 1;
        }
        return -1;
    }

    /**
     * {@code meta.regularMarketPrice} as the close of the bar stamped {@code timestamp}, or {@code null}
     * (the bar is dropped): only when {@code meta.regularMarketTime} falls inside the bar's period in
     * the exchange zone ({@link ChartBars#inPeriod}: the same local date at 1d and 5d, the week, month
     * or quarter at 1wk, 1mo and 3mo, never at an intraday interval) and the price lies within the
     * bar's low and high, compared at the bars' float precision ({@link ChartBars#comparePrices}).
     * Then the bar is the session {@code meta} describes, and its last price is that session's close.
     * Never when that session opened at or after {@code end}: on 2026-12-22 the week bar of VOD.L and
     * TTE.PA lacked Monday's close and held Tuesday's prices, also for a window that ended on Monday.
     */
    private static @Nullable BigDecimal closeOfLastSession(
            long timestamp, BigDecimal high, BigDecimal low, HistoryMetadata metadata, Instant end) {
        Instant bar = Instant.ofEpochSecond(timestamp);
        BigDecimal price = metadata.regularMarketPrice();
        Interval interval = metadata.dataGranularity().orElseThrow(); // lastSessionIndex requires it
        if (!ChartBars.inPeriod(interval, bar, metadata.regularMarketTime(), metadata.timezone())
                || !ChartBars.sessionOpen(metadata.regularMarketTime(), metadata).isBefore(end)
                || ChartBars.comparePrices(price, low) < 0 || ChartBars.comparePrices(price, high) > 0) {
            return null;
        }
        LOG.atDebug().addKeyValue("bar", bar).addKeyValue("close", price)
                .log("Filled the missing close of the {} bar of {} with the regular market price {}",
                        interval.wireValue(), bar, price);
        return price;
    }

    /** Whether the last row is the live row of the bar just mapped, at an interval where the two are folded. */
    private static boolean rowInLastBar(List<PriceBar> bars, List<Long> timestamps, HistoryMetadata metadata) {
        Interval interval = metadata.dataGranularity().orElse(null);
        return interval != null && !SINGLE_SESSION.contains(interval) && !bars.isEmpty()
                && ChartBars.inPeriod(interval, bars.getLast().timestamp(),
                        Instant.ofEpochSecond(timestamps.getLast()), metadata.timezone());
    }

    /**
     * Whether open, high and low are Yahoo's 0 for "no value": the live row of a CME future carries only its
     * close (ES=F and CL=F since 2026-12-31). A real bar's close lies within its low and high.
     */
    private static boolean zeroRange(BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close) {
        return open.signum() == 0 && high.signum() == 0 && low.signum() == 0 && close.signum() != 0;
    }

    private static List<Dividend> mapDividends(@Nullable ChartEvents events) {
        if (events == null || events.dividends() == null) {
            return List.of();
        }
        return events.dividends().values().stream()
                .filter(d -> complete(d.date() != null && d.amount() != null, "dividend", d.date()))
                .map(d -> new Dividend(
                        Objects.requireNonNull(MapperSupport.epochSecond(d.date())), // filtered above
                        Objects.requireNonNull(d.amount()))) // filtered above
                .sorted(Comparator.comparing(Dividend::date))
                .toList();
    }

    private static List<Split> mapSplits(@Nullable ChartEvents events) {
        if (events == null || events.splits() == null) {
            return List.of();
        }
        return events.splits().values().stream()
                .filter(s -> complete(s.date() != null && s.numerator() != null && s.denominator() != null && s.splitRatio() != null, "split", s.date()))
                .map(s -> new Split(
                        Objects.requireNonNull(MapperSupport.epochSecond(s.date())), // filtered above
                        Objects.requireNonNull(s.numerator()), // filtered above
                        Objects.requireNonNull(s.denominator()), // filtered above
                        Objects.requireNonNull(s.splitRatio()))) // filtered above
                .sorted(Comparator.comparing(Split::date))
                .toList();
    }

    private static List<CapitalGain> mapCapitalGains(@Nullable ChartEvents events) {
        if (events == null || events.capitalGains() == null) {
            return List.of();
        }
        return events.capitalGains().values().stream()
                .filter(c -> complete(c.date() != null && c.amount() != null, "capital gain", c.date()))
                .map(c -> new CapitalGain(
                        Objects.requireNonNull(MapperSupport.epochSecond(c.date())), // filtered above
                        Objects.requireNonNull(c.amount()))) // filtered above
                .sorted(Comparator.comparing(CapitalGain::date))
                .toList();
    }

    /** Every sampled chart event carried its date and value, so an incomplete one is drift worth a DEBUG line. */
    private static boolean complete(boolean complete, String kind, @Nullable Object date) {
        if (!complete) {
            LOG.atDebug().addKeyValue("kind", kind).addKeyValue("date", date)
                    .log("Dropped a {} event without a complete date and value (date={})", kind, date);
        }
        return complete;
    }

    private static <T extends @Nullable Object> @Nullable T at(@Nullable List<T> list, int index) {
        return list != null && index < list.size() ? list.get(index) : null;
    }
}
