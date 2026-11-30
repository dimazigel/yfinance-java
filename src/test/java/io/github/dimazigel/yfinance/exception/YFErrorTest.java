package io.github.dimazigel.yfinance.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.exception.YFError.ClassMismatch;
import io.github.dimazigel.yfinance.exception.YFError.Granularity;
import io.github.dimazigel.yfinance.exception.YFError.Http;
import io.github.dimazigel.yfinance.exception.YFError.Kind;
import io.github.dimazigel.yfinance.exception.YFError.Skip;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.testsupport.JsonMappers;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Design D15: every exception writes as a {@link YFError} and reads back as its exact type. */
class YFErrorTest {

    private static final List<JsonMapper> MAPPERS = List.of(JsonMappers.DEFAULT, JsonMappers.STRICT);
    private static final Symbol AAPL = Symbol.of("AAPL");

    /** One hand-built instance of every concrete type, with every optional field present. */
    static Stream<YFinanceException> oneOfEveryConcreteType() {
        var transport = new YFTransportException("I/O error calling Yahoo Finance for /v8/finance/chart/AAPL",
                "/v8/finance/chart/AAPL", new IOException("Connection reset"));
        transport.addSuppressed(new IllegalStateException("cleanup failed"));
        return Stream.of(
                transport,
                new YFRateLimitException("Yahoo rate-limited the request", Duration.ofSeconds(30)),
                new YFAuthException("crumb handshake rejected", new IOException("403")),
                new YFHttpException(503, "/v8/finance/chart/AAPL", "HTTP 503 from Yahoo", "chart",
                        "Internal Server Error", "Service unavailable", null),
                new YFDataException("malformed chart: no timestamp"),
                new YFMissingDataException("marketCap", "^GSPC", "no marketCap for ^GSPC"),
                new YFSkippedException(Symbol.of("NOPE"), SkipReason.NO_DATA, "chart"),
                new YFClassMismatchException(AAPL, AssetClass.EQUITY, Etf.class),
                new YFGranularityMismatchException(AAPL, Interval.THIRTY_MINUTES, Interval.FIFTEEN_MINUTES,
                        Interval.SIXTY_MINUTES));
    }

    @ParameterizedTest
    @MethodSource("oneOfEveryConcreteType")
    void everyKindRoundTripsAsYFinanceException(YFinanceException original) {
        for (JsonMapper mapper : MAPPERS) {
            String json = mapper.writeValueAsString(original);
            YFinanceException back = mapper.readValue(json, YFinanceException.class);

            assertThat(back).as(json).isExactlyInstanceOf(original.getClass()).hasMessage(original.getMessage());
            assertThat(back.isRetryable()).isEqualTo(original.isRetryable());
            assertThat(typedAccessors(back)).as(json).isEqualTo(typedAccessors(original));
            assertThat(back.toError()).isEqualTo(original.toError());
        }
    }

    /**
     * Final review json-1: reading a subtype directly is not supported, and must fail rather than build the requested
     * class from {@code message} alone (Jackson's Throwable fallback over a single-{@code String} constructor), which
     * quietly returned a {@code YFAuthException} or {@code YFDataException} for any kind, retryability lost.
     */
    @Test
    void readingAnySubtypeDirectlyFails() {
        List<Class<? extends YFinanceException>> subtypes = List.of(YFTransportException.class,
                YFRateLimitException.class, YFAuthException.class, YFHttpException.class, YFDataException.class,
                YFMissingDataException.class, YFSkippedException.class, YFClassMismatchException.class,
                YFGranularityMismatchException.class);
        for (JsonMapper mapper : MAPPERS) {
            oneOfEveryConcreteType().forEach(original -> {
                String json = mapper.writeValueAsString(original);
                for (Class<? extends YFinanceException> subtype : subtypes) {
                    assertThatThrownBy(() -> mapper.readValue(json, subtype))
                            .as("%s JSON read as %s", original.getClass().getSimpleName(), subtype.getSimpleName())
                            .isInstanceOf(JacksonException.class);
                }
            });
        }
    }

    @Test
    void theNineSamplesCoverEveryKind() {
        assertThat(oneOfEveryConcreteType().map(e -> e.toError().kind()))
                .containsExactlyInAnyOrder(Kind.values());
    }

