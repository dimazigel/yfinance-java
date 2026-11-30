package io.github.dimazigel.yfinance.exception;

import org.jspecify.annotations.Nullable;

/**
 * Base type for all yfinance errors. The hierarchy is sealed and disjoint by cause: a transport
 * failure ({@link YFTransportException}), a rate limit ({@link YFRateLimitException}), a failed
 * handshake ({@link YFAuthException}), an HTTP error status ({@link YFHttpException}), or an answer
 * that cannot be used ({@link YFDataException} and its subtypes). A {@code switch} over it is
 * therefore exhaustive. The README's error table lists every type.
 */
public abstract sealed class YFinanceException extends RuntimeException
        permits YFTransportException, YFRateLimitException, YFAuthException, YFHttpException, YFDataException {

    private static final long serialVersionUID = 1L;

    YFinanceException(String message) {
        super(message);
    }

    YFinanceException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }

    /**
     * Whether repeating the same call later may succeed. Each type decides from what it is and its
     * own fields, never from its cause: {@code true} for a transport failure, a rate limit and an
     * HTTP 500, 502, 503 or 504; {@code false} for a failed handshake, any other HTTP status and
     * every {@link YFDataException}.
     */
    public abstract boolean isRetryable();
}
