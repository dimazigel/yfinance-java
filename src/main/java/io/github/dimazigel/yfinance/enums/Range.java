package io.github.dimazigel.yfinance.enums;

/** Pre-defined look-back range accepted by the {@code /v8/finance/chart} endpoint. */
public enum Range implements WireEnum {
    ONE_DAY("1d"),
    FIVE_DAYS("5d"),
    ONE_MONTH("1mo"),
    THREE_MONTHS("3mo"),
    SIX_MONTHS("6mo"),
    ONE_YEAR("1y"),
    TWO_YEARS("2y"),
    FIVE_YEARS("5y"),
    TEN_YEARS("10y"),
    YEAR_TO_DATE("ytd"),
    /**
     * As far back as Yahoo serves. The library sends it as an explicit {@code period1}/{@code period2}
     * window ending now, not as {@code range=max}, which Yahoo answers with coarser bars than asked:
     * from 1900-01-01 for {@code 1d} and coarser intervals, and a fixed lookback for intraday ones
     * (a minute under 8 days for 1m; 59 days for 2m, 5m, 15m, 30m and 90m; 729 days for 60m and 1h). A 30m history
     * begins at the first 30-minute boundary (counted from the session open) inside its lookback, so its first bar is whole.
     */
    MAX("max");

    private final String wireValue;

    Range(String wireValue) {
        this.wireValue = wireValue;
    }

    @Override
    public String wireValue() {
        return wireValue;
    }

    public static Range fromWire(String wire) {
        return WireEnum.fromWire(values(), wire, "range");
    }
}
