package io.github.dimazigel.yfinance.internal.assembly.specs;

import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.internal.assembly.FieldSpec;
import io.github.dimazigel.yfinance.internal.assembly.Kind;
import io.github.dimazigel.yfinance.internal.assembly.Source;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Field specs for all asset classes, and fallback modules for snapshot-only fetches. */
public final class SnapshotSpecs {

    private SnapshotSpecs() {}

    /**
     * The modules every class's fallback starts with — enough for the universal core and most
     * near-universal fields. {@link #fallbackModules(AssetClass)}, not this list directly, is what
     * {@code InstrumentService} actually requests: it extends this base with whatever other
     * quoteSummary modules that class's own required fields reach into (e.g. {@code fundPerformance}
     * for ETFs and mutual funds), so a class whose guarantee lives outside these three modules still
     * gets a fallback that can satisfy it.
     */
    public static final List<String> BASE_FALLBACK_MODULES = List.of("price", "summaryDetail", "quoteType");

    /**
     * The optional fields whose absence from the v7 row is still worth the single-symbol quoteSummary
     * fallback: the four that were required until 2026-12-08 and that Yahoo withholds by client region
     * (Appendix A, "Data flow amendment: single-symbol snapshot fallback"). Every other optional field
     * is read from the v7 row alone, so a missing one never costs a request.
     */
    public static final Set<String> FALLBACK_OPTIONALS = Set.of("marketCap", "sharesOutstanding", "impliedSharesOutstanding", "volume");

    /** Field specs for snapshot construction by asset class. */
    public static List<FieldSpec> forClass(AssetClass assetClass) {
        return switch (assetClass) {
            case EQUITY -> EquitySpecs.SNAPSHOT;
            case ETF -> EtfSpecs.SNAPSHOT;
            case MUTUAL_FUND -> MutualFundSpecs.SNAPSHOT;
            case INDEX, FX -> SimpleSpecs.SIMPLE;
            case CRYPTO -> CryptoSpecs.SNAPSHOT;
            case FUTURE -> FutureSpecs.SNAPSHOT;
            case UNCLASSIFIED -> CoreSpecs.CORE;
        };
    }

    /**
     * Modules to request for {@code assetClass}'s single-symbol snapshot fallback:
     * {@link #BASE_FALLBACK_MODULES} first, then every other distinct quoteSummary module that
     * {@link #forClass(AssetClass)}'s own fields reference, in the order the specs declare them.
     * Derived from the specs themselves (each {@link FieldSpec}'s {@code qs:} paths, keyed by the
     * module — the path's first {@code .}-segment) rather than hand-maintained, so a class whose
     * guarantee moves to a new module picks up the fallback for it automatically instead of quietly
     * downgrading every symbol that needed that module.
     */
    public static List<String> fallbackModules(AssetClass assetClass) {
        var modules = new LinkedHashSet<>(BASE_FALLBACK_MODULES);
        for (FieldSpec spec : forClass(assetClass)) {
            for (var path : spec.paths()) {
                if (path.source() == Source.QUOTE_SUMMARY) {
                    modules.add(path.path().split("\\.", 2)[0]);
                }
            }
        }
        return List.copyOf(modules);
    }

    /**
     * The names, among {@link #FALLBACK_OPTIONALS}, of {@code assetClass}'s optional snapshot fields
     * (crypto's required {@code marketCap} is another field and already triggers the fallback)
     * that quoteSummary can supply (the spec has a {@code qs:} path) — the ones whose absence from the
     * v7 row triggers the fallback just as a missing required field does.
     */
    public static List<String> fallbackOptionals(AssetClass assetClass) {
        return forClass(assetClass).stream()
                .filter(spec -> spec.kind() == Kind.OPTIONAL && FALLBACK_OPTIONALS.contains(spec.name()))
                .filter(spec -> spec.paths().stream().anyMatch(path -> path.source() == Source.QUOTE_SUMMARY))
                .map(FieldSpec::name)
                .toList();
    }
}
