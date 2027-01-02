package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.batch.Batch;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.calendar.SplitEvent;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.internal.api.CalendarApi;
import io.github.dimazigel.yfinance.internal.dto.calendar.CalendarRequest;
import io.github.dimazigel.yfinance.internal.mapper.CalendarMapper;
import io.github.dimazigel.yfinance.logging.LogContext;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import tools.jackson.databind.JsonNode;

/**
 * Yahoo's calendars ({@code yf.Calendars} parity), and one company's earnings dates
 * ({@code get_earnings_dates}) from the same table: the {@code earnings} table Python asks for the
 * latter stopped in mid-2025.
 *
 * <p>Yahoo ignores a condition it does not understand and answers the whole table, hundreds of
 * thousands of rows, so every row is checked against what was asked, and a stranger fails the call.
 */
public final class CalendarService {

    /** Symbols per request: Yahoo answered 250 and refused 500 ("Too many operators"). */
    static final int CHUNK = 200;

    /** The largest page Yahoo serves. */
    static final int PAGE_SIZE = 250;

    /** Where paging stops: an offset past it answers the last page before it again. */
    static final int MAX_DEPTH = 10_000;

    /** How often a round that came back short is read again before the call fails. */
    static final int REREADS = 2;

    private static final String EARNINGS = "sp_earnings";
    private static final String SPLITS = "splits";

    private static final Logger LOG = LoggerFactory.getLogger(CalendarService.class);

    private final CalendarApi api;
    private final int pageSize;
    private final int maxDepth;

    public CalendarService(CalendarApi api) {
        this(api, PAGE_SIZE, MAX_DEPTH);
    }

    CalendarService(CalendarApi api, int pageSize, int maxDepth) {
        this.api = Objects.requireNonNull(api, "api");
        this.pageSize = pageSize;
        this.maxDepth = maxDepth;
    }

    /** All the events Yahoo has of one symbol, oldest first; empty for a symbol without any, an unknown one included. */
    public List<EarningsEvent> earnings(Symbol symbol) {
        try (var ignored = LogContext.scope("earnings", symbol)) {
            return CalendarMapper.toEarnings(fetch(EARNINGS, CalendarMapper.EARNINGS_FIELDS, Set.of(symbol), null, null));
        }
    }

    /** The events of each symbol in {@code [from, to)}, oldest first; a failed request fails the symbols it asked for. */
    public Batch<List<EarningsEvent>> earnings(List<Symbol> symbols, Instant from, Instant to) {
        requireRange(from.isBefore(to), from, to);
        if (symbols.isEmpty()) {
            return new Batch<>(List.of());
        }
        try (var ignored = LogContext.scope("earnings", symbols)) {
            var events = new HashMap<Symbol, List<EarningsEvent>>();
            var failures = new HashMap<Symbol, YFinanceException>();
            List<Symbol> distinct = symbols.stream().distinct().toList();
            for (int i = 0; i < distinct.size(); i += CHUNK) {
                List<Symbol> chunk = distinct.subList(i, Math.min(i + CHUNK, distinct.size()));
                try {
                    events.putAll(CalendarMapper.toEarnings(
                                    fetch(EARNINGS, CalendarMapper.EARNINGS_FIELDS, new LinkedHashSet<>(chunk), from, to))
                            .stream().collect(Collectors.groupingBy(EarningsEvent::symbol)));
                } catch (YFinanceException e) {
                    LOG.atDebug().addKeyValue("symbols", chunk.size())
                            .log("earnings chunk of {} symbols failed: {}", chunk.size(), e.getMessage());
                    chunk.forEach(symbol -> failures.put(symbol, e));
                }
            }
            var outcomes = new ArrayList<Outcome<List<EarningsEvent>>>(symbols.size());
            for (Symbol symbol : symbols) {
                YFinanceException failure = failures.get(symbol);
                outcomes.add(failure != null
                        ? Outcome.failed(symbol, failure)
                        : Outcome.ok(symbol, List.copyOf(events.getOrDefault(symbol, List.of()))));
            }
            var batch = new Batch<>(outcomes);
            LOG.atLevel(batch.size() > 1 ? Level.INFO : Level.DEBUG).log("earnings: {}", batch.summary());
            return batch;
        }
    }

    /** Every company's events in {@code [from, to)}, oldest first. */
    public List<EarningsEvent> earningsCalendar(Instant from, Instant to) {
        requireRange(from.isBefore(to), from, to);
        try (var ignored = LogContext.scope("earnings")) {
            return CalendarMapper.toEarnings(fetch(EARNINGS, CalendarMapper.EARNINGS_FIELDS, Set.of(), from, to));
        }
    }

    /** Every split taking effect in {@code [from, to)}, oldest first. */
    public List<SplitEvent> splitCalendar(LocalDate from, LocalDate to) {
        requireRange(from.isBefore(to), from, to);
        try (var ignored = LogContext.scope("splits")) {
            return CalendarMapper.toSplits(fetch(SPLITS, CalendarMapper.SPLIT_FIELDS, Set.of(),
                    from.atStartOfDay(CalendarMapper.ZONE).toInstant(), to.atStartOfDay(CalendarMapper.ZONE).toInstant()));
        }
    }

