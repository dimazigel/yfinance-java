package io.github.dimazigel.yfinance.batch;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.dimazigel.yfinance.exception.YFMissingDataException;
import io.github.dimazigel.yfinance.exception.YFSkippedException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * The result for one symbol in a batch: a value, a non-retryable skip with a reason, or a failure
 * whose {@link Failed#isRetryable()} says whether trying again later makes sense. Sealed, so a
 * {@code switch} over it needs no default.
 *
 * <p>In JSON an outcome carries its {@link #status()} as {@code "status"}, which Jackson reads back as the type id;
 * written for readers, it is not read as data.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "status")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Outcome.Ok.class, name = "OK"),
    @JsonSubTypes.Type(value = Outcome.Skipped.class, name = "SKIPPED"),
    @JsonSubTypes.Type(value = Outcome.Failed.class, name = "FAILED")
})
public sealed interface Outcome<T> permits Outcome.Ok, Outcome.Skipped, Outcome.Failed {

    /** Which of the three outcomes this is: one constant per record, and the JSON type id. */
    enum Status {
        /** An {@link Ok}: the symbol has a value. */
        OK,
        /** A {@link Skipped}: the library chose not to answer for the symbol. */
        SKIPPED,
        /** A {@link Failed}: the fetch failed with an exception. */
        FAILED
    }

    Symbol symbol();

    /** {@link Status#OK}, {@link Status#SKIPPED} or {@link Status#FAILED}, fixed by the record. */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    Status status();

    /** An Optional containing the value if this is {@link Ok}, empty otherwise. */
    default Optional<T> optional() {
        return this instanceof Ok<T> ok ? Optional.of(ok.value()) : Optional.empty();
    }

    /**
     * The value, or the failure rethrown, or — for a skip — a {@link YFSkippedException} (a
     * {@link YFMissingDataException}) whose {@code field()} is the skip detail, {@code subject()}
     * the symbol and {@code reason()} the {@link SkipReason}.
     */
    T orElseThrow();

    /**
     * This outcome with an {@link Ok} value transformed by {@code fn}; a {@link Skipped} or
     * {@link Failed} is returned retyped and otherwise unchanged (same symbol, reason, error).
     *
     * @param fn applied to an {@code Ok} value; must not return {@code null}
     * @param <R> the new value type
     * @return the mapped outcome
     */
    default <R> Outcome<R> map(Function<? super T, ? extends R> fn) {
        Objects.requireNonNull(fn, "fn");
        return switch (this) {
            case Ok<T> ok -> new Ok<>(ok.symbol(), fn.apply(ok.value()));
            case Skipped<T> s -> new Skipped<>(s.symbol(), s.reason(), s.detail());
            case Failed<T> f -> new Failed<>(f.symbol(), f.error());
        };
    }

    static <T> Outcome<T> ok(Symbol symbol, T value) {
        return new Ok<>(symbol, value);
    }

    static <T> Outcome<T> skipped(Symbol symbol, SkipReason reason, String detail) {
        return new Skipped<>(symbol, reason, detail);
    }

    static <T> Outcome<T> failed(Symbol symbol, YFinanceException error) {
        return new Failed<>(symbol, error);
    }

    /** A symbol whose fetch produced a value. */
    record Ok<T>(Symbol symbol, T value) implements Outcome<T> {
        public Ok {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(value, "value");
        }

        @Override
        public Status status() {
            return Status.OK;
        }

        @Override
        public T orElseThrow() {
            return value;
        }
    }

    /**
     * A symbol the library chose not to answer for; {@link #reason()} says why (never a transport
     * failure) and {@link #detail()} what exactly was missing or wrong. {@link #orElseThrow()} turns
     * it into a {@link YFSkippedException} carrying the reason, with {@code detail} as the field and
     * the symbol as the subject — what {@code Ticker.instrument()} and {@code Ticker.detail(...)}
     * throw, and what {@code Tickers.fetch} unwraps back into a {@code Skipped}.
     */
    record Skipped<T>(Symbol symbol, SkipReason reason, String detail) implements Outcome<T> {
        public Skipped {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public Status status() {
            return Status.SKIPPED;
        }

        @Override
        public T orElseThrow() {
            throw new YFSkippedException(symbol, reason, detail);
        }
    }

    /**
     * A symbol whose fetch failed with an exception; the batch carried on without it.
     * {@link #isRetryable()} tells a transport failure or rate limit from a malformed answer.
     */
    record Failed<T>(Symbol symbol, YFinanceException error) implements Outcome<T> {
        public Failed {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(error, "error");
        }

        @Override
        public Status status() {
            return Status.FAILED;
        }

        @Override
        public T orElseThrow() {
            throw error;
        }

        /**
         * {@link YFinanceException#isRetryable() error().isRetryable()}: whether re-fetching this symbol later may
         * succeed. Written to JSON as {@code "retryable"} for readers and ignored on read.
         */
        @JsonProperty(value = "retryable", access = JsonProperty.Access.READ_ONLY)
        public boolean isRetryable() {
            return error.isRetryable();
        }
    }
}
