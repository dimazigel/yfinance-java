package io.github.dimazigel.yfinance;

import io.github.dimazigel.yfinance.batch.Batch;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.instrument.IntradayTraded;
import io.github.dimazigel.yfinance.instrument.Unclassified;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * Weekly guarantee-drift detector (run by {@code live.yml}). Classifies the 282-symbol wide survey
 * (the seven lists in {@code docs/superpowers/specs/2026-09-26-yahoo-field-survey.md}, minus the
 * two dead symbols {@code RIDE}/{@code WISH}) in one batched request and asserts that, per class,
 * at least 99 % of the live instruments still classify without downgrading to {@link Unclassified}.
 *
 * <p>The guarantee is Intrinsic (design D5): a class's required fields are exactly the appendix's
 * "R" rows. Yahoo can stop sending one of them at any time without warning; when it does, affected
 * instruments downgrade gracefully to {@link Unclassified} rather than the library throwing (design
 * D2), and this test is what turns that red — with the field name, not just a percentage — so a
 * human notices the drift instead of every {@code Ticker.as(SomeClass.class)} call in production
 * quietly starting to fail.
 *
 * <p>One tolerated downgrade per class covers the odd thin listing or dead symbol that always
 * downgrades; a second one names the field Yahoo actually stopped sending.
 *
 * <p>The four fields made optional on 2026-12-08 because Yahoo withholds them by client region
 * ({@code Equity.Valuation}'s market cap and two share counts, {@code Session.volume}) can no longer
 * downgrade anything, so {@link #regionWithheldFieldsAreRarelyEmpty()} watches them separately: per
 * class it counts the classified instruments where each is empty and fails when more than
 * {@value #EMPTY_FLOOR} or a tenth of them are — see {@link #EMPTY_FLOOR}.
 */
@Tag("live")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GuaranteeDriftTest {

    /**
     * Empty instances of one region-withheld field a class tolerates, or a tenth of the class's
     * classified instruments when that is more. Observed on 2026-12-08: from a US runner about 3 of
     * 173 equities lacked the size fields (RELIANCE.NS and TCS.NS among them) and 1 of 18 indices
     * lacked volume (^BSESN); from the UAE only BAC-PL lacked them (1 of 172 classified equities: no
     * market cap, no implied share count, a share count of 0) and no instrument of any class lacked
     * volume. Three absolute leaves headroom over the US baseline for the small classes (18 indices,
     * 12 FX pairs, 12 cryptocurrencies), where a tenth is one symbol; a tenth of the equities is 17,
     * several times the baseline, while a field Yahoo stops sending empties nearly all of them.
     */
    static final int EMPTY_FLOOR = 3;

    private YFinance yf;
    private Map<AssetClass, List<Symbol>> byClass;
    private Batch<Instrument> batch;

    @BeforeAll
    void setUp() {
        yf = YFinance.create();
        byClass = readSurveySymbols();
        // One batch for both tests: the survey is 282 symbols plus their fallbacks.
        batch = yf.instruments(byClass.values().stream().flatMap(List::stream).toList());
        System.out.println("GuaranteeDriftTest: " + batch.summary());
    }

    @AfterAll
    void tearDown() {
        yf.close();
    }

    @Test
    void everyClassStillClassifiesAtLeastNinetyNinePercent() {
        var soft = new SoftAssertions();
        for (var entry : byClass.entrySet()) {
            AssetClass assetClass = entry.getKey();
            List<Symbol> symbols = entry.getValue();

            long live = symbols.stream()
                    .filter(s -> batch.get(s).flatMap(Outcome::optional).isPresent())
                    .count();
            long downgraded = symbols.stream()
                    .filter(s -> batch.get(s).flatMap(Outcome::optional).filter(Unclassified.class::isInstance).isPresent())
                    .count();
            List<String> failedSymbols = symbols.stream()
                    .flatMap(s -> batch.get(s).filter(Outcome.Failed.class::isInstance).stream())
                    .map(o -> (Outcome.Failed<?>) o)
                    .map(f -> f.symbol() + "=" + f.error().getClass().getSimpleName() + ": " + f.error().getMessage())
                    .toList();
            long failed = failedSymbols.size();
            List<String> offenders = symbols.stream()
                    .filter(s -> batch.get(s).flatMap(Outcome::optional).filter(Unclassified.class::isInstance).isPresent())
                    .map(s -> s + "=" + ((Unclassified) batch.get(s).orElseThrow().orElseThrow()).missing())
                    .toList();

            System.out.println("  " + assetClass + ": live=" + live + "/" + symbols.size()
                    + " downgraded=" + downgraded + " failed=" + failed
                    + (offenders.isEmpty() ? "" : " offenders=" + offenders)
                    + (failedSymbols.isEmpty() ? "" : " failures=" + failedSymbols));

            soft.assertThat(failed)
                    .as("%s: %d transport failure(s) (a failure must never masquerade as \"nothing downgraded\"): %s",
                            assetClass, failed, failedSymbols)
                    .isZero();
            soft.assertThat(downgraded)
                    .as("%s downgraded: %s", assetClass, offenders)
                    .isLessThanOrEqualTo(Math.max(1, live / 100));
        }
        soft.assertAll();
    }

    @Test
    void regionWithheldFieldsAreRarelyEmpty() {
        var soft = new SoftAssertions();
        for (var entry : byClass.entrySet()) {
            AssetClass assetClass = entry.getKey();
            List<Instrument> classified = entry.getValue().stream()
                    .flatMap(s -> batch.get(s).flatMap(Outcome::optional).stream())
                    .filter(i -> i.assetClass() == assetClass)
                    .toList();
            Map<String, Function<Instrument, Optional<?>>> fields = new LinkedHashMap<>();
            if (assetClass == AssetClass.EQUITY) {
                fields.put("marketCap", i -> ((Equity) i).valuation().marketCap());
                fields.put("sharesOutstanding", i -> ((Equity) i).valuation().sharesOutstanding());
                fields.put("impliedSharesOutstanding", i -> ((Equity) i).valuation().impliedSharesOutstanding());
            }
            if (!classified.isEmpty() && classified.getFirst() instanceof IntradayTraded) {
                fields.put("volume", i -> ((IntradayTraded) i).session().volume());
            }
            int tolerated = Math.max(EMPTY_FLOOR, classified.size() / 10);
            for (var field : fields.entrySet()) {
                List<String> empty = classified.stream()
                        .filter(i -> field.getValue().apply(i).isEmpty())
                        .map(i -> i.symbol().value())
                        .toList();
                System.out.println("  " + assetClass + "." + field.getKey() + ": empty=" + empty.size() + "/" + classified.size()
                        + " (tolerated " + tolerated + ")" + (empty.isEmpty() ? "" : " " + empty));
                soft.assertThat(empty.size())
                        .as("%s.%s empty on %d of %d: %s", assetClass, field.getKey(), empty.size(), classified.size(), empty)
                        .isLessThanOrEqualTo(tolerated);
            }
        }
        soft.assertAll();
    }

    /** Reads {@code CLASS SYMBOL} lines from the classpath resource copied verbatim from the spec. */
    private static Map<AssetClass, List<Symbol>> readSurveySymbols() {
        String resource = "/survey-symbols.txt";
        try (InputStream in = GuaranteeDriftTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " not found on the test classpath");
            }
            Map<AssetClass, List<Symbol>> byClass = new LinkedHashMap<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                if (line.isBlank()) {
                    continue;
                }
                String[] parts = line.trim().split("\\s+", 2);
                AssetClass assetClass = AssetClass.fromQuoteType(parts[0])
                        .orElseThrow(() -> new IllegalStateException("Unknown class token: " + parts[0]));
                byClass.computeIfAbsent(assetClass, k -> new ArrayList<>()).add(Symbol.of(parts[1]));
            }
            return byClass;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
