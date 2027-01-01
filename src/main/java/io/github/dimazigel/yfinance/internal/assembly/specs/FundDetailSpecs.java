package io.github.dimazigel.yfinance.internal.assembly.specs;

import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.list;
import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.optional;
import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.required;
import static io.github.dimazigel.yfinance.internal.assembly.Unit.EPOCH_DATE;
import static io.github.dimazigel.yfinance.internal.assembly.Unit.INVERSE;
import static io.github.dimazigel.yfinance.internal.assembly.Unit.RAW;

import io.github.dimazigel.yfinance.internal.assembly.FieldSpec;
import java.util.List;

/** Fund detail fields shared between ETF and mutual fund. */
public final class FundDetailSpecs {

    private FundDetailSpecs() {}

    public static final List<FieldSpec> COMMON = List.of(
            required("family", RAW, "qs:fundProfile.family", "qs:defaultKeyStatistics.fundFamily"),
            required("inceptionDate", EPOCH_DATE, "qs:defaultKeyStatistics.fundInceptionDate"),
            required("trailingReturns.ytd", RAW, "qs:fundPerformance.trailingReturns.ytd"),
            required("trailingReturns.oneMonth", RAW, "qs:fundPerformance.trailingReturns.oneMonth"),
            required("trailingReturns.threeMonth", RAW, "qs:fundPerformance.trailingReturns.threeMonth"),
            required("trailingReturns.oneYear", RAW, "qs:fundPerformance.trailingReturns.oneYear"),
            required("trailingReturns.threeYear", RAW, "qs:fundPerformance.trailingReturns.threeYear"),
            required("trailingReturns.fiveYear", RAW, "qs:fundPerformance.trailingReturns.fiveYear"),
            required("trailingReturns.tenYear", RAW, "qs:fundPerformance.trailingReturns.tenYear"),
            required("trailingReturns.asOf", EPOCH_DATE, "qs:fundPerformance.trailingReturns.asOfDate"),
            list("annualTotalReturns", "qs:fundPerformance.annualTotalReturns.returns"),
            required("allocation.stock", RAW, "qs:topHoldings.stockPosition"),
            required("allocation.bond", RAW, "qs:topHoldings.bondPosition"),
            required("allocation.cash", RAW, "qs:topHoldings.cashPosition"),
            required("allocation.preferred", RAW, "qs:topHoldings.preferredPosition"),
            required("allocation.convertible", RAW, "qs:topHoldings.convertiblePosition"),
            required("allocation.other", RAW, "qs:topHoldings.otherPosition"),
            // Yahoo sends earnings/price and so on under these names (SPY 0.04035 beside a P/E of 24.9), and 0 for a fund without stocks.
            optional("equityValuation.priceToEarnings", INVERSE, "qs:topHoldings.equityHoldings.priceToEarnings").zeroAsAbsent(),
            optional("equityValuation.priceToBook", INVERSE, "qs:topHoldings.equityHoldings.priceToBook").zeroAsAbsent(),
            optional("equityValuation.priceToSales", INVERSE, "qs:topHoldings.equityHoldings.priceToSales").zeroAsAbsent(),
            optional("equityValuation.priceToCashflow", INVERSE, "qs:topHoldings.equityHoldings.priceToCashflow").zeroAsAbsent(),
            list("holdings", "qs:topHoldings.holdings"),
            list("sectorWeightings", "qs:topHoldings.sectorWeightings"),
            list("bondRatings", "qs:topHoldings.bondRatings"),
            optional("category", RAW, "qs:fundProfile.categoryName", "qs:defaultKeyStatistics.category", "qs:fundPerformance.fundCategoryName"));
}
