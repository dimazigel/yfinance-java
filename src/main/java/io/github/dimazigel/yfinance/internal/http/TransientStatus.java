package io.github.dimazigel.yfinance.internal.http;

/**
 * The HTTP statuses that mark a transient server error: 500, 502, 503 and 504. The one definition
 * read both by {@link TransientErrorRetryInterceptor}, which retries them, and by
 * {@code YFHttpException.isRetryable()}, which calls them retryable once those retries ran out.
 */
public final class TransientStatus {

    private TransientStatus() {}

    /** Whether {@code status} is a transient server error worth repeating the request for. */
    public static boolean isTransient(int status) {
        return status == 500 || status == 502 || status == 503 || status == 504;
    }
}
