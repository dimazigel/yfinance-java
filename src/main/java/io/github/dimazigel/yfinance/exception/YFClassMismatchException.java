package io.github.dimazigel.yfinance.exception;

import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.valueobject.Symbol;

/**
 * Raised by {@code Ticker.as(Class)} when the instrument Yahoo describes is not of the requested
 * class, e.g. {@code "AAPL is EQUITY, not Etf"}. A downgraded instrument reports
 * {@link AssetClass#UNCLASSIFIED}. Never retryable: the symbol is simply another class.
 */
public final class YFClassMismatchException extends YFDataException {

    private static final long serialVersionUID = 1L;

    private final Symbol symbol;
    private final AssetClass actual;
    private final Class<? extends Instrument> requested;

    public YFClassMismatchException(Symbol symbol, AssetClass actual, Class<? extends Instrument> requested) {
        this(symbol + " is " + actual + ", not " + requested.getSimpleName(), symbol, actual, requested);
    }

    /** Rebuilds a class mismatch from its {@link YFError}: the message verbatim. */
    YFClassMismatchException(String message, Symbol symbol, AssetClass actual, Class<? extends Instrument> requested) {
        super(message);
        this.symbol = symbol;
        this.actual = actual;
        this.requested = requested;
    }

    /** The symbol whose instrument is of another class. */
    public Symbol symbol() {
        return symbol;
    }

    /** The asset class Yahoo actually reports for the symbol. */
    public AssetClass actual() {
        return actual;
    }

    /** The instrument type the caller asked for. */
    public Class<? extends Instrument> requested() {
        return requested;
    }
}
