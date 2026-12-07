package io.github.dimazigel.yfinance.internal.assembly.specs;

import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.internal.assembly.FieldSpec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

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

    /** The quoteSummary modules whose methodology variants Yahoo serves (yfinance#2999). */
    private static final List<String> EPS_MODULES = List.of("earningsTrend", "earningsHistory");

    /**
     * The equity module list with {@code earningsTrend} / {@code earningsHistory} replaced by their
     * {@code methodology} variants ({@code earningsTrendGaap}, {@code earningsHistoryNonGaap}, …).
     * The variants have the default modules' shape, revenue and growth estimates included (identical
     * to the default module's in the AAPL and TTE.PA captures of 2026-12-07), so the default modules
     * are not requested alongside them.
     */
    public static List<String> equityModules(EpsMethodology methodology) {
        return modules(AssetClass.EQUITY).stream()
                .map(m -> EPS_MODULES.contains(m) ? variant(m, methodology) : m)
                .toList();
    }

    /**
     * {@code modules} with the {@code methodology} variants answered for {@link #equityModules}
     * renamed to the default module names, so the equity detail specs read them unchanged.
     */
    public static Map<String, JsonNode> asDefaultEpsModules(Map<String, JsonNode> modules, EpsMethodology methodology) {
        Map<String, JsonNode> renamed = new HashMap<>(modules);
        for (String module : EPS_MODULES) {
            JsonNode variant = renamed.remove(variant(module, methodology));
            if (variant != null) {
                renamed.put(module, variant);
            }
        }
        return renamed;
    }

    private static String variant(String module, EpsMethodology methodology) {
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
