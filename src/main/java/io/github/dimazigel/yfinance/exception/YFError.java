package io.github.dimazigel.yfinance.exception;

import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The JSON form of a {@link YFinanceException}: what {@link YFinanceException#toError()} writes and
 * {@link #toException()} turns back into the exact exception type. Its {@link #kind()} names the concrete class;
 * each kind with fields of its own carries them in one cluster ({@link #http()}, {@link #path()},
 * {@link #retryAfter()}, {@link #missing()}, {@link #skip()}, {@link #mismatch()}, {@link #granularity()}), and
 * every other cluster is empty. The cause, the stack trace and suppressed exceptions are not part of it.
 *
 * @param kind the concrete exception class
 * @param message the exception's {@link Throwable#getMessage() message}, verbatim
 * @param retryable the exception's {@link YFinanceException#isRetryable()}, written for readers that are not Java;
 *     {@link #toException()} does not read it, the rebuilt exception derives it again
 * @param http {@link Kind#HTTP} only, and required there: the status, path and Yahoo error envelope
 * @param path {@link Kind#TRANSPORT} only: the request path, empty when no data request was in hand
 * @param retryAfter {@link Kind#RATE_LIMIT} only: the {@code Retry-After} delay, empty when Yahoo sent none
 * @param missing {@link Kind#MISSING_DATA} only, and required there: the missing field and its subject
 * @param skip {@link Kind#SKIPPED} only, and required there: the skipped symbol, the reason and the detail
 * @param mismatch {@link Kind#CLASS_MISMATCH} only, and required there: the symbol, its class and the one asked for
 * @param granularity {@link Kind#GRANULARITY_MISMATCH} only, and required there: the symbol and the three intervals
 */
public record YFError(
        Kind kind,
        String message,
        boolean retryable,
        Optional<Http> http,
        Optional<String> path,
        Optional<Duration> retryAfter,
        Optional<Missing> missing,
        Optional<Skip> skip,
        Optional<ClassMismatch> mismatch,
        Optional<Granularity> granularity) {

    /** One constant per concrete {@link YFinanceException} class. */
    public enum Kind {
        /** {@link YFTransportException}. */
        TRANSPORT,
        /** {@link YFRateLimitException}. */
        RATE_LIMIT,
        /** {@link YFAuthException}. */
        AUTH,
        /** {@link YFHttpException}. */
        HTTP,
        /** {@link YFDataException} itself, not one of its subtypes. */
        DATA,
        /** {@link YFMissingDataException} itself, not a {@link YFSkippedException}. */
        MISSING_DATA,
        /** {@link YFSkippedException}. */
        SKIPPED,
        /** {@link YFClassMismatchException}. */
        CLASS_MISMATCH,
        /** {@link YFGranularityMismatchException}. */
        GRANULARITY_MISMATCH
    }

    /**
     * The fields of a {@link YFHttpException}.
     *
     * @param status the HTTP status Yahoo answered with
     * @param path the request path
     * @param yahooEnvelope the top-level key of Yahoo's error envelope, empty when the body had none
     * @param yahooCode Yahoo's error code, empty when the body had none
     * @param yahooDescription Yahoo's error description, empty when the body had none
     */
    public record Http(int status, String path, Optional<String> yahooEnvelope, Optional<String> yahooCode,
            Optional<String> yahooDescription) {

        /** Rejects a {@code null} component. */
        public Http {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(yahooEnvelope, "yahooEnvelope");
            Objects.requireNonNull(yahooCode, "yahooCode");
            Objects.requireNonNull(yahooDescription, "yahooDescription");
        }
    }

    /**
     * The fields of a {@link YFMissingDataException}.
     *
     * @param field the name the caller gave the missing value
     * @param subject what the value was requested for
     */
    public record Missing(String field, String subject) {

        /** Rejects a {@code null} component. */
        public Missing {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(subject, "subject");
        }
    }

    /**
     * The fields of a {@link YFSkippedException}.
     *
     * @param symbol the symbol the library chose not to answer for
     * @param reason why there is nothing to return
     * @param detail the skip's detail, e.g. the missing fields
     */
    public record Skip(Symbol symbol, SkipReason reason, String detail) {

        /** Rejects a {@code null} component. */
        public Skip {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(reason, "reason");
            Objects.requireNonNull(detail, "detail");
        }
    }

    /**
     * The fields of a {@link YFClassMismatchException}.
     *
     * @param symbol the symbol whose instrument is of another class
     * @param actual the asset class Yahoo reports for the symbol
     * @param requested the simple name of the requested type: {@code Instrument} or one of its permitted records,
     *     e.g. {@code Etf}; any other name is rejected
     */
    public record ClassMismatch(Symbol symbol, AssetClass actual, String requested) {

        /**
         * Rejects a {@code null} component, and a {@code requested} name that is neither {@code Instrument} nor the
         * simple name of one of its permitted records.
         */
        public ClassMismatch {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(actual, "actual");
            resolve(requested);
        }

        /** The instrument type named by {@code requested}; never loaded by name, only matched. */
        private static Class<? extends Instrument> resolve(String requested) {
            Objects.requireNonNull(requested, "requested");
            return Stream.concat(Stream.of(Instrument.class), Stream.of(Instrument.class.getPermittedSubclasses())
                            .map(type -> type.asSubclass(Instrument.class)))
                    .filter(type -> type.getSimpleName().equals(requested))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "requested must name Instrument or one of its records, not \"" + requested + "\""));
        }
    }

    /**
     * The fields of a {@link YFGranularityMismatchException}.
     *
     * @param symbol the symbol whose history was fetched
     * @param requested the interval the caller asked for
     * @param fetched the interval sent to Yahoo
     * @param served the interval Yahoo reports it served
     */
    public record Granularity(Symbol symbol, Interval requested, Interval fetched, Interval served) {

        /** Rejects a {@code null} component. */
        public Granularity {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(requested, "requested");
            Objects.requireNonNull(fetched, "fetched");
            Objects.requireNonNull(served, "served");
        }
    }

    /**
     * Rejects a {@code null} component, a cluster that belongs to another kind, and a missing cluster its kind
     * requires ({@link #path()} and {@link #retryAfter()} are optional for their kinds).
     *
     * @throws IllegalArgumentException when a cluster does not match {@link #kind()}
     */
    public YFError {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(message, "message");
        requireCluster("http", http, kind, Kind.HTTP, true);
        requireCluster("path", path, kind, Kind.TRANSPORT, false);
        requireCluster("retryAfter", retryAfter, kind, Kind.RATE_LIMIT, false);
        requireCluster("missing", missing, kind, Kind.MISSING_DATA, true);
        requireCluster("skip", skip, kind, Kind.SKIPPED, true);
        requireCluster("mismatch", mismatch, kind, Kind.CLASS_MISMATCH, true);
        requireCluster("granularity", granularity, kind, Kind.GRANULARITY_MISMATCH, true);
    }

    private static void requireCluster(String name, Optional<?> cluster, Kind kind, Kind owner, boolean required) {
        Objects.requireNonNull(cluster, name);
        if (cluster.isPresent() && kind != owner) {
            throw new IllegalArgumentException(name + " belongs to " + owner + ", not " + kind);
        }
        if (required && kind == owner && cluster.isEmpty()) {
            throw new IllegalArgumentException(kind + " requires " + name);
        }
    }

    /**
     * The exception this error describes, of the exact class {@link #kind()} names, with {@link #message()} as its
     * message verbatim and no cause. Its {@code isRetryable()} is derived from its class and fields, not read from
     * {@link #retryable()}.
     *
     * @return a new exception; throwing it is up to the caller
     */
    public YFinanceException toException() {
        return switch (kind) {
            case TRANSPORT -> new YFTransportException(message, path.orElse(null));
            case RATE_LIMIT -> new YFRateLimitException(message, retryAfter.orElse(null));
            case AUTH -> new YFAuthException(message);
            case HTTP -> {
                Http h = http.orElseThrow();
                yield new YFHttpException(h.status(), h.path(), message, h.yahooEnvelope().orElse(null),
                        h.yahooCode().orElse(null), h.yahooDescription().orElse(null), null);
            }
            case DATA -> new YFDataException(message);
            case MISSING_DATA -> {
                Missing m = missing.orElseThrow();
                yield new YFMissingDataException(m.field(), m.subject(), message);
            }
            case SKIPPED -> {
                Skip s = skip.orElseThrow();
                yield new YFSkippedException(message, s.symbol(), s.reason(), s.detail());
            }
            case CLASS_MISMATCH -> {
                ClassMismatch c = mismatch.orElseThrow();
                yield new YFClassMismatchException(message, c.symbol(), c.actual(), ClassMismatch.resolve(c.requested()));
            }
            case GRANULARITY_MISMATCH -> {
                Granularity g = granularity.orElseThrow();
                yield new YFGranularityMismatchException(message, g.symbol(), g.requested(), g.fetched(), g.served());
            }
        };
    }
}
