package io.github.dimazigel.yfinance.exception;

import org.jspecify.annotations.Nullable;

/**
 * Yahoo's cookie/crumb authentication handshake was rejected (after the consent fallback, where one
 * applied), or Yahoo answered an HTML page instead of JSON on a 2xx (a consent redirect or blocked
 * access).
 */
public final class YFAuthException extends YFinanceException {

    private static final long serialVersionUID = 1L;

    public YFAuthException(String message) {
        super(message);
    }

    public YFAuthException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }

    /** Always {@code false}: repeating the call meets the same rejection. */
    @Override
    public boolean isRetryable() {
        return false;
    }
}
