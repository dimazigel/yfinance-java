package io.github.dimazigel.yfinance.exception;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Base type for all yfinance errors. The hierarchy is sealed and disjoint by cause: a transport
 * failure ({@link YFTransportException}), a rate limit ({@link YFRateLimitException}), a failed
 * handshake ({@link YFAuthException}), an HTTP error status ({@link YFHttpException}), or an answer
 * that cannot be used ({@link YFDataException} and its subtypes). A {@code switch} over it is
 * therefore exhaustive. The README's error table lists every type.
 *
 * <p>In JSON an exception is its {@link YFError} ({@link #toError()}): the kind, the message, whether it is
 * retryable and the fields of its type, never the cause, stack trace or suppressed exceptions. Read as
 * {@code YFinanceException} (the declared type of {@code Outcome.Failed.error}), it comes back as the exact type it
 * was written from ({@link #fromError(YFError)}). Reading a subtype directly, such as
 * {@code readValue(json, YFHttpException.class)}, is not supported and fails with a Jackson exception whatever the
 * kind written (no subtype is built from its message alone): read {@code YFinanceException}, or read a
 * {@link YFError} and call {@link YFError#toException()}.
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

    /**
     * This exception as a {@link YFError}: its JSON form. The message is {@link #getMessage()} verbatim; the cause,
     * the stack trace and suppressed exceptions are dropped.
     *
     * @return the error of this exception's kind, with its type's fields
     */
    @JsonValue
    public final YFError toError() {
        String message = Objects.requireNonNullElse(getMessage(), "");
        return switch (this) {
            case YFTransportException t -> new YFError(YFError.Kind.TRANSPORT, message, isRetryable(), Optional.empty(), t.path(),
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
            case YFRateLimitException r -> new YFError(YFError.Kind.RATE_LIMIT, message, isRetryable(), Optional.empty(),
                    Optional.empty(), r.retryAfter(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty());
            case YFAuthException a -> error(YFError.Kind.AUTH, message);
            case YFHttpException h -> new YFError(YFError.Kind.HTTP, message, isRetryable(),
                    Optional.of(new YFError.Http(h.status(), h.path(), h.yahooEnvelope(), h.yahooCode(),
                            h.yahooDescription())),
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty());
            case YFSkippedException s -> new YFError(YFError.Kind.SKIPPED, message, isRetryable(), Optional.empty(),
                    Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(new YFError.Skip(s.symbol(), s.reason(), s.field())), Optional.empty(),
                    Optional.empty());
            case YFMissingDataException m -> new YFError(YFError.Kind.MISSING_DATA, message, isRetryable(), Optional.empty(),
                    Optional.empty(), Optional.empty(), Optional.of(new YFError.Missing(m.field(), m.subject())),
                    Optional.empty(), Optional.empty(), Optional.empty());
            case YFClassMismatchException c -> new YFError(YFError.Kind.CLASS_MISMATCH, message, isRetryable(), Optional.empty(),
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(new YFError.ClassMismatch(c.symbol(), c.actual(), c.requested().getSimpleName())),
                    Optional.empty());
            case YFGranularityMismatchException g -> new YFError(YFError.Kind.GRANULARITY_MISMATCH, message,
                    isRetryable(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty(),
                    Optional.of(new YFError.Granularity(g.symbol(), g.requested(), g.fetched(), g.served())));
            case YFDataException d -> error(YFError.Kind.DATA, message);
        };
    }

    private YFError error(YFError.Kind kind, String message) {
        return new YFError(kind, message, isRetryable(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    /**
     * The exception a {@link YFError} describes, of its exact type: how JSON is read back as a
     * {@code YFinanceException}.
     *
     * @param error the error read from JSON
     * @return {@link YFError#toException() error.toException()}
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static YFinanceException fromError(YFError error) {
        return error.toException();
    }
}