    @Test
    void theErrorCarriesOnlyItsOwnKindsCluster() {
        YFError http = new YFHttpException(404, "/v7/finance/options/X", "HTTP 404", null, null, null, null).toError();
        assertThat(http).isEqualTo(new YFError(Kind.HTTP, "HTTP 404", false,
                Optional.of(new Http(404, "/v7/finance/options/X", Optional.empty(), Optional.empty(), Optional.empty())),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty()));

        YFError skipped = new YFSkippedException(AAPL, SkipReason.DOWNGRADED, "marketCap").toError();
        assertThat(skipped.kind()).isEqualTo(Kind.SKIPPED);
        assertThat(skipped.missing()).as("a skip is not also a MISSING_DATA cluster").isEmpty();
        assertThat(skipped.skip()).contains(new Skip(AAPL, SkipReason.DOWNGRADED, "marketCap"));
        assertThat(new YFClassMismatchException(AAPL, AssetClass.EQUITY, Etf.class).toError().mismatch())
                .contains(new ClassMismatch(AAPL, AssetClass.EQUITY, "Etf"));
    }

    @Test
    void theJsonHasNoStackTraceCauseOrSuppressed() {   // P20: field names at every depth, not substrings
        var withCause = new YFDataException("the cause was a bad value", new IllegalStateException("inner"));
        withCause.addSuppressed(new IllegalStateException("suppressed"));
        List<YFinanceException> samples = new ArrayList<>(oneOfEveryConcreteType().toList());
        samples.add(withCause);

        for (YFinanceException sample : samples) {
            for (JsonMapper mapper : MAPPERS) {
                String json = mapper.writeValueAsString(sample);
                List<String> names = new ArrayList<>();
                collectFieldNames(mapper.readTree(json), names);

                assertThat(names).as(json).isNotEmpty()
                        .doesNotContain("stackTrace", "cause", "suppressed", "localizedMessage");
            }
        }
        assertThat(JsonMappers.DEFAULT.writeValueAsString(withCause))
                .as("a substring check would trip on the message").contains("cause");
    }

