package io.github.dimazigel.yfinance.exception;

import io.github.dimazigel.yfinance.internal.http.TransientStatus;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Yahoo answered with a non-2xx HTTP status that no other type classifies (a 429 is a
 * {@link YFRateLimitException}; a not-found the library recognises never surfaces as this type,
 * but as a skip, an empty result or a {@link YFMissingDataException} with this as its cause; any
 * other 404 does). {@link #status()}
 * tells a 404 from a 5xx; when the body was Yahoo's JSON error envelope, its key, code and
 * description are kept.
 */
public final class YFHttpException extends YFinanceException {

    private static final long serialVersionUID = 1L;

    private final int status;
    private final String path;
    private final @Nullable String yahooEnvelope;
    private final @Nullable String yahooCode;
    private final @Nullable String yahooDescription;

    /**
     * An HTTP error without a Yahoo error envelope.
     *
     * @param status the HTTP status Yahoo answered with
     * @param path the decoded request path, e.g. {@code /v8/finance/chart/AAPL}
     * @param message what failed
     */
    public YFHttpException(int status, String path, String message) {
        this(status, path, message, null, null, null, null);
    }

    /**
     * An HTTP error with what Yahoo's error envelope said, if anything.
     *
     * @param status the HTTP status Yahoo answered with
     * @param path the decoded request path, e.g. {@code /v8/finance/chart/AAPL}
     * @param message what failed
     * @param yahooEnvelope the top-level key the error sat under ({@code chart}, {@code optionChain},
     *     {@code quoteSummary}, {@code finance} …), or {@code null}
     * @param yahooCode the envelope's {@code error.code}, or {@code null}
     * @param yahooDescription the envelope's {@code error.description}, or {@code null}
     * @param cause the underlying failure, or {@code null}
     */
    public YFHttpException(int status, String path, String message, @Nullable String yahooEnvelope,
            @Nullable String yahooCode, @Nullable String yahooDescription, @Nullable Throwable cause) {
        super(message, cause);
        this.status = status;
        this.path = path;
        this.yahooEnvelope = yahooEnvelope;
        this.yahooCode = yahooCode;
        this.yahooDescription = yahooDescription;
    }

    /** The HTTP status Yahoo answered with. */
    public int status() {
        return status;
    }

    /** The request path, e.g. {@code /v8/finance/chart/AAPL}. */
    public String path() {
        return path;
    }

    /** The top-level key of Yahoo's error envelope, e.g. {@code chart}; empty when the body had none. */
    public Optional<String> yahooEnvelope() {
        return Optional.ofNullable(yahooEnvelope);
    }

    /** Yahoo's error code, e.g. {@code Not Found}; empty when the body had none. */
    public Optional<String> yahooCode() {
        return Optional.ofNullable(yahooCode);
    }

    /** Yahoo's error description, e.g. {@code No data found, symbol may be delisted}; empty when the body had none. */
    public Optional<String> yahooDescription() {
        return Optional.ofNullable(yahooDescription);
    }

    /**
     * {@code true} exactly for the transient server errors 500, 502, 503 and 504, the statuses the
     * client already retried before giving up; {@code false} for every other status.
     */
    @Override
    public boolean isRetryable() {
        return TransientStatus.isTransient(status);
    }
}
