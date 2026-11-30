package io.github.dimazigel.yfinance.exception;

import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import org.jspecify.annotations.Nullable;

/**
 * What {@link io.github.dimazigel.yfinance.batch.Outcome.Skipped#orElseThrow()} throws: a
 * {@link YFMissingDataException} that also carries the {@link SkipReason}, so a generic fan-out
 * ({@code Tickers.fetch}) can turn a single-{@code Ticker} skip back into an
 * {@link io.github.dimazigel.yfinance.batch.Outcome.Skipped} instead of a failure.
 * {@link #field()} is the skip detail and {@link #subject()} the symbol's value, as for the parent.
 */
public final class YFSkippedException extends YFMissingDataException {

    private static final long serialVersionUID = 1L;

    private final Symbol symbol;
    private final SkipReason reason;

    public YFSkippedException(Symbol symbol, SkipReason reason, String detail) {
        this(symbol, reason, detail, null);
    }

    /**
     * @param symbol the symbol the library chose not to answer for
     * @param reason why there is nothing to return
     * @param detail the skip's detail, e.g. the missing fields
     * @param cause what showed there is nothing, e.g. the HTTP error behind a not-found, or {@code null}
     */
    public YFSkippedException(Symbol symbol, SkipReason reason, String detail, @Nullable Throwable cause) {
        super(detail, symbol.value(), symbol + " skipped: " + reason + " (" + detail + ")", cause);
        this.symbol = symbol;
        this.reason = reason;
    }

    /** Rebuilds a skip from its {@link YFError}: the message verbatim, no cause. */
    YFSkippedException(String message, Symbol symbol, SkipReason reason, String detail) {
        super(detail, symbol.value(), message, null);
        this.symbol = symbol;
        this.reason = reason;
    }

    /** The symbol the library chose not to answer for. */
    public Symbol symbol() {
        return symbol;
    }

    /** Why there is nothing to return; never a transport failure, so not worth retrying. */
    public SkipReason reason() {
        return reason;
    }
}
