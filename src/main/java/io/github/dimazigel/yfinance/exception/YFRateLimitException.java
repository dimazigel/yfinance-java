package io.github.dimazigel.yfinance.exception;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.time.Duration;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Yahoo answered HTTP 429 (Too Many Requests) after all adaptive retries, or a paced wait could not
 * fit in the call's timeout.
 */
public final class YFRateLimitException extends YFinanceException {

    private static final long serialVersionUID = 1L;

    private final transient @Nullable Duration retryAfter;

    // Not a JSON creator: Jackson would build this class from "message" alone for any kind (see YFinanceException).
    @JsonCreator(mode = JsonCreator.Mode.DISABLED)
    public YFRateLimitException(String message) {
        this(message, null);
    }

    public YFRateLimitException(String message, @Nullable Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    /** Always {@code true}: the request was fine, Yahoo just wants it later. */
    @Override
    public boolean isRetryable() {
        return true;
    }

    /** The {@code Retry-After} delay Yahoo asked us to wait, if it was provided. */
    public Optional<Duration> retryAfter() {
        return Optional.ofNullable(retryAfter);
    }
}
