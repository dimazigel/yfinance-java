package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse.DataPoint;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse.ReportedValue;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse.Result;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Maps the raw timeseries response into a {@link FinancialStatement}. */
public final class FundamentalsMapper {

    private static final Logger LOG = LoggerFactory.getLogger(FundamentalsMapper.class);

    private FundamentalsMapper() {}

    /**
     * Every series in {@code response} as one statement: each key is stripped of {@code frequency}'s
     * prefix (a key with no such prefix is kept as is), and a coded key of {@code frequency}
     * ({@link CodedSeries}) becomes the line item it stands for; a coded key of another frequency is
     * left out. For a response that answered a single-statement request.
     */
    public static FinancialStatement toStatement(
            TimeseriesResponse response, StatementType type, Frequency frequency) {
        return toStatement(response, type, frequency, (Set<String>) null);
    }

    /**
     * The {@code (type, frequency)} slice of a response that answered a request for several
     * statements at once: only series whose key is {@code frequency.wireValue() + k}, or the coded
     * key of {@code frequency} standing for {@code k}, with {@code k} in {@code keys} are included,
     * so the periods and line items of one slice never leak into another.
     */
    public static FinancialStatement toStatement(
            TimeseriesResponse response, StatementType type, Frequency frequency, Collection<String> keys) {
        return toStatement(response, type, frequency, Set.copyOf(keys));
    }

    /** {@code wanted} null: every series; otherwise only the line items it names. */
    private static FinancialStatement toStatement(
            TimeseriesResponse response, StatementType type, Frequency frequency, @Nullable Set<String> wanted) {
        var ts = response.timeseries();
        if (ts == null) {
            throw new YFDataException("Malformed timeseries response");
        }
        if (ts.error() != null) {
            throw new YFDataException("Yahoo timeseries error: " + ts.error().description());
        }

        var lineItems = new LinkedHashMap<String, Map<LocalDate, BigDecimal>>();
        // Coded values are applied after every named one, so they win whatever order the results come in.
        var coded = new LinkedHashMap<String, Map<LocalDate, BigDecimal>>();
        var periods = new TreeSet<LocalDate>();
        String prefix = frequency.wireValue();
        int skipped = 0;

        if (ts.result() != null) {
            for (Result result : ts.result()) {
                for (var entry : result.series().entrySet()) {
                    String key = entry.getKey();
                    var codedItem = CodedSeries.lineItem(key, frequency);
                    String lineItem;
                    if (codedItem.isPresent()) {
                        lineItem = codedItem.get();
                    } else if (CodedSeries.isCoded(key) || (wanted != null && !key.startsWith(prefix))) {
                        continue;
                    } else {
                        lineItem = stripPrefix(key, prefix);
                    }
                    if (wanted != null && !wanted.contains(lineItem)) {
                        continue;
                    }
                    var row = lineItems.computeIfAbsent(lineItem, k -> new LinkedHashMap<>());
                    var target = codedItem.isPresent() ? coded.computeIfAbsent(lineItem, k -> new LinkedHashMap<>()) : row;
                    for (DataPoint point : entry.getValue()) {
                        ReportedValue value = point == null ? null : value(point, codedItem.isPresent());
                        if (point == null || value == null) {
                            continue;
                        }
                        LocalDate date = MapperSupport.localDate(point.asOfDate());
                        if (date == null) {
                            skipped++; // absent or malformed period: skip the point, keep the statement
                            continue;
                        }
                        periods.add(date);
                        if (value.raw() != null) {
                            target.put(date, value.raw());
                        }
                    }
                }
            }
        }
        coded.forEach((lineItem, values) -> lineItems.computeIfAbsent(lineItem, k -> new LinkedHashMap<>()).putAll(values));
        if (skipped > 0) {
            LOG.atDebug().addKeyValue("skipped", skipped)
                    .log("Skipped {} fundamentals {} without a usable date", skipped, skipped == 1 ? "point" : "points");
        }
        return new FinancialStatement(type, frequency, List.copyOf(periods), lineItems);
    }

    /**
     * A coded series states its figure as {@code restatedValue}, a named one as {@code reportedValue}:
     * the series' own field is read first, the other only when the first has no {@code raw}, so a
     * named series never switches to a restated figure while it carries its reported one.
     */
    private static @Nullable ReportedValue value(DataPoint point, boolean coded) {
        ReportedValue first = coded ? point.restatedValue() : point.reportedValue();
        ReportedValue second = coded ? point.reportedValue() : point.restatedValue();
        if (first != null && first.raw() != null) {
            return first;
        }
        return second != null && second.raw() != null ? second : first != null ? first : second;
    }

    private static String stripPrefix(String key, String prefix) {
        return key.startsWith(prefix) ? key.substring(prefix.length()) : key;
    }
}
