package io.github.dimazigel.yfinance.internal.assembly.build;

import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.assembly.Resolved;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.Optional;
import java.util.stream.Stream;

/** {@link Resolved} → {@link Equity}. Callers must have checked {@code missingRequired()} first. */
public final class EquityBuilder {

    private EquityBuilder() {}

    public static Equity build(Resolved r, Instant fetchedAt) {
        ZoneId zone = ZoneId.of(r.string("exchangeTimezone"));
        Optional<Equity.NextEarnings> window = r.optCluster("nextEarnings", c -> new Equity.NextEarnings(
                c.instant("nextEarnings.windowStart"), c.instant("nextEarnings.windowEnd"), c.bool("nextEarnings.isEstimate")));
        // Yahoo keeps the last window until it has the next one. Compared by day: the time is often a stand-in.
        Optional<Equity.NextEarnings> next = window.filter(w ->
                !LocalDate.ofInstant(w.windowEnd(), zone).isBefore(LocalDate.ofInstant(fetchedAt, zone)));
        return new Equity(
                CoreBuilder.build(r),
                TierBuilders.session(r),
                TierBuilders.book(r),
                new Equity.Valuation(r.optDecimal("marketCap"), r.optLong("sharesOutstanding"),
                        r.optLong("impliedSharesOutstanding"), QuoteCurrency.of(r.string("financialCurrency"))),
                next,
                lastEarnings(r.optInstant("lastEarnings"), window, next.isPresent(), fetchedAt),
                r.optDecimal("bookValue"),
                r.optDecimal("priceToBook"),
                r.optDecimal("trailingEps"),
                r.optDecimal("forwardEps"),
                r.optDecimal("forwardPE"),
                r.optDecimal("trailingPE"),
                TierBuilders.trailingDividend(r),
                r.clusterPresent("currentDividend")
                        ? Optional.of(new Equity.CurrentDividend(r.decimal("currentDividend.rate"), r.decimal("currentDividend.yield")))
                        : Optional.empty(),
                r.clusterPresent("currentYearEps")
                        ? Optional.of(new Equity.CurrentYearEps(r.decimal("currentYearEps.eps"), r.decimal("currentYearEps.priceToEps")))
                        : Optional.empty(),
                r.optString("averageAnalystRating"),
                TierBuilders.postMarket(r),
                RowMappers.corporateActions(r.list("corporateActions")),
                fetchedAt);
    }

    /**
     * The newest release Yahoo names that is not the next one: {@code timestamp} is the last release until Yahoo
     * moves it to the next, and a window that is over was one, unless Yahoo never confirmed it: BOUBYAN.KW still
     * had an estimate of July 2025 in December 2026.
     */
    private static Optional<Instant> lastEarnings(
            Optional<Instant> timestamp, Optional<Equity.NextEarnings> window, boolean windowIsNext, Instant fetchedAt) {
        boolean noRelease = windowIsNext || window.filter(Equity.NextEarnings::isEstimate).isPresent();
        Optional<Instant> windowStart = window.map(Equity.NextEarnings::windowStart);
        return Stream.concat(
                        timestamp.filter(t -> !noRelease || t.isBefore(windowStart.orElseThrow())).stream(),
                        windowStart.filter(w -> !noRelease).stream())
                .filter(t -> !t.isAfter(fetchedAt))
                .max(Comparator.naturalOrder());
    }
}
