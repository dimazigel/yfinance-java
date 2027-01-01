package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.fundamentals.ValuationMeasures;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse;
import io.github.dimazigel.yfinance.internal.dto.timeseries.TimeseriesResponse.DataPoint;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Maps the valuation-measure series of the timeseries endpoint into {@link ValuationMeasures} rows. */
public final class ValuationMapper {

    private static final Logger LOG = LoggerFactory.getLogger(ValuationMapper.class);

    private static final String MARKET_CAP = "MarketCap";
    private static final String ENTERPRISE_VALUE = "EnterpriseValue";
    private static final String PE_RATIO = "PeRatio";
    private static final String FORWARD_PE_RATIO = "ForwardPeRatio";
    private static final String PEG_RATIO = "PegRatio";
    private static final String PS_RATIO = "PsRatio";
    private static final String PB_RATIO = "PbRatio";
    private static final String EV_REVENUE_RATIO = "EnterprisesValueRevenueRatio";
    private static final String EV_EBITDA_RATIO = "EnterprisesValueEBITDARatio";

    /** The un-prefixed timeseries keys of the nine measures; the {@link Frequency} prefix is applied per request. */
    private static final List<String> KEYS = List.of(
            MARKET_CAP, ENTERPRISE_VALUE, PE_RATIO, FORWARD_PE_RATIO, PEG_RATIO, PS_RATIO, PB_RATIO,
            EV_REVENUE_RATIO, EV_EBITDA_RATIO);

    /**
     * The coded series ({@link CodedSeries}) of the four measures whose named series answer no values since early
     * December 2026. The newest point of each {@code _TTM} series was compared with quoteSummary's current figure
     * for twelve companies on 2027-01-01: market cap and PEG were equal wherever both had one. Yahoo restates
     * old points (AAPL's PEG at 2026-06-30 was 2.3381 under its name and is 2.680994 here), and a bank has no
     * enterprise value.
     */
    private static final Map<String, String> CODES = Map.of(
            MARKET_CAP, "EQIBT", ENTERPRISE_VALUE, "EQF48", FORWARD_PE_RATIO, "EQCGB", PEG_RATIO, "EQLXT");

    private ValuationMapper() {}

    /** The wire keys to request at {@code frequency}: the nine named ones, then the codes. */
    public static List<String> wireKeys(Frequency frequency) {
        return Stream.concat(KEYS.stream().map(key -> frequency.wireValue() + key),
                        CODES.values().stream().sorted().map(code -> code + "_" + CodedSeries.suffix(frequency)))
                .toList();
    }

    /** The measure {@code wireKey} holds at {@code frequency}; empty for any other key. */
    private static Optional<String> measure(String wireKey, Frequency frequency) {
        String prefix = frequency.wireValue();
        return KEYS.stream()
                .filter(key -> wireKey.equals(prefix + key)
                        || (CODES.containsKey(key) && wireKey.equals(CODES.get(key) + "_" + CodedSeries.suffix(frequency))))
                .findFirst();
    }

    /**
     * One row per period end that has at least one measure, oldest first; where a measure has a named and a
     * coded point on one date, the named one counts. A point without a value
     * is no point; a point without a usable date is skipped (DEBUG). Results without series — what
     * Yahoo answers for a non-equity or a symbol it does not know — give an empty list.
     */
    public static List<ValuationMeasures> toList(List<TimeseriesResponse.Result> results, Frequency frequency) {
        var byDate = new TreeMap<LocalDate, Map<String, DataPoint>>();
        int skipped = 0;
        for (TimeseriesResponse.Result result : results) {
            for (var entry : result.series().entrySet()) {
                Optional<String> measure = measure(entry.getKey(), frequency);
                if (measure.isEmpty()) {
                    continue;
                }
                boolean coded = CodedSeries.isCoded(entry.getKey());
                for (DataPoint point : entry.getValue()) {
                    if (point == null || raw(point) == null) {
                        continue;
                    }
                    LocalDate date = MapperSupport.localDate(point.asOfDate());
                    if (date == null) {
                        skipped++;
                        continue;
                    }
                    var row = byDate.computeIfAbsent(date, d -> new HashMap<>());
                    if (coded) {
                        row.putIfAbsent(measure.get(), point);
                    } else {
                        row.put(measure.get(), point);
                    }
                }
            }
        }
        if (skipped > 0) {
            LOG.atDebug().addKeyValue("skipped", skipped)
                    .log("Skipped {} valuation {} without a usable date", skipped, skipped == 1 ? "point" : "points");
        }
        var rows = new ArrayList<ValuationMeasures>();
        byDate.forEach((date, points) -> rows.add(new ValuationMeasures(
                date,
                currency(points),
                value(points, MARKET_CAP),
                value(points, ENTERPRISE_VALUE),
                value(points, PE_RATIO),
                value(points, FORWARD_PE_RATIO),
                value(points, PEG_RATIO),
                value(points, PS_RATIO),
                value(points, PB_RATIO),
                value(points, EV_REVENUE_RATIO),
                value(points, EV_EBITDA_RATIO))));
        return List.copyOf(rows);
    }

    private static Optional<BigDecimal> value(Map<String, DataPoint> points, String measure) {
        return Optional.ofNullable(points.get(measure)).map(ValuationMapper::raw);
    }

    /** A named point's {@code reportedValue}, a coded one's {@code restatedValue}. */
    private static @Nullable BigDecimal raw(DataPoint point) {
        var reported = point.reportedValue();
        if (reported != null && reported.raw() != null) {
            return reported.raw();
        }
        var restated = point.restatedValue();
        return restated == null ? null : restated.raw();
    }

    /** The currency Yahoo states on the row's money values: market cap first, enterprise value otherwise. */
    private static Optional<QuoteCurrency> currency(Map<String, DataPoint> points) {
        return Optional.ofNullable(points.get(MARKET_CAP)).map(DataPoint::currencyCode)
                .or(() -> Optional.ofNullable(points.get(ENTERPRISE_VALUE)).map(DataPoint::currencyCode))
                .filter(code -> !code.isBlank())
                .map(QuoteCurrency::of);
    }
}
