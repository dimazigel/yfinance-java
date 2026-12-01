package io.github.dimazigel.yfinance.exception;

import com.fasterxml.jackson.annotation.JsonCreator;
import org.jspecify.annotations.Nullable;

/**
 * Yahoo answered, but the answer is unusable: an error envelope, a malformed or incomplete
 * response, or a value the library could not turn into a result. Never retryable, whatever its
 * cause: the same request gets the same answer. Its subtypes name the cases a caller may want to
 * tell apart: nothing to return ({@link YFMissingDataException}), an instrument of another class
 * ({@link YFClassMismatchException}), or bars of another interval than requested
 * ({@link YFGranularityMismatchException}).
 */
public sealed class YFDataException extends YFinanceException
        permits YFMissingDataException, YFClassMismatchException, YFGranularityMismatchException {

    private static final long serialVersionUID = 1L;

    // Not a JSON creator: Jackson would build this class from "message" alone for any kind (see YFinanceException).
    @JsonCreator(mode = JsonCreator.Mode.DISABLED)
    public YFDataException(String message) {
        super(message);
    }

    public YFDataException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }

    /** Always {@code false}: Yahoo's answer is what it is, and repeating the call gets it again. */
    @Override
    public final boolean isRetryable() {
        return false;
    }
}
