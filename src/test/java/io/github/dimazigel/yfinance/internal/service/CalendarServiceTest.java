package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.calendar.SplitEvent;
import io.github.dimazigel.yfinance.enums.EarningsTiming;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.CalendarApi;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class CalendarServiceTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Symbol AAPL = Symbol.of("AAPL");
    private static final Instant FROM = Instant.parse("2026-06-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2027-07-01T00:00:00Z");

    private MockWebServer server;
    private CalendarService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new CalendarService(Fixtures.api(server, CalendarApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    // ---- one symbol

    @Test
    void readsACompanysWholeHistoryAndItsNextDateInOneRequest() throws Exception {
        server.enqueue(Fixtures.jsonResponse("calendar/earnings_AAPL.json"));

        List<EarningsEvent> events = service.earnings(AAPL);

        assertThat(events).hasSize(113).isSortedAccordingTo(Comparator.comparing(EarningsEvent::time));
        assertThat(events.getFirst().time()).isEqualTo("1999-01-13T22:44:00Z");
        assertThat(events.get(111)).isEqualTo(new EarningsEvent(
                AAPL, Optional.of("Apple Inc."), Optional.of("us"),
                Instant.parse("2026-11-02T21:30:00Z"), Optional.of(EarningsTiming.EXACT), false,
                Optional.of(2026), Optional.of("Q4"),
                Optional.of(new BigDecimal("1.98")), Optional.of(new BigDecimal("2.1")), Optional.of(new BigDecimal("0.058"))));
        EarningsEvent next = events.getLast();
        assertThat(next.time()).isEqualTo("2027-01-28T21:00:00Z");
        assertThat(next.timing()).contains(EarningsTiming.AFTER_CLOSE);
        assertThat(next.isEstimate()).isTrue();
        assertThat(next.epsEstimate()).contains(new BigDecimal("2.92"));
        assertThat(next.epsActual()).isEmpty();
        assertThat(next.epsSurprise()).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);

        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/v1/finance/visualization?lang=en-US&region=US");
        assertThat(MAPPER.readTree(request.getBody().readUtf8())).isEqualTo(MAPPER.readTree("""
                {
                  "sortType": "ASC",
                  "entityIdType": "sp_earnings",
                  "sortField": "startdatetime",
                  "includeFields": [
                    "ticker",
                    "companyshortname",
                    "region",
                    "eventtype",
                    "startdatetime",
                    "startdatetimetype",
                    "dateisestimate",
                    "epsestimate",
                    "epsactual",
                    "epssurprisepct",
                    "fiscalyear",
                    "quarter"
                  ],
                  "size": 250,
                  "offset": 0,
                  "query": {
                    "operator": "OR",
                    "operands": [
                      {
                        "operator": "EQ",
                        "operands": ["ticker", "AAPL"]
                      }
                    ]
                  }
                }
                """));
    }

    @Test
    void aSymbolWithoutEventsIsAnEmptyList() {
        server.enqueue(Fixtures.jsonResponse("calendar/earnings_unknown.json"));

        assertThat(service.earnings(Symbol.of("NO_SUCH_SYMBOL_XYZ"))).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    // ---- many symbols

    @Test
    void answersEverySymbolInInputOrderFromOneRequest() throws Exception {
        server.enqueue(Fixtures.jsonResponse("calendar/earnings_multi.json"));

        var batch = service.earnings(symbols("VOD.L", "AAPL", "SPY", "1299.HK", "TTE.PA", "RELIANCE.NS", "AAPL"), FROM, TO);

        assertThat(batch.outcomes()).extracting(o -> o.symbol().value())
                .containsExactly("VOD.L", "AAPL", "SPY", "1299.HK", "TTE.PA", "RELIANCE.NS", "AAPL");
        assertThat(batch.allOk()).isTrue();
        assertThat(batch.values()).extracting(List::size).containsExactly(1, 3, 0, 2, 3, 3, 3);
        List<EarningsEvent> tte = batch.get(Symbol.of("TTE.PA")).orElseThrow().orElseThrow();
        assertThat(tte.getLast().epsSurprise()).as("Yahoo's 0 before a report").isEmpty();
        assertThat(tte.getFirst().epsSurprise()).contains(new BigDecimal("-0.0109"));
        EarningsEvent aia = batch.get(Symbol.of("1299.HK")).orElseThrow().orElseThrow().getFirst();
        assertThat(aia.fiscalPeriod()).contains("H1");
        assertThat(aia.timing()).contains(EarningsTiming.UNKNOWN);
        assertThat(aia.epsEstimate()).isEmpty();

        JsonNode query = MAPPER.readTree(server.takeRequest().getBody().readUtf8()).path("query");
        assertThat(query.path("operator").asString()).as("Yahoo refuses a nested AND").isEqualTo("AND");
        assertThat(query.path("operands").path(0).path("operands")).as("a repeated symbol is asked once").hasSize(6);
        assertThat(query.path("operands").path(1)).isEqualTo(MAPPER.readTree("""
                {
                  "operator": "GTE",
                  "operands": ["startdatetime", "2026-06-01T00:00:00Z"]
                }
                """));
        assertThat(query.path("operands").path(2)).isEqualTo(MAPPER.readTree("""
                {
                  "operator": "LT",
                  "operands": ["startdatetime", "2027-07-01T00:00:00Z"]
                }
                """));
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void aFailedChunkFailsOnlyItsOwnSymbols() throws Exception {
        List<Symbol> symbols = IntStream.range(0, CalendarService.CHUNK + 1).mapToObj(i -> Symbol.of("S" + i)).toList();
        server.enqueue(json("""
                {
                  "finance": {
                    "result": null,
                    "error": {
                      "code": "Bad Request",
                      "description": "Too many operators"
                    }
                  }
                }
                """).setResponseCode(400));
        server.enqueue(table(1, row("S200", "2026-07-01T20:00:00.000Z", "ERA", "Q1")));

        var batch = service.earnings(symbols, FROM, TO);

        assertThat(batch.failed()).hasSize(200).allSatisfy(f -> assertThat(f.error()).isInstanceOf(YFHttpException.class));
        assertThat(batch.outcomes().getLast()).isInstanceOfSatisfying(Outcome.Ok.class,
                ok -> assertThat((List<?>) ok.value()).hasSize(1));
        assertThat(MAPPER.readTree(server.takeRequest().getBody().readUtf8()).path("query").path("operands").path(0).path("operands"))
                .hasSize(200);
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void noSymbolsMakeNoRequestAndABadRangeIsRefused() {
        assertThat(service.earnings(List.of(), FROM, TO).outcomes()).isEmpty();
        assertThatThrownBy(() -> service.earnings(List.of(AAPL), FROM, FROM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.earningsCalendar(TO, FROM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.splitCalendar(LocalDate.EPOCH, LocalDate.EPOCH)).isInstanceOf(IllegalArgumentException.class);
        assertThat(server.getRequestCount()).isZero();
    }

    // ---- the calendars

    @Test
    void anAnnouncedDateGivesWayToItsReport() {
        server.enqueue(Fixtures.jsonResponse("calendar/earnings_day.json"));

        try (var log = LogCapture.ofLibrary()) {
            var events = service.earningsCalendar(Instant.parse("2026-04-15T15:00:00Z"), Instant.parse("2026-04-15T21:00:00Z"));

            // WINA's date stands after its report, FSI's and JBHT's before; GSBC reported outside the range.
            for (String symbol : List.of("WINA", "FSI", "JBHT")) {
                assertThat(events).filteredOn(e -> e.symbol().value().equals(symbol)).singleElement()
                        .satisfies(e -> assertThat(e.epsActual()).isPresent());
            }
            assertThat(events).filteredOn(e -> e.symbol().value().equals("GSBC")).singleElement()
                    .satisfies(e -> assertThat(e.epsActual()).isEmpty());
            assertThat(events).hasSize(79);
            assertThat(log.messages(Level.DEBUG)).contains("Dropped 5 announced earnings date(s) whose report is listed too");
        }
    }

    @Test
    void anotherPeriodsDateAndTwoReportsAtOnceAreKept() {
        server.enqueue(table(4,
                row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q1"),
                row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q2"),
                row("A", "2026-10-01T20:00:00.000Z", "EAD", "Q3"),
                row("B", "2026-10-01T20:00:00.000Z", "EAD", "Q1")));

        assertThat(service.earningsCalendar(FROM, TO)).hasSize(4);
    }

    @Test
    void aZeroSurpriseCountsOnlyWhenTheEstimateWasMet() {
        server.enqueue(table(4, """
                ["MET",  null, null, "ERA", "2026-07-01T20:00:00.000Z", "TAS", false, 1.5,   1.50, 0, "2026", "Q1"],
                ["NONE", null, null, "ERA", "2026-07-01T20:00:00.000Z", "TAS", false, 0.0,   0.03, 0, "2026", "Q1"],
                ["ZERO", null, null, "ERA", "2026-07-01T20:00:00.000Z", "TAS", false, 0.0,   0.0,  0, "2026", "Q1"],
                ["NEW",  "",   null, "ERA", "2026-07-01T20:00:00.000Z", "XXX", false, "NaN", 0.03, 0, null,   null]
                """));

        var events = service.earningsCalendar(FROM, TO);

        assertThat(events.get(0).epsSurprise()).hasValueSatisfying(s -> assertThat(s).isZero());
        assertThat(events.get(1).epsSurprise()).isEmpty();
        assertThat(events.get(1).epsEstimate()).contains(new BigDecimal("0.0"));
        assertThat(events.get(2).epsSurprise()).as("no telling a met estimate of 0 from no estimate").isEmpty();
        assertThat(events.get(3).timing()).as("a kind Yahoo may add").isEmpty();
        assertThat(events.get(3).companyName()).isEmpty();
        assertThat(events.get(3).epsEstimate()).isEmpty();
        assertThat(events.get(3).fiscalYear()).isEmpty();
    }

    @Test
    void anExactMidnightIsADateWithoutATime() {
        server.enqueue(table(6,
                row("UTC", "2026-07-01T00:00:00.000Z", "ERA", "Q1"),      // NVO's 2025-02-05
                row("SUMMER", "2026-07-01T04:00:00.000Z", "ERA", "Q1"),   // midnight in New York
                row("WINTER", "2026-12-01T05:00:00.000Z", "ERA", "Q1"),
                row("NOT1", "2026-07-01T05:00:00.000Z", "ERA", "Q1"),     // 01:00 in New York
                row("NOT2", "2026-12-01T04:00:00.000Z", "ERA", "Q1"),
                row("NOT3", "2026-07-01T00:00:01.000Z", "ERA", "Q1")));

        var events = service.earningsCalendar(FROM, TO);

        assertThat(events).filteredOn(e -> e.timing().orElseThrow() == EarningsTiming.UNKNOWN)
                .extracting(e -> e.symbol().value()).containsExactly("UTC", "SUMMER", "WINTER");
        assertThat(events).filteredOn(e -> e.timing().orElseThrow() == EarningsTiming.EXACT)
                .extracting(e -> e.symbol().value()).containsExactly("NOT3", "NOT1", "NOT2");
    }

    @Test
    void theTimeOfAnEstimatedDateIsNotExact() {   // WINA's: expected at 19:00, reported at 15:19
        String wina = row("WINA", "2026-07-01T19:00:00.000Z", "EAD", "Q1");
        server.enqueue(table(2, wina.replace("false", "true"), row("SURE", "2026-07-01T19:00:00.000Z", "EAD", "Q1")));

        assertThat(service.earningsCalendar(FROM, TO)).extracting(e -> e.timing().orElseThrow())
                .containsExactly(EarningsTiming.UNKNOWN, EarningsTiming.EXACT);
    }

    @Test
    void aCellThatIsNoNumberCostsOnlyItself() {
        server.enqueue(table(1, """
                ["A", null, null, "ERA", "2026-07-01T20:00:00.000Z", "TAS", false, "N/A", "1.5", 3, "FY2026", "Q1"]
                """));

        assertThat(service.earningsCalendar(FROM, TO)).singleElement().satisfies(e -> {
            assertThat(e.epsEstimate()).isEmpty();
            assertThat(e.epsActual()).contains(new BigDecimal("1.5"));
            assertThat(e.epsSurprise()).isEmpty();
            assertThat(e.fiscalYear()).isEmpty();
        });
    }

    @Test
    void rowsThatAreNoEventAreDroppedAndCounted() {
        server.enqueue(table(5,
                row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q1"),
                row("A", "2026-07-02T20:00:00.000Z", "CALL", "Q1"),
                row("", "2026-07-02T20:00:00.000Z", "ERA", "Q1"),
                row("A", "soon", "ERA", "Q1"),
                """
                ["B", null, null, "ERA", "2026-07-01T20:00:00.000Z", "TAS", null, 1, 1, 0, "2026", "Q1"]
                """));

        try (var log = LogCapture.ofLibrary()) {
            assertThat(service.earningsCalendar(FROM, TO)).hasSize(1);
            assertThat(log.messages(Level.DEBUG))
                    .contains("Dropped 4 of 5 earnings events without a symbol, a time or a known kind");
        }
    }

    @Test
    void readsSplitsByTheirNewYorkDate() throws Exception {
        server.enqueue(Fixtures.jsonResponse("calendar/splits_days.json"));

        var splits = service.splitCalendar(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 5));

        assertThat(splits).hasSize(27);
        assertThat(splits).contains(
                new SplitEvent(Symbol.of("BJDX"), Optional.of("Bluejay Diagnostics Inc"), LocalDate.of(2026, 11, 3),
                        Optional.of(new SplitEvent.Ratio(BigDecimal.ONE, BigDecimal.valueOf(4)))),
                new SplitEvent(Symbol.of("CONCORDBIO.NS"), Optional.of("Concord Biotech Ltd"), LocalDate.of(2026, 11, 4),
                        Optional.of(new SplitEvent.Ratio(BigDecimal.TWO, BigDecimal.ONE))));
        assertThat(splits).filteredOn(s -> List.of("9553.SR", "SCCO").contains(s.symbol().value()))
                .as("1 to 0 and 1 to 1: the ratio is lost, the event is not").hasSize(2)
                .allSatisfy(s -> assertThat(s.ratio()).isEmpty());

        JsonNode body = MAPPER.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(body.path("entityIdType").asString()).isEqualTo("splits");
        // New York leaves summer time on 1 November 2026: midnight is 05:00 UTC.
        assertThat(body.path("query").path("operands").path(0).path("operands").path(1).asString()).isEqualTo("2026-11-03T05:00:00Z");
        assertThat(body.path("query").path("operands").path(1).path("operands").path(1).asString()).isEqualTo("2026-11-05T05:00:00Z");
    }

    // ---- answers that must not pass for the one asked for

    @Test
    void aRowNobodyAskedForMeansYahooIgnoredTheFilter() {
        server.enqueue(table(700_000, row("MSFT", "2026-07-01T20:00:00.000Z", "ERA", "Q1")));
        assertThatThrownBy(() -> service.earnings(AAPL)).isInstanceOf(YFDataException.class).hasMessageContaining("MSFT");

        server.enqueue(table(700_000, row("A", "2026-05-31T23:59:59.000Z", "ERA", "Q1")));
        assertThatThrownBy(() -> service.earningsCalendar(FROM, TO)).isInstanceOf(YFDataException.class);

        server.enqueue(table(700_000, row("A", "2027-07-01T00:00:00.000Z", "ERA", "Q1")));
        assertThatThrownBy(() -> service.earningsCalendar(FROM, TO)).as("the end is exclusive").isInstanceOf(YFDataException.class);
        assertThat(server.getRequestCount()).as("the rest of the table is not read").isEqualTo(3);
    }

    @Test
    void anAnswerWithoutTheTableIsMalformed() {
        String noTable = """
                {
                  "finance": {
                    "result": [
                      {
                        "total": 0,
                        "documents": []
                      }
                    ]
                  }
                }
                """;
        String oneColumn = """
                {
                  "finance": {
                    "result": [
                      {
                        "total": 0,
                        "documents": [
                          {
                            "columns": [
                              {
                                "id": "ticker"
                              }
                            ],
                            "rows": []
                          }
                        ]
                      }
                    ]
                  }
                }
                """;
        String error = """
                {
                  "finance": {
                    "result": null,
                    "error": {
                      "code": "X",
                      "description": "broken"
                    }
                  }
                }
                """;
        for (String body : List.of("{}", noTable, oneColumn, error)) {
            server.enqueue(json(body));
            assertThatThrownBy(() -> service.earnings(AAPL)).as(body).isInstanceOf(YFDataException.class);
        }
    }

    // ---- paging

    @Test
    void readsEveryRowOnceWhenThereAreMoreThanPagingReaches() {
        // 23 events, three at each moment, pages of 2 and a depth of 8: every round ends inside a moment.
        var market = new Market(IntStream.range(0, 23)
                .mapToObj(i -> row("S" + i, "2026-07-%02dT20:00:00.000Z".formatted(1 + i / 3), "ERA", "Q1")).toList(), 8);
        server.setDispatcher(market);
        service = new CalendarService(Fixtures.api(server, CalendarApi.class), 2, 8);

        assertThat(service.earningsCalendar(FROM, TO)).extracting(e -> e.symbol().value())
                .containsExactlyElementsOf(IntStream.range(0, 23).mapToObj(i -> "S" + i).toList());
        assertThat(market.deepest).as("never past the depth, where Yahoo repeats itself").isEqualTo(6);
    }

    @Test
    void moreEventsAtOneMomentThanPagingReachesIsAnErrorNotALoop() {
        server.setDispatcher(new Market(IntStream.range(0, 20)
                .mapToObj(i -> row("S" + i, "2026-07-01T20:00:00.000Z", "ERA", "Q1")).toList(), 8));
        service = new CalendarService(Fixtures.api(server, CalendarApi.class), 2, 8);

        assertThatThrownBy(() -> service.earningsCalendar(FROM, TO)).isInstanceOf(YFDataException.class)
                .hasMessageContaining("more than 8 events at 2026-07-01T20:00:00Z");
        assertThat(server.getRequestCount()).isEqualTo(8);
    }

    @Test
    void exactlyAsManyRowsAsPagingReachesNeedNoSecondRound() {
        server.setDispatcher(new Market(IntStream.range(0, 8)
                .mapToObj(i -> row("S" + i, "2026-07-01T20:00:00.000Z", "ERA", "Q1")).toList(), 8));
        service = new CalendarService(Fixtures.api(server, CalendarApi.class), 2, 8);

        assertThat(service.earningsCalendar(FROM, TO)).hasSize(8);
        assertThat(server.getRequestCount()).isEqualTo(4);
    }

    @Test
    void pagesThatEndShortOfTheTotalAreReadAgainThenRefused() {
        for (int reading = 0; reading <= CalendarService.REREADS; reading++) {
            server.enqueue(table(600, row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q1")));
            server.enqueue(table(600));
        }

        assertThatThrownBy(() -> service.earningsCalendar(FROM, TO)).isInstanceOf(YFDataException.class)
                .hasMessageContaining("leaving out 599");
        assertThat(server.getRequestCount()).isEqualTo(6);
    }

    @Test
    void aRowLeftOutBetweenTwoPagesIsFoundByReadingAgain() {
        service = new CalendarService(Fixtures.api(server, CalendarApi.class), 2, 8);
        String a = row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q1");
        String b = row("B", "2026-07-01T20:00:00.000Z", "ERA", "Q1");
        String c = row("C", "2026-07-01T20:00:00.000Z", "ERA", "Q1");
        String d = row("D", "2026-07-02T20:00:00.000Z", "ERA", "Q1");
        server.enqueue(table(4, a, b));
        server.enqueue(table(4, b, d));   // one moment, another order: B again, C nowhere
        server.enqueue(table(4, a, c));
        server.enqueue(table(4, b, d));

        assertThat(service.earningsCalendar(FROM, TO)).extracting(e -> e.symbol().value())
                .containsExactlyInAnyOrder("A", "B", "C", "D").endsWith("D");
        assertThat(server.getRequestCount()).isEqualTo(4);
    }

    @Test
    void aRowYahooListsTwiceIsOneEventAndNothingIsMissing() {
        String a = row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q1");
        server.enqueue(table(2, a, a));

        assertThat(service.earningsCalendar(FROM, TO)).hasSize(1);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void anEventUpdatedBetweenTwoRoundsIsReturnedOnceAsLastRead() {
        service = new CalendarService(Fixtures.api(server, CalendarApi.class), 2, 2);
        String before = row("B", "2026-07-02T20:00:00.000Z", "EAD", "Q1");
        server.enqueue(table(3, row("A", "2026-07-01T20:00:00.000Z", "ERA", "Q1"), before));
        server.enqueue(table(2, before.replace(", 1, 2, 100,", ", 1.21, null, null,"), row("C", "2026-07-03T20:00:00.000Z", "ERA", "Q1")));

        var events = service.earningsCalendar(FROM, TO);

        assertThat(events).extracting(e -> e.symbol().value()).containsExactly("A", "B", "C");
        assertThat(events.get(1).epsEstimate()).contains(new BigDecimal("1.21"));
    }

    @Test
    void anAnswerWithoutATotalIsRefused() {
        ObjectNode answer = (ObjectNode) MAPPER.readTree(Fixtures.load("calendar/earnings_unknown.json"));
        ((ObjectNode) answer.path("finance").path("result").path(0)).remove("total");
        server.enqueue(json(MAPPER.writeValueAsString(answer)));

        assertThatThrownBy(() -> service.earnings(AAPL)).isInstanceOf(YFDataException.class).hasMessageContaining("no total");
    }

    @Test
    void anUnusableReportDoesNotReplaceItsAnnouncedDate() {
        server.enqueue(table(2, row("A", "2026-07-01T20:00:00.000Z", "EAD", "Q1"),
                row("A", "2026-07-01T20:05:00.000Z", "ERA", "Q1").replace("false", "null")));

        assertThat(service.earningsCalendar(FROM, TO)).singleElement()
                .satisfies(e -> assertThat(e.time()).isEqualTo("2026-07-01T20:00:00Z"));
    }

    /** Serves {@code rows} as Yahoo does: from the lower bound, a page at a time, the last reachable page for any deeper offset. */
    private static final class Market extends Dispatcher {
        private final List<String> rows;
        private final int depth;
        private volatile int deepest;

        Market(List<String> rows, int depth) {
            this.rows = rows;
            this.depth = depth;
        }

        @Override
        public MockResponse dispatch(RecordedRequest request) {
            JsonNode body = MAPPER.readTree(request.getBody().readUtf8());
            Instant from = Instant.parse(body.path("query").path("operands").path(0).path("operands").path(1).asString());
            int size = body.path("size").asInt();
            deepest = Math.max(deepest, body.path("offset").asInt());
            int offset = Math.min(body.path("offset").asInt(), depth - size);
            var matching = new ArrayList<>(rows);
            matching.removeIf(row -> Instant.parse(MAPPER.readTree(row).path(4).asString()).isBefore(from));
            return table(matching.size(), matching.subList(Math.min(offset, matching.size()), Math.min(offset + size, matching.size()))
                    .toArray(String[]::new));
        }
    }

    private static List<Symbol> symbols(String... values) {
        return List.of(values).stream().map(Symbol::of).toList();
    }

    private static String row(String symbol, String time, String kind, String quarter) {
        return """
                ["%s", "Name", "us", "%s", "%s", "TAS", false, 1, 2, 100, "2026", "%s"]""".formatted(symbol, kind, time, quarter);
    }

    /** The recorded answer without events, its table filled with {@code rows}: one array each, in the order of its columns. */
    private static MockResponse table(int total, String... rows) {
        JsonNode answer = MAPPER.readTree(Fixtures.load("calendar/earnings_unknown.json"));
        ObjectNode result = (ObjectNode) answer.path("finance").path("result").path(0);
        result.put("total", total);
        ((ObjectNode) result.path("documents").path(0)).set("rows", MAPPER.readTree("[" + String.join(",", rows) + "]"));
        return json(MAPPER.writeValueAsString(answer));
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }
}
