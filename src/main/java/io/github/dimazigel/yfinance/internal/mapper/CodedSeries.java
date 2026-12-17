package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The coded timeseries keys that stand in for named line items. Since December 2026 Yahoo answers
 * {@code <freq>TotalRevenue}, {@code <freq>DilutedEPS}, {@code <freq>BasicEPS},
 * {@code <freq>DilutedAverageShares}, {@code <freq>BasicAverageShares} and
 * {@code <freq>DividendPerShare} with meta but no values, for every symbol probed (AAPL, JPM, KO,
 * TTE.PA, captured 2026-12-17), while finance.yahoo.com's statement pages read those rows from coded
 * series on the same endpoint: the row's {@code dataIdV2}, an underscore and the period length
 * ({@code EQ2CG_12M}, {@code EQ4P8_3M}, {@code EQNN0_TTM}). Those series state the figure under
 * {@code restatedValue}. Upstream yfinance reads the same codes (yfinance#3086, #3102).
 *
 * <p>Revenue is {@code EQ2CG}, the reported revenue. Up to 3.0.0 the library read {@code EQT07},
 * which equals it for AAPL, KO and TTE.PA but is {@code OperatingRevenue} for a bank: JPM's FY2025
 * {@code EQT07_12M} is 181.847 bn, its {@code OperatingRevenue}, where {@code EQ2CG_12M} is the 10-K
 * revenue of 182.447 bn. For TotalEnergies revenue is not {@code OperatingRevenue} either
 * (FY2025: 182.3 bn against 201.2 bn).
 *
 * <p>The other keys the library requests are left named. A few more are empty for every symbol
 * probed ({@code EBITDA}, {@code NormalizedBasicEPS}, {@code NormalizedDilutedEPS}), but no code is
 * known for them. A coded key replaces the named one in the request rather than joining it: the
 * named series answered no value in any probe, and one more key per row would cost the
 * three-statement annual-and-quarterly call more requests (750 keys are exactly five chunks of
 * 150). The mapper still reads a named series when a response carries one; on a date both cover,
 * the coded value wins.
 */
public final class CodedSeries {

    /** Line-item key → the {@code dataIdV2} of its coded series. */
    private static final Map<String, String> DATA_IDS = Map.of(
            LineItem.TOTAL_REVENUE.key(), "EQ2CG",
            LineItem.DILUTED_EPS.key(), "EQ4P8",
            LineItem.BASIC_EPS.key(), "EQBQ4",
            LineItem.DILUTED_AVERAGE_SHARES.key(), "EQAFC",
            LineItem.BASIC_AVERAGE_SHARES.key(), "EQEZO",
            LineItem.DIVIDEND_PER_SHARE.key(), "EQNN0");

    private static final Pattern CODED_SHAPE = Pattern.compile("[A-Z][A-Z0-9]{4}_(12M|3M|TTM)");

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

    /**
     * Whether {@code wireKey} has the shape of a coded key, known or not: five upper-case letters or
     * digits, an underscore and a period length ({@code EQT07_12M}). A named key starts with its
     * lower-case frequency prefix, so the two never meet; a code the library does not map is left
     * out of a statement rather than becoming a row named after the code.
     */
    static boolean isCoded(String wireKey) {
        return CODED_SHAPE.matcher(wireKey).matches();
    }

    private static String suffix(Frequency frequency) {
        return switch (frequency) {
            case ANNUAL -> "12M";
            case QUARTERLY -> "3M";
            case TRAILING -> "TTM";
        };
    }
}
