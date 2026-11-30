package io.github.dimazigel.yfinance.exception;

import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.valueobject.Symbol;

/**
 * Yahoo served bars of another interval than requested, as its {@code meta.dataGranularity}
 * reports; for example daily bars over a long period come back weekly or monthly. The library
 * throws rather than return bars of the wrong spacing.
 */
public final class YFGranularityMismatchException extends YFDataException {

    private static final long serialVersionUID = 1L;

    private final Symbol symbol;
    private final Interval requested;
    private final Interval fetched;
    private final Interval served;

    /**
     * @param symbol the symbol whose history was fetched
     * @param requested the interval the caller asked for
     * @param fetched the interval sent to Yahoo; differs from {@code requested} where the library
     *     resamples, e.g. 30m fetched as 15m
     * @param served the interval Yahoo reports it served
     */
    public YFGranularityMismatchException(Symbol symbol, Interval requested, Interval fetched, Interval served) {
        this("Yahoo served " + served.wireValue() + " bars for " + symbol + ", requested " + requested.wireValue()
                + (fetched == requested ? "" : " (fetched as " + fetched.wireValue() + ")"),
                symbol, requested, fetched, served);
    }

    /** Rebuilds a granularity mismatch from its {@link YFError}: the message verbatim. */
    YFGranularityMismatchException(String message, Symbol symbol, Interval requested, Interval fetched,
            Interval served) {
        super(message);
        this.symbol = symbol;
        this.requested = requested;
        this.fetched = fetched;
        this.served = served;
    }

    /** The symbol whose history was fetched. */
    public Symbol symbol() {
        return symbol;
    }

    /** The interval the caller asked for. */
    public Interval requested() {
        return requested;
    }

    /** The interval sent to Yahoo, which differs from {@link #requested()} where the library resamples. */
    public Interval fetched() {
        return fetched;
    }

    /** The interval Yahoo reports it served. */
    public Interval served() {
        return served;
    }
}
