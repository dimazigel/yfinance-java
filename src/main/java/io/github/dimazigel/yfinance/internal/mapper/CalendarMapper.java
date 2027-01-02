package io.github.dimazigel.yfinance.internal.mapper;

import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.calendar.SplitEvent;
import io.github.dimazigel.yfinance.enums.EarningsTiming;
import io.github.dimazigel.yfinance.enums.WireEnum;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.internal.assembly.JsonValues;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/** Maps the rows of Yahoo's calendars, read by column name. */
public final class CalendarMapper {

    public static final String TICKER = "ticker";
    public static final String TIME = "startdatetime";

    public static final List<String> EARNINGS_FIELDS = List.of(
            TICKER, "companyshortname", "region", "eventtype", TIME, "startdatetimetype",
            "dateisestimate", "epsestimate", "epsactual", "epssurprisepct", "fiscalyear", "quarter");
    public static final List<String> SPLIT_FIELDS = List.of(
            TICKER, "companyshortname", TIME, "old_share_worth", "share_worth");

    /** Yahoo reads a plain date here as midnight in New York, and stamps a split with it. */
    public static final ZoneId ZONE = ZoneId.of("America/New_York");

    /** An earnings release, the event itself. */
    private static final String REPORT = "ERA";
    /** An announced or expected date. */
    private static final String ANNOUNCED = "EAD";

    private static final Logger LOG = LoggerFactory.getLogger(CalendarMapper.class);

    private CalendarMapper() {}

    /** One page: the rows, each keyed by column, and how many rows match in all. */
    public record Page(List<Map<String, JsonNode>> rows, int total) {}

    /**
     * Reads the answer's table.
     *
     * @throws YFDataException when the answer holds no table or the table lacks a requested column
     */
    public static Page toPage(JsonNode response, List<String> fields) {
        JsonNode finance = response.path("finance");
        JsonNode error = finance.path("error");
        if (error.isObject()) {
            throw new YFDataException("Yahoo calendar error: " + error.path("description").asString(error.path("code").asString("unknown")));
        }
        JsonNode result = finance.path("result").path(0);
        JsonNode document = result.path("documents").path(0);
        if (!document.path("columns").isArray() || !document.path("rows").isArray()) {
            throw new YFDataException("Malformed calendar response: no table");
        }
        var columns = new ArrayList<String>();
        document.path("columns").forEach(column -> columns.add(column.path("id").asString("")));
        if (!columns.containsAll(fields)) {
            throw new YFDataException("Malformed calendar response: columns " + columns + " instead of " + fields);
        }
        var rows = new ArrayList<Map<String, JsonNode>>();
        for (JsonNode row : document.path("rows")) {
            var cells = new LinkedHashMap<String, JsonNode>();
            for (int i = 0; i < columns.size(); i++) {
                cells.put(columns.get(i), row.path(i));
            }
            rows.add(cells);
        }
        if (!result.path("total").isNumber()) {
            throw new YFDataException("Malformed calendar response: no total, so no telling whether a page is the last");
        }
        return new Page(rows, result.path("total").intValue());
    }

    /** The row's time, or empty when it has none that can be read. */
    public static Optional<Instant> time(Map<String, JsonNode> row) {
        return text(row, TIME).map(MapperSupport::instant);
    }

    public static Optional<Symbol> symbol(Map<String, JsonNode> row) {
        return text(row, TICKER).map(Symbol::of);
    }

    /**
     * The events, in row order. A row without a symbol, a time or a known kind is dropped, and so is an
     * announced date whose report is among the rows: Yahoo sometimes keeps both.
     */
    public static List<EarningsEvent> toEarnings(Collection<Map<String, JsonNode>> rows) {
        var reported = new HashSet<String>();
        for (var row : rows) {
            if (isEvent(row) && text(row, "eventtype").filter(REPORT::equals).isPresent()) {
                period(row).ifPresent(reported::add);
            }
        }
        var events = new ArrayList<EarningsEvent>(rows.size());
        int superseded = 0;
        for (var row : rows) {
            if (!isEvent(row)) {
                continue;
            }
            Instant time = time(row).orElseThrow();
            boolean isEstimate = cell(row, "dateisestimate").booleanValue();
            if (text(row, "eventtype").filter(ANNOUNCED::equals).isPresent() && period(row).filter(reported::contains).isPresent()) {
                superseded++;
                continue;
            }
            Optional<BigDecimal> expected = decimal(row, "epsestimate");
            Optional<BigDecimal> actual = decimal(row, "epsactual");
            events.add(new EarningsEvent(
                    symbol(row).orElseThrow(),
                    text(row, "companyshortname"),
                    text(row, "region"),
                    time,
                    timing(row, time, isEstimate),
                    isEstimate,
                    integer(row, "fiscalyear"),
                    text(row, "quarter"),
                    expected,
                    actual,
                    surprise(row, expected, actual)));
        }
        logDropped(rows.size() - events.size() - superseded, "earnings", rows.size());
        if (superseded > 0) {
            LOG.atDebug().addKeyValue("dropped", superseded)
                    .log("Dropped {} announced earnings date(s) whose report is listed too", superseded);
        }
        return List.copyOf(events);
    }

