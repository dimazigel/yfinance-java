package io.github.dimazigel.yfinance.internal.assembly.build;

import io.github.dimazigel.yfinance.instrument.EquityLikeStats;
import io.github.dimazigel.yfinance.instrument.PostMarket;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.instrument.Session;
import io.github.dimazigel.yfinance.instrument.TopOfBook;
import io.github.dimazigel.yfinance.instrument.TrailingDividend;
import io.github.dimazigel.yfinance.internal.assembly.Resolved;
import java.math.BigDecimal;
import java.util.Optional;

/** Builders for the tiers several classes share. */
final class TierBuilders {

    private TierBuilders() {}

    static Session session(Resolved r) {
        return new Session(r.decimal("open"), r.decimal("dayLow"), r.decimal("dayHigh"), r.optLong("volume"));
    }

    static Optional<TopOfBook> book(Resolved r) {
        if (!r.clusterPresent("book")) {
            return Optional.empty();
        }
        return Optional.of(new TopOfBook(r.decimal("bid"), r.decimal("ask"), r.optLong("bidSize"), r.optLong("askSize")));
    }

    static Optional<PostMarket> postMarket(Resolved r) {
        if (!r.clusterPresent("postMarket")) {
            return Optional.empty();
        }
        return Optional.of(new PostMarket(r.decimal("postMarketPrice"), r.decimal("postMarketChange"),
                r.decimal("postMarketChangePercent"), r.instant("postMarketTime")));
    }

    static Optional<EquityLikeStats> equityLikeStats(Resolved r) {
        if (!r.clusterPresent("equityLikeStats")) {
            return Optional.empty();
        }
        return Optional.of(new EquityLikeStats(r.decimal("equityLikeStats.bookValue"), r.decimal("equityLikeStats.priceToBook"),
                r.longValue("equityLikeStats.sharesOutstanding"), QuoteCurrency.of(r.string("equityLikeStats.financialCurrency"))));
    }

    static Optional<TrailingDividend> trailingDividend(Resolved r) {
        if (!r.clusterPresent("trailingDividend")) {
            return Optional.empty();
        }
        BigDecimal rate = r.decimal("trailingDividend.rate");
        BigDecimal yield = r.decimal("trailingDividend.yield");
        return Optional.of(new TrailingDividend(rate, inOneUnit(yield, rate, r)));
    }

    /**
     * {@code yield} as a fraction where the price is in a minor unit: Yahoo divides the rate in pounds by the price
     * in pence, so its yield is 100 times too small (every listing of London, Johannesburg and Tel Aviv probed on
     * 2027-01-01; 1,000 times for Kuwait). Only a yield that is that quotient is corrected, so a right one from
     * Yahoo is left alone.
     */
    private static BigDecimal inOneUnit(BigDecimal yield, BigDecimal rate, Resolved r) {
        int units = QuoteCurrency.of(r.string("currency")).unitsPerMajor();
        BigDecimal product = yield.multiply(r.decimal("previousClose")); // the rate, when Yahoo mixed the units
        boolean mixed = units > 1 && product.compareTo(rate.multiply(BigDecimal.TWO)) < 0;
        return mixed ? yield.multiply(BigDecimal.valueOf(units)) : yield;
    }
}
