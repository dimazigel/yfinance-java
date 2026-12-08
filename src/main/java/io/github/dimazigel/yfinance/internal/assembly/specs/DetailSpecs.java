package io.github.dimazigel.yfinance.internal.assembly.specs;

import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.internal.assembly.FieldSpec;
import java.util.ArrayList;
import java.util.List;

/** Specifications and module lists for the detail tier. */
public final class DetailSpecs {

    private DetailSpecs() {}

    /**
     * Returns the module list for detail specs of the given {@code assetClass}.
     * ETF/MUTUAL_FUND, EQUITY and CRYPTO have detail; others have empty.
     */
    public static List<String> modules(AssetClass assetClass) {
        return switch (assetClass) {
            case ETF, MUTUAL_FUND -> List.of("price", "quoteType", "summaryDetail", "defaultKeyStatistics",
                    "assetProfile", "fundProfile", "topHoldings", "fundPerformance");
            case EQUITY -> List.of("price", "quoteType", "summaryDetail", "defaultKeyStatistics",
                    "financialData", "assetProfile", "summaryProfile", "calendarEvents", "secFilings", "recommendationTrend",
                    "upgradeDowngradeHistory", "earningsTrend", "earningsHistory", "majorHoldersBreakdown",
                    "institutionOwnership", "fundOwnership", "insiderHolders", "insiderTransactions",
                    "netSharePurchaseActivity", "earnings");
            case CRYPTO -> List.of("price", "quoteType", "summaryDetail", "assetProfile");
            case INDEX, FX, FUTURE, UNCLASSIFIED -> List.of();
        };
    }

    /**
     * The equity module list plus the {@code methodology} variants of {@code earningsTrend} and
     * {@code earningsHistory} ({@code earningsTrendGaap}, {@code earningsHistoryNonGaap}, …;
     * yfinance#2999), still one request. The default modules stay in it: revenue and growth
     * estimates are read from the default {@code earningsTrend} whatever the basis, while the four
     * EPS lists are read from the variants alone, so a ticker Yahoo has no variant for still gets
     * the rest of its detail.
     */
    public static List<String> equityModules(EpsMethodology methodology) {
        var modules = new ArrayList<>(modules(AssetClass.EQUITY));
        modules.add(epsVariant("earningsTrend", methodology));
        modules.add(epsVariant("earningsHistory", methodology));
        return List.copyOf(modules);
    }

    /** The {@code methodology} variant of the EPS module {@code module}: {@code earningsTrend} → {@code earningsTrendGaap}. */
    public static String epsVariant(String module, EpsMethodology methodology) {
        return module + switch (methodology) {
            case GAAP -> "Gaap";
            case NORMALIZED -> "NonGaap";
        };
    }

    /**
     * Returns the FieldSpec list for detail of the given {@code assetClass}.
     */
    public static List<FieldSpec> forClass(AssetClass assetClass) {
        return switch (assetClass) {
            case ETF -> EtfDetailSpecs.DETAIL;
            case MUTUAL_FUND -> MutualFundDetailSpecs.DETAIL;
            case EQUITY -> EquityDetailSpecs.DETAIL;
            case CRYPTO -> CryptoDetailSpecs.DETAIL;
            case INDEX, FX, FUTURE, UNCLASSIFIED -> List.of();
        };
    }
}