    @Test
    void aClusterOfAnotherKindIsRejected() {
        Http http = new Http(503, "/p", Optional.empty(), Optional.empty(), Optional.empty());
        Skip skip = new Skip(AAPL, SkipReason.NO_DATA, "chart");
        assertThatThrownBy(() -> new YFError(Kind.HTTP, "m", true, Optional.of(http), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.of(skip), Optional.empty(), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("skip");
        assertThatThrownBy(() -> new YFError(Kind.AUTH, "m", false, Optional.empty(), Optional.of("/p"),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("path");
        assertThatThrownBy(() -> new YFError(Kind.TRANSPORT, "m", true, Optional.empty(), Optional.empty(),
                Optional.of(Duration.ofSeconds(1)), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("retryAfter");

        for (JsonMapper mapper : MAPPERS) {
            ObjectNode tree = mapper.valueToTree(new YFHttpException(503, "/p", "HTTP 503"));
            tree.set("skip", mapper.valueToTree(new YFSkippedException(AAPL, SkipReason.NO_DATA, "chart")).get("skip"));
            String json = mapper.writeValueAsString(tree);

            assertThatThrownBy(() -> mapper.readValue(json, YFinanceException.class)).as(json)
                    .isInstanceOf(JacksonException.class).hasRootCauseInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aMissingOwnClusterIsRejected() {
        assertThatThrownBy(() -> new YFError(Kind.SKIPPED, "m", false, Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("skip");

        for (JsonMapper mapper : MAPPERS) {
            ObjectNode tree = mapper.valueToTree(new YFSkippedException(AAPL, SkipReason.NO_DATA, "chart"));
            tree.remove("skip");
            String json = mapper.writeValueAsString(tree);

            assertThatThrownBy(() -> mapper.readValue(json, YFinanceException.class)).as(json)
                    .isInstanceOf(JacksonException.class).hasRootCauseInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void anUnknownRequestedClassNameIsRejected() {
        for (String name : List.of("String", "java.lang.String", "io.github.dimazigel.yfinance.instrument.Etf", "")) {
            assertThatThrownBy(() -> new ClassMismatch(AAPL, AssetClass.EQUITY, name)).as(name)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (JsonMapper mapper : MAPPERS) {
            ObjectNode tree = mapper.valueToTree(new YFClassMismatchException(AAPL, AssetClass.EQUITY, Etf.class));
            ((ObjectNode) tree.get("mismatch")).put("requested", "String");
            String json = mapper.writeValueAsString(tree);

            assertThatThrownBy(() -> mapper.readValue(json, YFinanceException.class)).as(json)
                    .isInstanceOf(JacksonException.class).hasRootCauseInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theRequestedNameResolvesToInstrumentAndEachPermittedRecord() {
        List<Class<?>> resolvable = new ArrayList<>(Arrays.asList(Instrument.class.getPermittedSubclasses()));
        resolvable.add(Instrument.class);
        for (Class<?> type : resolvable) {
            @SuppressWarnings("unchecked")
            var requested = (Class<? extends Instrument>) type;
            var original = new YFClassMismatchException(AAPL, AssetClass.UNCLASSIFIED, requested);

            var back = (YFClassMismatchException) original.toError().toException();
            assertThat(back.requested()).isSameAs(type);
        }
    }

    @Test
    void transportPathAndRateLimitRetryAfterAreOptional() {
        var noPath = new YFTransportException("batch interrupted", null, new IOException("interrupted"));
        var noRetryAfter = new YFRateLimitException("Yahoo rate-limited the request");
        for (JsonMapper mapper : MAPPERS) {
            for (YFinanceException original : List.<YFinanceException>of(noPath, noRetryAfter)) {
                ObjectNode tree = mapper.valueToTree(original);
                tree.remove(List.of("path", "retryAfter", "http", "missing", "skip", "mismatch", "granularity"));
                String json = mapper.writeValueAsString(tree);

                YFinanceException back = mapper.readValue(json, YFinanceException.class);
                assertThat(back).as(json).isExactlyInstanceOf(original.getClass()).hasMessage(original.getMessage());
                assertThat(typedAccessors(back)).isEqualTo(typedAccessors(original));
            }
        }
        assertThat(noPath.toError().path()).isEmpty();
        assertThat(noRetryAfter.toError().retryAfter()).isEmpty();
    }

    @Test
    void toExceptionKeepsTheStoredMessageVerbatim() {
        Symbol nope = Symbol.of("NOPE");
        List<YFError> errors = List.of(
                new YFError(Kind.TRANSPORT, "stored transport", true, Optional.empty(), Optional.of("/p"),
                        Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()),
                new YFError(Kind.SKIPPED, "stored skip", false, Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.empty(), Optional.of(new Skip(nope, SkipReason.NO_DATA, "chart")), Optional.empty(),
                        Optional.empty()),
                new YFError(Kind.CLASS_MISMATCH, "stored mismatch", false, Optional.empty(), Optional.empty(),
                        Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.of(new ClassMismatch(nope, AssetClass.ETF, "Equity")), Optional.empty()),
                new YFError(Kind.GRANULARITY_MISMATCH, "stored granularity", false, Optional.empty(),
                        Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                        Optional.of(new Granularity(nope, Interval.ONE_DAY, Interval.ONE_DAY, Interval.ONE_MONTH))));

        for (YFError error : errors) {
            YFinanceException back = error.toException();
            assertThat(back).hasMessage(error.message()).hasNoCause();
            assertThat(back.toError()).isEqualTo(error);
        }
    }

    @Test
    void aStoredRetryableThatContradictsTheKindIsDerivedAgainOnRead() {
        var error = new YFError(Kind.DATA, "malformed", true, Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());

        YFinanceException back = error.toException();
        assertThat(back).isExactlyInstanceOf(YFDataException.class);
        assertThat(back.isRetryable()).isFalse();
        assertThat(back.toError().retryable()).isFalse();
    }

    /** Every typed accessor of the exception's own class, in a fixed order; {@code requested()} by identity. */
    private static List<Object> typedAccessors(YFinanceException e) {
        return switch (e) {
            case YFTransportException t -> List.of(t.path());
            case YFRateLimitException r -> List.of(r.retryAfter());
            case YFAuthException a -> List.of();
            case YFHttpException h -> List.of(h.status(), h.path(), h.yahooEnvelope(), h.yahooCode(),
                    h.yahooDescription());
            case YFSkippedException s -> List.of(s.symbol(), s.reason(), s.field(), s.subject());
            case YFMissingDataException m -> List.of(m.field(), m.subject());
            case YFClassMismatchException c -> List.of(c.symbol(), c.actual(), c.requested());
            case YFGranularityMismatchException g -> List.of(g.symbol(), g.requested(), g.fetched(), g.served());
            case YFDataException d -> List.of();
        };
    }

    private static void collectFieldNames(JsonNode node, List<String> names) {
        for (var entry : node.properties()) {
            names.add(entry.getKey());
            collectFieldNames(entry.getValue(), names);
        }
        if (node.isArray()) {
            for (JsonNode element : node) {
                collectFieldNames(element, names);
            }
        }
    }
}