    private static void requireRange(boolean ordered, Object from, Object to) {
        if (!ordered) {
            throw new IllegalArgumentException("from must be before to, was " + from + " and " + to);
        }
    }

    /**
     * Every matching row, oldest first, each once. Where paging ends short of the last match, the next round
     * starts at the last row's time; the rows of that moment come again and are recognised by their key.
     *
     * @param symbols the listings wanted; empty for all
     */
    private Collection<Map<String, JsonNode>> fetch(
            String calendar, List<String> fields, Set<Symbol> symbols, @Nullable Instant from, @Nullable Instant to) {
        var rows = new LinkedHashMap<List<JsonNode>, Map<String, JsonNode>>();
        Instant start = from;
        while (true) {
            var round = new Round();
            for (int reading = 0; reading == 0 || round.missing > 0; reading++) {
                if (reading > REREADS) {
                    throw new YFDataException("Yahoo's " + calendar + " calendar kept leaving out " + round.missing
                            + " of the events it counts from " + start + " on");
                }
                read(round, calendar, fields, symbols, start, to);
            }
            rows.putAll(round.rows);
            if (round.complete) {
                return rows.values().stream()
                        .sorted(Comparator.comparing(row -> CalendarMapper.time(row).orElse(Instant.MIN))).toList();
            }
            if (Objects.equals(round.last, start)) {
                throw new YFDataException("Yahoo's " + calendar + " calendar has more than " + maxDepth + " events at " + start);
            }
            start = round.last;
        }
    }

    /** The rows from one lower bound as far as paging reaches. */
    private static final class Round {
        private final Map<List<JsonNode>, Map<String, JsonNode>> rows = new LinkedHashMap<>();
        private @Nullable Instant last;
        /** Whether the last match was reached, not only the end of paging. */
        private boolean complete;
        /** How many rows the pages should have held but did not. */
        private int missing;
    }

    /**
     * Reads the round's pages, adding to what an earlier reading found. Rows of one moment have no order of their own,
     * so Yahoo may repeat one on the next page and leave out another; the count tells.
     */
    private void read(Round round, String calendar, List<String> fields, Set<Symbol> symbols,
            @Nullable Instant start, @Nullable Instant to) {
        int offset = 0;
        int twins = 0;
        int total = 0;
        boolean ended = false;
        while (!ended && offset + pageSize <= maxDepth) {
            CalendarMapper.Page page = CalendarMapper.toPage(api.events(new CalendarRequest(
                    "ASC", calendar, CalendarMapper.TIME, fields, pageSize, offset, query(symbols, start, to))), fields);
            var keys = new HashSet<List<JsonNode>>();
            for (var row : page.rows()) {
                requireAsked(row, symbols, start, to);
                List<JsonNode> key = CalendarMapper.key(row);
                if (!keys.add(key)) {
                    twins++;   // twice on one page: Yahoo lists it twice, nothing is missing
                }
                round.rows.put(key, row);
                round.last = CalendarMapper.time(row).orElse(round.last);
            }
            offset += page.rows().size();
            total = page.total();
            ended = page.rows().isEmpty() || offset >= total;
        }
        round.complete = ended;
        round.missing = (ended ? total : offset) - twins - round.rows.size();
    }

    private static void requireAsked(
            Map<String, JsonNode> row, Set<Symbol> symbols, @Nullable Instant from, @Nullable Instant to) {
        boolean asked = (symbols.isEmpty() || CalendarMapper.symbol(row).map(symbols::contains).orElse(true))
                && CalendarMapper.time(row).map(time -> (from == null || !time.isBefore(from)) && (to == null || time.isBefore(to)))
                        .orElse(true);
        if (!asked) {
            throw new YFDataException("Yahoo ignored the calendar's filter: it answered " + CalendarMapper.symbol(row).orElse(null)
                    + " at " + CalendarMapper.time(row).orElse(null));
        }
    }

    /** The conditions, joined by one flat {@code AND}: Yahoo refuses a nested one. */
    private static Map<String, Object> query(Set<Symbol> symbols, @Nullable Instant from, @Nullable Instant to) {
        var conditions = new ArrayList<Map<String, Object>>();
        if (!symbols.isEmpty()) {
            conditions.add(condition("OR", symbols.stream()
                    .map(symbol -> condition("EQ", List.of(CalendarMapper.TICKER, symbol.value()))).toList()));
        }
        if (from != null) {
            conditions.add(condition("GTE", List.of(CalendarMapper.TIME, from.toString())));
        }
        if (to != null) {
            conditions.add(condition("LT", List.of(CalendarMapper.TIME, to.toString())));
        }
        return conditions.size() == 1 ? conditions.getFirst() : condition("AND", conditions);
    }

    private static Map<String, Object> condition(String operator, List<?> operands) {
        return Map.of("operator", operator, "operands", operands);
    }
}