    /** Whether the row has what every event needs: a symbol, a time, a known kind and whether its date is an estimate. */
    private static boolean isEvent(Map<String, JsonNode> row) {
        return symbol(row).isPresent() && time(row).isPresent() && cell(row, "dateisestimate").isBoolean()
                && text(row, "eventtype").filter(Set.of(REPORT, ANNOUNCED)::contains).isPresent();
    }

    /**
     * What tells one event from another, whatever Yahoo updates about it in the meantime: unique over the 7,800 rows
     * captured.
     */
    public static List<JsonNode> key(Map<String, JsonNode> row) {
        return Stream.of(TICKER, TIME, "eventtype", "fiscalyear", "quarter").map(column -> cell(row, column)).toList();
    }

    /** The splits, in row order; a row without a symbol or a time is dropped. */
    public static List<SplitEvent> toSplits(Collection<Map<String, JsonNode>> rows) {
        var events = new ArrayList<SplitEvent>(rows.size());
        for (var row : rows) {
            Optional<Symbol> symbol = symbol(row);
            Optional<Instant> time = time(row);
            if (symbol.isPresent() && time.isPresent()) {
                events.add(new SplitEvent(symbol.get(), text(row, "companyshortname"),
                        time.get().atZone(ZONE).toLocalDate(), ratio(row)));
            }
        }
        logDropped(rows.size() - events.size(), "split", rows.size());
        return List.copyOf(events);
    }

    /** Empty when a side is 0 or both are equal: a split that changes nothing has lost its ratio to rounding. */
    private static Optional<SplitEvent.Ratio> ratio(Map<String, JsonNode> row) {
        Optional<BigDecimal> numerator = decimal(row, "share_worth").filter(n -> n.signum() > 0);
        Optional<BigDecimal> denominator = decimal(row, "old_share_worth").filter(n -> n.signum() > 0);
        if (numerator.isEmpty() || denominator.isEmpty() || numerator.get().compareTo(denominator.get()) == 0) {
            return Optional.empty();
        }
        return Optional.of(new SplitEvent.Ratio(numerator.get(), denominator.get()));
    }

    /**
     * As a fraction. Yahoo writes 0 where there is nothing to compare: before the report, and where the
     * estimate is missing (then 0 too), so a 0 counts only when a real estimate and the actual are equal.
     */
    private static Optional<BigDecimal> surprise(
            Map<String, JsonNode> row, Optional<BigDecimal> expected, Optional<BigDecimal> actual) {
        if (expected.isEmpty() || actual.isEmpty()) {
            return Optional.empty();
        }
        boolean met = expected.get().signum() != 0 && expected.get().compareTo(actual.get()) == 0;
        return decimal(row, "epssurprisepct").filter(percent -> met || percent.signum() != 0)
                .map(percent -> percent.movePointLeft(2));
    }

    /**
     * Yahoo also calls exact what is not: the time of a date it only estimates, and midnight in UTC or New York,
     * a date without a time (343 and 47 of 4,750 reports).
     */
    private static Optional<EarningsTiming> timing(Map<String, JsonNode> row, Instant time, boolean isEstimate) {
        return text(row, "startdatetimetype").flatMap(wire -> WireEnum.find(EarningsTiming.values(), wire))
                .map(timing -> timing == EarningsTiming.EXACT
                                && (isEstimate || isMidnight(time, ZoneOffset.UTC) || isMidnight(time, ZONE))
                        ? EarningsTiming.UNKNOWN : timing);
    }

    private static boolean isMidnight(Instant time, ZoneId zone) {
        return time.atZone(zone).toLocalTime().equals(LocalTime.MIDNIGHT);
    }

    private static Optional<String> period(Map<String, JsonNode> row) {
        return symbol(row).flatMap(symbol -> text(row, "fiscalyear")
                .flatMap(year -> text(row, "quarter").map(quarter -> symbol + " " + year + " " + quarter)));
    }

    private static JsonNode cell(Map<String, JsonNode> row, String column) {
        return row.getOrDefault(column, MissingNode.getInstance());
    }

    private static Optional<String> text(Map<String, JsonNode> row, String column) {
        JsonNode cell = cell(row, column);
        return cell.isValueNode() && !cell.isNull() ? Optional.of(cell.asString().strip()).filter(s -> !s.isEmpty()) : Optional.empty();
    }

    private static Optional<BigDecimal> decimal(Map<String, JsonNode> row, String column) {
        return number(row, column, JsonValues::toDecimal);
    }

    private static Optional<Integer> integer(Map<String, JsonNode> row, String column) {
        return number(row, column, JsonValues::toInt);
    }

    /** Empty for a cell that is no number: every number here is optional, so it costs neither the row nor the call. */
    private static <N> Optional<N> number(Map<String, JsonNode> row, String column, Function<JsonNode, N> read) {
        JsonNode cell = cell(row, column);
        if (text(row, column).isEmpty() || JsonValues.isNotFinite(cell)) {
            return Optional.empty();
        }
        try {
            return Optional.of(read.apply(cell));
        } catch (NumberFormatException e) {
            LOG.atDebug().addKeyValue("column", column).log("Unparseable calendar number \"{}\" in {}; left out", cell.asString(), column);
            return Optional.empty();
        }
    }

    private static void logDropped(int dropped, String what, int total) {
        if (dropped > 0) {
            LOG.atDebug().addKeyValue("dropped", dropped).addKeyValue("total", total)
                    .log("Dropped {} of {} {} events without a symbol, a time or a known kind", dropped, total, what);
        }
    }
}
