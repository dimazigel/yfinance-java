package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import java.util.Map;
import java.util.Optional;

/**
 * The coded timeseries keys that stand in for a named line item. Since early December 2026 Yahoo
 * answers {@code annualTotalRevenue}, {@code quarterlyTotalRevenue} and {@code trailingTotalRevenue}
 * with meta but no values, for every symbol probed, while finance.yahoo.com's statement pages read
 * revenue from {@code EQT07_12M}, {@code EQT07_3M} and {@code EQT07_TTM} on the same endpoint: the
 * line item's {@code dataId} (from the page's statement layout), an underscore and the period
 * length. Those series state the figure under {@code restatedValue}. Their values are the old
 * {@code TotalRevenue}: equal to it on the dates both cover, and for AAPL and TTE.PA the four
 * quarters to 2026-06-30 sum to {@code financialData.totalRevenue}. For TotalEnergies that is not
 * {@code OperatingRevenue} (FY2025: 182.3 bn against 201.2 bn), which is no substitute.
 *
 * <p>Only {@link LineItem#TOTAL_REVENUE} is coded: every other key the library requests still
 * has values. The coded key replaces the named one in the request rather than joining it: the named
 * series answered no value in any probe, and one more key per pair would cost the three-statement
 * annual-and-quarterly call a sixth request (750 keys are exactly five chunks of 150). The mapper
 * still reads a named series when a response carries one; on a date both cover, the coded value
 * wins.
 */
public final class CodedSeries {

    /** Line-item key → the {@code dataId} of its coded series. */
    private static final Map<String, String> DATA_IDS = Map.of(LineItem.TOTAL_REVENUE.key(), "EQT07");

    private CodedSeries() {}

    /** The coded wire key standing for {@code lineItemKey} at {@code frequency}; empty when it has none. */
    public static Optional<String> wireKey(String lineItemKey, Frequency frequency) {
        return Optional.ofNullable(DATA_IDS.get(lineItemKey)).map(dataId -> dataId + "_" + suffix(frequency));
    }

    /** The line-item key a coded wire key of {@code frequency} stands for; empty for any other key. */
    static Optional<String> lineItem(String wireKey, Frequency frequency) {
        String suffix = "_" + suffix(frequency);
        if (!wireKey.endsWith(suffix)) {
            return Optional.empty();
        }
        String dataId = wireKey.substring(0, wireKey.length() - suffix.length());
        return DATA_IDS.entrySet().stream().filter(e -> e.getValue().equals(dataId)).map(Map.Entry::getKey).findFirst();
    }

    /** Whether {@code wireKey} is a coded key of any frequency. */
    static boolean isCoded(String wireKey) {
        for (Frequency frequency : Frequency.values()) {
            if (lineItem(wireKey, frequency).isPresent()) {
                return true;
            }
        }
        return false;
    }

    private static String suffix(Frequency frequency) {
        return switch (frequency) {
            case ANNUAL -> "12M";
            case QUARTERLY -> "3M";
            case TRAILING -> "TTM";
        };
    }
}
