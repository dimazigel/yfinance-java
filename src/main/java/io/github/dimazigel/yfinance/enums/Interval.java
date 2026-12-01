package io.github.dimazigel.yfinance.enums;

/** Candle interval accepted by the {@code /v8/finance/chart} endpoint. */
public enum Interval implements WireEnum {
    ONE_MINUTE("1m"),
    TWO_MINUTES("2m"),
    FIVE_MINUTES("5m"),
    FIFTEEN_MINUTES("15m"),
    /**
     * 30-minute bars, which the library builds itself: Yahoo has returned 60m bars for 30m
     * requests, so the library fetches 15m bars and resamples them to 30m (the workaround Python
     * yfinance applies). Errors and limits are therefore those of 15m: Yahoo's error message
     * names 15m, not 30m. A 30m bar's volume is the sum of its 15m volumes, and absent unless
     * every one of them is present. When the window starts off a 30-minute boundary (an explicit
     * start, or {@link Range#MAX}'s 59-day lookback), the history begins at the next boundary, so
     * its first bar is whole and none is stamped before the start.
     */
    THIRTY_MINUTES("30m"),
    SIXTY_MINUTES("60m"),
    NINETY_MINUTES("90m"),
    ONE_HOUR("1h"),
    ONE_DAY("1d"),
    FIVE_DAYS("5d"),
    ONE_WEEK("1wk"),
    ONE_MONTH("1mo"),
    THREE_MONTHS("3mo");

    private final String wireValue;

    Interval(String wireValue) {
        this.wireValue = wireValue;
    }

    @Override
    public String wireValue() {
        return wireValue;
    }

    public static Interval fromWire(String wire) {
        return WireEnum.fromWire(values(), wire, "interval");
    }
}
