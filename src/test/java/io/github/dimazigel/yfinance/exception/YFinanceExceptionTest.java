package io.github.dimazigel.yfinance.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The executable form of the README's error table (spec D5): the table lists exactly the concrete
 * types of the sealed hierarchy, and each row's {@code isRetryable()} cell is what the type answers.
 */
class YFinanceExceptionTest {

    private static final Path README = Path.of("README.md");
    private static final String EXCEPTION_COLUMN = "Exception";
    private static final String RETRYABLE_COLUMN = "`isRetryable()`";
    private static final Pattern STATUS_LIST = Pattern.compile("\\d{3}(, \\d{3})*");
    private static final Symbol XYZ = Symbol.of("XYZ");

    /** One instance per concrete type; every cause is one a cause-reading rule would call retryable. */
    private static final Map<Class<?>, Supplier<YFinanceException>> SAMPLES = Map.of(
            YFTransportException.class, () -> new YFTransportException("I/O error", "/p", new IOException("reset")),
            YFRateLimitException.class, () -> new YFRateLimitException("429", Duration.ofSeconds(3)),
            YFAuthException.class, () -> new YFAuthException("handshake", new IOException("io")),
            YFHttpException.class, () -> new YFHttpException(503, "/p", "m"),
            YFDataException.class, () -> new YFDataException("wrapped", new IOException("io")),
            YFMissingDataException.class, () -> new YFMissingDataException("marketCap", "XYZ", "missing", new IOException("io")),
            YFSkippedException.class, () -> new YFSkippedException(XYZ, SkipReason.UNKNOWN_SYMBOL, "absent",
                    new YFHttpException(503, "/p", "m")),
            YFClassMismatchException.class, () -> new YFClassMismatchException(XYZ, AssetClass.EQUITY, Etf.class),
            YFGranularityMismatchException.class, () -> new YFGranularityMismatchException(XYZ, Interval.ONE_DAY, Interval.ONE_DAY,
                    Interval.ONE_WEEK));

    @Test
    void readmeErrorTableListsExactlyThePermittedHierarchy() throws IOException {
        Set<Class<?>> concrete = concreteSubclassesOf(YFinanceException.class);

        assertThat(readmeRows().keySet()).isEqualTo(concrete);
        assertThat(concrete).doesNotContain(YFinanceException.class);
        assertThat(SAMPLES.keySet()).as("one sample per concrete type").isEqualTo(concrete);
        SAMPLES.forEach((type, sample) -> assertThat(sample.get()).as(type.getSimpleName()).isExactlyInstanceOf(type));
    }

    @Test
    void everyRowsRetryabilityIsTheTypes() throws IOException {
        readmeRows().forEach((type, cell) -> {
            if (cell.equals("yes") || cell.equals("no")) {
                Supplier<YFinanceException> sample = SAMPLES.get(type);
                assertThat(sample).as("SAMPLES entry for " + type.getSimpleName()).isNotNull();
                assertThat(sample.get().isRetryable()).as(type.getSimpleName()).isEqualTo(cell.equals("yes"));
            } else {
                assertThat(type).as("only an HTTP error's retryability depends on a status").isEqualTo(YFHttpException.class);
                Set<Integer> listed = parseStatuses(cell);
                IntStream.rangeClosed(400, 599).forEach(s -> assertThat(new YFHttpException(s, "/p", "m").isRetryable())
                        .as("HTTP " + s).isEqualTo(listed.contains(s)));
            }
        });
    }

    @Test
    void retryabilityNeverReadsTheCause() {
        assertThat(new YFDataException("wrapped", new IOException("io")).isRetryable()).isFalse();
        assertThat(new YFHttpException(503, "/p", "m", null, null, null, new IOException("io")).isRetryable()).isTrue();
    }

    @Test
    void granularityMismatchNamesAllThreeIntervals() {
        var mismatch = new YFGranularityMismatchException(XYZ, Interval.ONE_DAY, Interval.ONE_DAY, Interval.ONE_WEEK);
        assertThat(mismatch).hasMessage("Yahoo served 1wk bars for XYZ, requested 1d");
        assertThat(new YFGranularityMismatchException(XYZ, Interval.THIRTY_MINUTES, Interval.FIFTEEN_MINUTES, Interval.SIXTY_MINUTES))
                .hasMessage("Yahoo served 60m bars for XYZ, requested 30m (fetched as 15m)");

        assertThat(mismatch.symbol()).isEqualTo(XYZ);
        assertThat(mismatch.requested()).isEqualTo(Interval.ONE_DAY);
        assertThat(mismatch.fetched()).isEqualTo(Interval.ONE_DAY);
        assertThat(mismatch.served()).isEqualTo(Interval.ONE_WEEK);
    }

