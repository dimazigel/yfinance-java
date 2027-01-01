package io.github.dimazigel.yfinance.market;

import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

/**
 * Instrument metadata accompanying a price-history response.
 *
 * <p>Every field except the {@code Optional} ones is required: the chart mapper throws rather than
 * return a partially-populated metadata (history has no downgrade tier).
 *
 * @param currency              the currency of the prices; absent when Yahoo names none (the warrant LUCYW)
 * @param firstTradeDate        when the listing began to trade; absent when Yahoo does not say (SIWA.F)
 * @param regularMarketTime     time of the last regular-session trade Yahoo knew about
 * @param priceHint             number of decimal places Yahoo displays for this instrument
 * @param dataGranularity       the interval of the returned bars, as Yahoo labels them. For a
 *                              non-empty history the library verifies it matches the interval
 *                              fetched and throws
 *                              {@link io.github.dimazigel.yfinance.exception.YFGranularityMismatchException}
 *                              otherwise. {@code 60m} and {@code 1h} count as one, and the label is
 *                              Yahoo's, so a 60m request may report {@code ONE_HOUR}. A 30m request
 *                              (fetched as 15m) reports {@code THIRTY_MINUTES}. An empty history is
 *                              not checked: the value is Yahoo's label, unverified, except on the 30m
 *                              path, where a present label is reported as {@code THIRTY_MINUTES}. Absent when Yahoo omits it or names an interval
 *                              this version does not know.
 * @param validRanges           the {@link Range}s Yahoo accepts for this instrument; unknown values
 *                              are dropped
 * @param currentTradingPeriod  today's pre/regular/post sessions
 * @param hasPrePostMarketData  whether extended-hours bars exist for this instrument
 */
public record HistoryMetadata(
        Symbol symbol,
        Optional<QuoteCurrency> currency,
        String exchangeName,
        String fullExchangeName,
        String instrumentType,
        ZoneId timezone,
        Optional<Instant> firstTradeDate,
        BigDecimal regularMarketPrice,
        BigDecimal previousClose,
        Instant regularMarketTime,
        int priceHint,
        Optional<Interval> dataGranularity,
        List<Range> validRanges,
        TradingPeriods currentTradingPeriod,
        boolean hasPrePostMarketData) {

    public HistoryMetadata {
        validRanges = List.copyOf(validRanges);
    }

    /** One trading session: {@code [start, end)}. */
    public record TradingPeriod(Instant start, Instant end) {}

    /** The pre-market, regular and post-market sessions of one trading day. */
    public record TradingPeriods(TradingPeriod pre, TradingPeriod regular, TradingPeriod post) {}
}
