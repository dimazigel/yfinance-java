package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import io.github.dimazigel.yfinance.testsupport.Captures;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import okhttp3.HttpUrl;
import okhttp3.Request;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records the chart answers C1-C15 of the 2.0 design (spec D19) with their HTTP status under
 * src/test/resources/fixtures/chart, as {@code <case>.<status>.json} ({@code .html} when Yahoo answers
 * markup). Run on demand ({@code --rerun}: Gradle does not track the environment as a test input):
 * {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --rerun --tests '*CaptureChartFixtures*'};
 * {@code CAPTURE_ONLY=max-range-1d,max-period-1d} limits the run to the named cases. The
 * {@code open-session-*} cases (the live row of yfinance#3013 while the US session is open) are
 * recorded only when {@code CAPTURE_ONLY} names one of them, and fail outside the regular session;
 * the {@code closed-session-*} cases (the live row between two sessions, when the coarse bar may not
 * hold the completed session yet) likewise, and fail during it.
 * Paced through
 * the library's client; never use raw curl against Yahoo.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureChartFixtures {

    /**
     * C1's symbol: roughly 7-15 years of daily history whose {@code range=max&interval=1d} answer is
     * not daily. Candidates from ztrade's 2026-11-27 run, in order: WHLR, CAN, SITM.
     */
    static final String COARSE_SYMBOL = "WHLR";

    /** C2's symbol: C1's, as long as it has paid a dividend and had a split. */
    static final String EVENTS_SYMBOL = COARSE_SYMBOL;

    /**
     * C11 takes the weekend this many weeks before the last completed one. The last completed weekend
     * (2026-11-28/29) answered one bar, Friday's latest session, which Yahoo appends to a window that
     * follows it; one week earlier answered the empty window C11 records.
     */
    static final int C11_WEEKS_BACK = 1;

    /** D1's intraday lookback caps, as C4 tests them (at the cap, and 2 days over it). */
    static final Map<String, Duration> CAPS = caps();

    private static final String CHART = "https://query1.finance.yahoo.com/v8/finance/chart/";
    private static final String EVENTS = "div,splits,capitalGains";
    private static final long EARLIEST = -2_208_988_800L; // 1900-01-01T00:00:00Z
    private static final List<String> COARSE = List.of("5d", "1wk", "1mo", "3mo");
    private static final String OPEN_SESSION = "open-session-";
    private static final String CLOSED_SESSION = "closed-session-";
    private static final String NO_CLOSE = "no-close-";
    private static final String WINDOW = "window-";
    private static final String CME = "cme-";
    private static final String ODD = "odd-";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** One case: its id, its request (built at send time, so {@code now} is the request's own), its check. */
    record Case(String id, Function<Instant, HttpUrl> url, Consumer<JsonNode> check) {

        Case(String id, Function<Instant, HttpUrl> url) {
            this(id, url, body -> {});
        }
    }

    @TestFactory
    Stream<DynamicTest> capture() {
        var client = YahooClientFactory.apiClient(EndpointConfig.production());
        var out = Path.of("src/test/resources/fixtures/chart");
        List<String> only = CaptureFiles.only();
        return cases().stream()
                .filter(c -> only.isEmpty() || only.contains(c.id()))
                .map(c -> DynamicTest.dynamicTest(c.id(), () -> {
                    HttpUrl url = c.url().apply(Instant.now());
                    var answer = CaptureFiles.fetch(client, new Request.Builder().url(url).build());
                    Path file = CaptureFiles.write(out, c.id(), answer);
                    JsonNode body = answer.isJson() ? JSON.readTree(answer.body()) : JSON.missingNode();
                    System.out.printf("%s %s -> %s (%s)%n", c.id(), url, file.getFileName(), summary(body));
                    Thread.sleep(500);
                    c.check().accept(body);
                }));
    }

    static List<Case> cases() {
        var cases = new ArrayList<Case>();
        // C1, C2, C12, C3
        cases.add(new Case("max-range-1d", now -> ranged(COARSE_SYMBOL, "max", "1d"), CaptureChartFixtures::isCoarse));
        cases.add(new Case("max-period-1d", now -> sinceEarliest(EVENTS_SYMBOL, now, "1d"), CaptureChartFixtures::hasEvents));
        // C12: on 2026-11-30 Yahoo sent no capitalGains event for VFIAX (5y, 10y, max at 1d), FCNTX,
        // DODGX, AGTHX (5y at 1d) or VWELX, FCNTX, AGTHX (10y at 1mo), only dividends; that gain
        // distributions are folded into the dividends is inferred, not observed.
        cases.add(new Case("vfiax-5y-1d", now -> ranged("VFIAX", "5y", "1d")));
        cases.add(new Case("aapl-5y-1d", now -> ranged("AAPL", "5y", "1d")));
        cases.add(new Case("aapl-10y-1d", now -> ranged("AAPL", "10y", "1d")));
        // C4
        CAPS.forEach((wire, cap) -> {
            cases.add(new Case("cap-" + wire + "-at", now -> window("AAPL", now.minus(cap), now, wire)));
            cases.add(new Case("cap-" + wire + "-over", now -> window("AAPL", now.minus(cap).minus(Duration.ofDays(2)), now, wire)));
        });
        // C5, C6, C7
        cases.add(new Case("unknown", now -> ranged("NO_SUCH_SYMBOL_XYZ", "1mo", "1d")));
        cases.add(new Case("aapl-3mo-1m", now -> ranged("AAPL", "3mo", "1m")));
        cases.add(new Case("delisted-ride", now -> ranged("RIDE", "1mo", "1d")));
        // C10, C11
        for (String wire : List.of("30m", "60m", "1h")) {
            cases.add(new Case("aapl-5d-" + wire, now -> ranged("AAPL", "5d", wire)));
        }
        cases.add(new Case("aapl-weekend-1d", now -> {
            LocalDate saturday = lastCompletedSaturday(now).minusWeeks(C11_WEEKS_BACK);
            Instant start = saturday.atStartOfDay(ZoneOffset.UTC).toInstant();
            return window("AAPL", start, start.plus(Duration.ofDays(2)).minusSeconds(1), "1d");
        }));
        // C13, C14
        for (String wire : COARSE) {
            cases.add(new Case("aapl-2y-" + wire, now -> ranged("AAPL", "2y", wire)));
        }
        for (String wire : COARSE) {
            cases.add(new Case("aapl-max-" + wire, now -> sinceEarliest("AAPL", now, wire)));
        }
        // Open-session captures for the live row (yfinance#3013), recorded only when CAPTURE_ONLY names
        // them and only while the US regular session is open: CAPTURE_ONLY=open-session-1d,
        // open-session-5d,open-session-1wk,open-session-1mo,open-session-3mo. The 1d capture's
        // completed days show whether the coarse bar before the live row holds that session.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith(OPEN_SESSION))) {
            for (String spec : List.of("1mo-1d", "3mo-5d", "3mo-1wk", "6mo-1mo", "1y-3mo")) {
                String[] parts = spec.split("-");
                cases.add(new Case(OPEN_SESSION + parts[1], now -> ranged("AAPL", parts[0], parts[1]),
                        CaptureChartFixtures::isInRegularSession));
            }
        }
        // Closed-session captures for the live row (yfinance#3013), recorded only when CAPTURE_ONLY names
        // them and only between two US sessions: CAPTURE_ONLY=closed-session-1d,closed-session-1mo. On
        // 2026-12-08, thirteen hours after the 7 December close, the December bar still stopped at
        // 4 December: a completed session is not necessarily in the coarse bar yet.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith(CLOSED_SESSION))) {
            for (String spec : List.of("1mo-1d", "6mo-1mo")) {
                String[] parts = spec.split("-");
                cases.add(new Case(CLOSED_SESSION + parts[1], now -> ranged("AAPL", parts[0], parts[1]),
                        CaptureChartFixtures::isBetweenSessions));
            }
        }
        // No-close captures, recorded only when CAPTURE_ONLY names them and only between two European
        // sessions: CAPTURE_ONLY=no-close-tte-1d,no-close-tte-1wk,no-close-vod-1d,no-close-vod-1wk. On
        // 2026-12-08 Yahoo served the last completed Paris and London session's bar with open, high, low
        // and volume but no close, at 1d and 1wk; TTE.PA's 1wk answer added a live row, VOD.L's did not.
        // no-close-tte-5d and no-close-vod-5d ask the same at 5d, where a same-day live row after the bar
        // would repeat the session; neither has been recorded: between the sessions of 2026-12-08 and
        // 12-09 (20:45–09:47 GST, hourly) Yahoo served the last 5d bar of both with its close every time.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith(NO_CLOSE))) {
            for (String spec : List.of("tte-TTE.PA-1mo-1d", "tte-TTE.PA-3mo-1wk", "tte-TTE.PA-1mo-5d",
                    "vod-VOD.L-1mo-1d", "vod-VOD.L-3mo-1wk", "vod-VOD.L-1mo-5d")) {
                String[] parts = spec.split("-");
                String symbol = parts[1] + (parts.length == 6 ? "-" + parts[2] : "");
                cases.add(new Case(NO_CLOSE + parts[0] + "-" + parts[parts.length - 1],
                        now -> ranged(symbol, parts[parts.length - 2], parts[parts.length - 1]),
                        CaptureChartFixtures::endsWithoutAClose));
            }
        }
        // Sessions that open off the half-hour (09:15 Mumbai, 09:50 Tel Aviv): 15m to resample, and Yahoo's
        // own 30m bars to compare with (yfinance#3096). Recorded only when CAPTURE_ONLY names them:
        // CAPTURE_ONLY=reliance-5d-15m,reliance-5d-30m,teva-ta-5d-15m,teva-ta-5d-30m. The tests read the
        // dates and NSE's 15:30 closing row, so take them after a Friday's NSE close and move the dates.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith("reliance-") || id.startsWith("teva-"))) {
            for (String wire : List.of("15m", "30m")) {
                cases.add(new Case("reliance-5d-" + wire, now -> ranged("RELIANCE.NS", "5d", wire),
                        CaptureChartFixtures::isBetweenSessions));
                cases.add(new Case("teva-ta-5d-" + wire, now -> ranged("TEVA.TA", "5d", wire)));
            }
        }
        // Rows Yahoo adds outside an explicit [period1, period2) window (yfinance#3091), recorded only when
        // CAPTURE_ONLY names them. The windows are fixed, taken on 2026-12-22 before the US open, and each
        // case fails once Yahoo stops adding its row: restore it from git, or move the window here and in
        // HistoryWindowTest. window-past-15m: an hour of Monday the 21st, then the day's closing row;
        // window-after-close-1d and -1wk: the 22nd, answered with the 21st's live row; window-to-noon-1mo:
        // Monday to noon, answered with that day's live row, stamped after the window; window-end-1d and
        // -1wk: up to the 22nd 00:00 UTC, with the bar stamped at the end and the live row after it;
        // window-utc-midnight-1mo: Tokyo up to 1 December 00:00 UTC, 09:00 there, with December's bar;
        // window-event-1d: up to the 12 November ex-date, answered with that dividend.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith(WINDOW))) {
            cases.add(outside("past-15m", "AAPL", "2026-12-21T15:00:00Z", "2026-12-21T16:00:00Z", "15m"));
            cases.add(outside("after-close-1d", "AAPL", "2026-12-22T05:00:00Z", "2026-12-23T05:00:00Z", "1d"));
            cases.add(outside("after-close-1wk", "AAPL", "2026-12-22T05:00:00Z", "2026-12-23T05:00:00Z", "1wk"));
            cases.add(outside("to-noon-1mo", "AAPL", "2026-12-21T05:00:00Z", "2026-12-21T17:00:00Z", "1mo"));
            cases.add(outside("end-1d", "BTC-USD", "2026-12-16T00:00:00Z", "2026-12-22T00:00:00Z", "1d"));
            cases.add(outside("end-1wk", "BTC-USD", "2026-12-14T00:00:00Z", "2026-12-22T00:00:00Z", "1wk"));
            Instant december = Instant.parse("2026-11-30T15:00:00Z"); // midnight in Tokyo
            cases.add(new Case(WINDOW + "utc-midnight-1mo",
                    now -> window("7203.T", Instant.parse("2026-09-01T00:00:00Z"), Instant.parse("2026-12-01T00:00:00Z"), "1mo"),
                    body -> assertThat(body.at("/chart/result/0/timestamp").valueStream()
                            .anyMatch(t -> t.asLong() == december.getEpochSecond()))
                            .as("no December bar").isTrue()));
            Instant exDate = Instant.parse("2026-11-12T05:00:00Z");
            cases.add(new Case(WINDOW + "event-1d",
                    now -> window("AAPL", Instant.parse("2026-11-02T05:00:00Z"), exDate, "1d"),
                    body -> assertThat(body.at("/chart/result/0/events/dividends").valueStream()
                            .anyMatch(d -> d.path("date").asLong() >= exDate.getEpochSecond()))
                            .as("no dividend at or after the end").isTrue()));
        }
        // ES=F on 2027-01-01 (yfinance#3208): no bars for a short request, and the same days from one just
        // under eight days, whose 1wk answer ends with a live row that has only its close.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith(CME))) {
            cases.add(new Case(CME + "short-1d", now -> ranged("ES=F", "5d", "1d"),
                    body -> assertThat(body.at("/chart/result/0/timestamp").isMissingNode()).as("no bars").isTrue()));
            for (String wire : List.of("1h", "1d", "1wk")) {
                cases.add(new Case(CME + "wide-" + wire,
                        now -> window("ES=F", now.minus(Duration.ofDays(8).minusMinutes(1)), now, wire),
                        body -> assertThat(body.at("/chart/result/0/timestamp").size()).isPositive()));
            }
        }
        // Answers short of something, on 2027-01-01: SSNLF's adjusted closes up to 2011-12-27 are the strings
        // "Infinity" and "-Infinity", MT.PA is only a name, LUCYW has no currency, SIWA.F no first trade date.
        if (CaptureFiles.only().stream().anyMatch(id -> id.startsWith(ODD))) {
            cases.add(new Case(ODD + "infinity-1d",
                    now -> window("SSNLF", Instant.parse("2011-12-15T00:00:00Z"), Instant.parse("2012-01-05T00:00:00Z"), "1d"),
                    body -> assertThat(body.at("/chart/result/0/indicators/adjclose/0/adjclose").toString()).contains("\"-Infinity\"")));
            cases.add(new Case(ODD + "stub-1d", now -> ranged("MT.PA", "1mo", "1d")));
            cases.add(new Case(ODD + "no-currency-1d", now -> ranged("LUCYW", "1mo", "1d"),
                    body -> assertThat(body.at("/chart/result/0/meta/currency").isNull()).isTrue()));
            cases.add(new Case(ODD + "no-first-trade-1d", now -> ranged("SIWA.F", "1mo", "1d"),
                    body -> assertThat(body.at("/chart/result/0/meta/firstTradeDate").isNull()).isTrue()));
        }
        // With pre- and post-market data asked for, meta.tradingPeriods is an object, not a list.
        cases.add(new Case("aapl-5d-15m-prepost", now -> ranged("AAPL", "5d", "15m").newBuilder()
                .addQueryParameter("includePrePost", "true").build()));
        // C15
        cases.add(new Case("misroute", now -> HttpUrl.get("https://query1.finance.yahoo.com/v8/finance/chartx/AAPL")
                .newBuilder().addQueryParameter("range", "1mo").addQueryParameter("interval", "1d")
                .addQueryParameter("events", EVENTS).build()));
        return List.copyOf(cases);
    }

    private static Map<String, Duration> caps() {
        var caps = new LinkedHashMap<String, Duration>();
        caps.put("1m", Duration.ofDays(8).minusMinutes(1));
        for (String wire : List.of("2m", "5m", "15m", "90m")) {
            caps.put(wire, Duration.ofDays(59));
        }
        caps.put("60m", Duration.ofDays(729));
        caps.put("1h", Duration.ofDays(729));
        return Collections.unmodifiableMap(caps);
    }

    private static HttpUrl.Builder chart(String symbol) {
        return HttpUrl.get(CHART + symbol).newBuilder();
    }

    private static HttpUrl ranged(String symbol, String range, String interval) {
        return chart(symbol).addQueryParameter("range", range).addQueryParameter("interval", interval)
                .addQueryParameter("events", EVENTS).build();
    }

    private static HttpUrl window(String symbol, Instant from, Instant to, String interval) {
        return chart(symbol).addQueryParameter("period1", String.valueOf(from.getEpochSecond()))
                .addQueryParameter("period2", String.valueOf(to.getEpochSecond()))
                .addQueryParameter("interval", interval).addQueryParameter("events", EVENTS).build();
    }

    /** A window case that fails when Yahoo answers no row outside {@code [from, to)}. */
    private static Case outside(String id, String symbol, String from, String to, String interval) {
        Instant start = Instant.parse(from);
        Instant end = Instant.parse(to);
        return new Case(WINDOW + id, now -> window(symbol, start, end, interval),
                body -> assertThat(body.at("/chart/result/0/timestamp").valueStream()
                        .anyMatch(t -> t.asLong() < start.getEpochSecond() || t.asLong() >= end.getEpochSecond()))
                        .as("no row outside the window").isTrue());
    }

    private static HttpUrl sinceEarliest(String symbol, Instant now, String interval) {
        return chart(symbol).addQueryParameter("period1", String.valueOf(EARLIEST))
                .addQueryParameter("period2", String.valueOf(now.getEpochSecond()))
                .addQueryParameter("interval", interval).addQueryParameter("events", EVENTS).build();
    }

    private static LocalDate lastCompletedSaturday(Instant now) {
        LocalDate saturday = LocalDate.ofInstant(now, ZoneOffset.UTC).with(TemporalAdjusters.previous(DayOfWeek.SATURDAY));
        boolean weekendOver = !saturday.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant().isAfter(now);
        return weekendOver ? saturday : saturday.minusWeeks(1);
    }

    private static void isCoarse(JsonNode body) {
        assertThat(Captures.medianGapDays(body))
                .as(COARSE_SYMBOL + " answered daily bars; set COARSE_SYMBOL to the next candidate and re-run"
                        + " CAPTURE_ONLY=max-range-1d,max-period-1d")
                .isGreaterThan(4);
    }

    private static void isInRegularSession(JsonNode body) {
        JsonNode meta = body.at("/chart/result/0/meta");
        long at = meta.path("regularMarketTime").asLong();
        JsonNode regular = meta.at("/currentTradingPeriod/regular");
        assertThat(at >= regular.path("start").asLong() && at < regular.path("end").asLong())
                .as("the regular session is not open (regularMarketTime " + at + "); the open-session cases"
                        + " were overwritten with a closed-session answer: restore them from git and re-run"
                        + " during US trading hours")
                .isTrue();
    }

    private static void isBetweenSessions(JsonNode body) {
        JsonNode meta = body.at("/chart/result/0/meta");
        long at = meta.path("regularMarketTime").asLong();
        JsonNode regular = meta.at("/currentTradingPeriod/regular");
        assertThat(at < regular.path("start").asLong() || at >= regular.path("end").asLong())
                .as("the regular session is open (regularMarketTime " + at + "); the closed-session cases"
                        + " were overwritten with an open-session answer: restore them from git and re-run"
                        + " outside US trading hours")
                .isTrue();
    }

    private static void endsWithoutAClose(JsonNode body) {
        JsonNode closes = body.at("/chart/result/0/indicators/quote/0/close");
        boolean any = false;
        for (int i = Math.max(0, closes.size() - 2); i < closes.size(); i++) {
            any |= closes.get(i).isNull();
        }
        assertThat(any)
                .as("no bar without a close at the end; the no-close cases were overwritten: restore them from git"
                        + " and re-run between two European sessions")
                .isTrue();
    }

    private static void hasEvents(JsonNode body) {
        JsonNode events = body.at("/chart/result/0/events");
        assertThat(events.path("dividends").size() > 0 && events.path("splits").size() > 0)
                .as(EVENTS_SYMBOL + " has no dividend or no split; set EVENTS_SYMBOL to \"AAPL\" and re-run"
                        + " CAPTURE_ONLY=max-period-1d")
                .isTrue();
    }

    private static String summary(JsonNode body) {
        if (body.isMissingNode()) {
            return "not JSON";
        }
        var envelope = body.propertyNames().stream().findFirst().orElse("?");
        JsonNode error = body.path(envelope).path("error");
        if (error.isObject()) {
            return envelope + " error " + error.path("code").asString("") + ": " + error.path("description").asString("");
        }
        JsonNode result = body.at("/chart/result/0");
        return "granularity " + result.at("/meta/dataGranularity").asString("-") + ", bars "
                + result.path("timestamp").size() + ", events " + result.path("events").propertyNames();
    }
}