    @Test
    void httpExceptionKeepsEnvelopeCodeDescriptionAndCause() {
        var cause = new IOException("io");
        var full = new YFHttpException(404, "/v8/finance/chart/XYZ", "m", "chart", "Not Found", "No data found", cause);
        assertThat(full.status()).isEqualTo(404);
        assertThat(full.path()).isEqualTo("/v8/finance/chart/XYZ");
        assertThat(full.yahooEnvelope()).contains("chart");
        assertThat(full.yahooCode()).contains("Not Found");
        assertThat(full.yahooDescription()).contains("No data found");
        assertThat(full).hasMessage("m").hasCause(cause);

        var bare = new YFHttpException(500, "/p", "m");
        assertThat(bare.yahooEnvelope()).isEmpty();
        assertThat(bare.yahooCode()).isEmpty();
        assertThat(bare.yahooDescription()).isEmpty();
        assertThat(bare).hasNoCause();
    }

    @Test
    void missingSkippedAndClassMismatchKeepTheirFieldsAndCause() {
        var http = new YFHttpException(404, "/p", "m");

        var missing = new YFMissingDataException("marketCap", "XYZ", "missing", http);
        assertThat(missing).hasMessage("missing").hasCause(http);
        assertThat(missing.field()).isEqualTo("marketCap");
        assertThat(missing.subject()).isEqualTo("XYZ");

        var skipped = new YFSkippedException(XYZ, SkipReason.UNKNOWN_SYMBOL, "absent", http);
        assertThat(skipped).hasMessage("XYZ skipped: UNKNOWN_SYMBOL (absent)").hasCause(http);
        assertThat(skipped.symbol()).isEqualTo(XYZ);
        assertThat(skipped.reason()).isEqualTo(SkipReason.UNKNOWN_SYMBOL);
        assertThat(skipped.field()).isEqualTo("absent");
        assertThat(skipped.subject()).isEqualTo("XYZ");

        var mismatch = new YFClassMismatchException(XYZ, AssetClass.EQUITY, Etf.class);
        assertThat(mismatch).hasMessage("XYZ is EQUITY, not Etf");
        assertThat(mismatch.symbol()).isEqualTo(XYZ);
        assertThat(mismatch.actual()).isEqualTo(AssetClass.EQUITY);
        assertThat(mismatch.requested()).isEqualTo(Etf.class);
    }

    /** {@code Exception} cell (without {@code ↳} markers and backticks) to {@code isRetryable()} cell, in README order. */
    private static Map<Class<?>, String> readmeRows() throws IOException {
        List<String> lines = Files.readAllLines(README);
        int header = IntStream.range(0, lines.size())
                .filter(i -> lines.get(i).startsWith("| " + EXCEPTION_COLUMN + " |"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("README has no error table"));
        List<String> columns = cells(lines.get(header));
        int typeColumn = columns.indexOf(EXCEPTION_COLUMN);
        int retryColumn = columns.indexOf(RETRYABLE_COLUMN);
        assertThat(retryColumn).as("the " + RETRYABLE_COLUMN + " column").isNotNegative();

        Map<Class<?>, String> rows = new LinkedHashMap<>();
        for (int i = header + 2; i < lines.size() && lines.get(i).startsWith("|"); i++) {
            List<String> row = cells(lines.get(i));
            assertThat(row).as("cells of README line " + (i + 1)).hasSameSizeAs(columns);
            String name = row.get(typeColumn).replace("↳", "").replace("`", "").strip();
            String previous = rows.put(exceptionClass(name), row.get(retryColumn));
            assertThat(previous).as("duplicate README row for " + name).isNull();
        }
        return rows;
    }

    private static List<String> cells(String line) {
        String inner = line.strip();
        return Arrays.stream(inner.substring(1, inner.length() - 1).split("\\|", -1)).map(String::strip).toList();
    }

    private static Class<?> exceptionClass(String simpleName) {
        try {
            return Class.forName(YFinanceException.class.getPackageName() + "." + simpleName);
        } catch (ClassNotFoundException e) {
            return fail("README names " + simpleName + ", which is not a type in the exception package", e);
        }
    }

    private static Set<Integer> parseStatuses(String cell) {
        assertThat(cell).as("an isRetryable() cell is yes, no or a status list").matches(STATUS_LIST);
        return Arrays.stream(cell.split(", ")).map(Integer::valueOf).collect(Collectors.toSet());
    }

    /** Every non-abstract type under {@code root}, walking {@code getPermittedSubclasses()} ({@code null} is a leaf). */
    private static Set<Class<?>> concreteSubclassesOf(Class<?> root) {
        Set<Class<?>> concrete = new LinkedHashSet<>();
        if (!Modifier.isAbstract(root.getModifiers())) {
            concrete.add(root);
        }
        Class<?>[] permitted = root.getPermittedSubclasses();
        if (permitted != null) {
            for (Class<?> sub : permitted) {
                concrete.addAll(concreteSubclassesOf(sub));
            }
        }
        return concrete;
    }
}
