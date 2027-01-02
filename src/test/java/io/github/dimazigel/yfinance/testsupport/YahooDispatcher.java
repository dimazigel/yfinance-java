package io.github.dimazigel.yfinance.testsupport;

import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.NewsTab;
import io.github.dimazigel.yfinance.enums.StatementType;
import java.util.Arrays;
import java.util.List;
import okhttp3.HttpUrl;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Routes every Yahoo endpoint the facade touches to the captured fixtures, so facade tests run a
 * whole {@code YFinance} over real payloads without enqueuing responses by hand:
 *
 * <ul>
 *   <li>{@code /v7/finance/quote}: the captured v7 rows for whatever symbols were asked (unknown
 *       symbols are omitted, as Yahoo does)
 *   <li>{@code /v10/finance/quoteSummary/{symbol}}: the captured per-symbol modules, 404 when the
 *       capture itself was a 404; with no capture, Yahoo's own not-found answer for an unknown
 *       symbol ({@code qs-unknown}, C9: a 404 under the {@code quoteSummary} envelope, code
 *       {@code Not Found}), whatever symbol was asked. A request naming a methodology variant of
 *       the EPS modules ({@code earningsTrendGaap}, …) gets the symbol's {@code qs_eps_<SYM>.json}
 *       capture cut down to the modules the request names, as Yahoo answers
 *   <li>{@code /v8/finance/chart/{symbol}}: the chart capture for that request, with its recorded
 *       status. By symbol first: {@link #UNKNOWN} gets {@code unknown} (C5, Yahoo's "Not Found"
 *       404), {@code RIDE} {@code delisted-ride} (C7), {@code VFIAX} {@code vfiax-5y-1d} (C12) and
 *       {@link #COARSE} {@code max-range-1d} (C1, coarse bars labelled as such). Then by
 *       {@code interval}: {@code 60m} and {@code 1h} get {@code aapl-5d-<interval>} (C10); the other
 *       intraday intervals ({@code 1m}, {@code 2m}, {@code 5m}, {@code 15m}, {@code 90m}) get
 *       {@code cap-<interval>-at} (C4 at the cap); {@code 5d}, {@code 1wk}, {@code 1mo} and
 *       {@code 3mo} get {@code aapl-2y-<interval>} (C13) when a {@code range} is sent, else
 *       {@code aapl-max-<interval>} (C14). Everything else (every daily query, and a {@code 30m},
 *       which the library sends as {@code 15m}) gets {@code max-period-1d} (C2: WHLR's whole daily
 *       history with real dividends and splits)
 *   <li>{@code /v7/finance/options/{symbol}}: {@link #UNKNOWN} gets {@code options-unknown} (C8, a
 *       200 with an empty {@code result}); otherwise the captured chain for that symbol (and
 *       expiration, when {@code date} is given), or the no-listed-options capture for anything else;
 *       {@code getAllData} gets every chain of {@code PLUG}, and the no-listed-options capture otherwise
 *   <li>{@code /v1/finance/visualization}: the two days of splits when the body asks for splits;
 *       for earnings AAPL's history when it is asked alone, the several-companies capture when
 *       {@code TTE.PA} is among the symbols or none is named, otherwise the answer without events
 *   <li>search and lookup: the single fixture each
 *   <li>{@code /v2/ratings/}: AAPL's ratings for {@code AAPL}, otherwise Yahoo's empty answer
 *   <li>{@code /v1/finance/sectors/{key}} and {@code /v1/finance/industries/{key}}: the capture for
 *       that key, or Yahoo's 404 error page when there is none
 *   <li>{@code /v1/finance/screener/predefined/saved}: the capture for that {@code scrIds}, or
 *       Yahoo's "Not Found" envelope; a POST to {@code /v1/finance/screener} gets the custom-equity
 *       capture, the ETF or fund capture when the body asks for {@code ETF} or {@code MUTUALFUND}, or Apple's listings
 *       when the query is on {@code isin}
 *   <li>{@code POST /} (the news gateway, a GraphQL endpoint at the host root): the AAPL capture of
 *       the requested tab (a first page of ten) for every symbol except {@link #UNKNOWN}, which gets
 *       the empty-stream capture; a request for a later page (an {@code after} cursor) gets the
 *       empty-stream capture too, so a call asking for more than ten items never sees a page twice
 *   <li>{@code /ws/fundamentals-timeseries/}: {@code type=shares_out} (batch E/1, item 4) gets the
 *       shares-outstanding capture; the valuation-measure keys (batch E/2) get the AAPL valuation
 *       capture of their frequency, quarterly or annual; a chunk whose keys are purely annual-income ones
 *       (a coded annual key such as {@code EQ2CG_12M} counts as one)
 *       (a chunk never spills past {@code FundamentalsService.MAX_KEYS_PER_REQUEST} keys without
 *       picking up a key from another frequency or statement) gets the single-statement annual
 *       income capture; everything else (a quarterly or trailing key present, or a balance-sheet or
 *       cash-flow key, however the chunking split it) gets the combined capture (annual, quarterly
 *       and trailing series of all three statements). Two more timeseries fixtures
 *       ({@code timeseries_multi_chunk1.json}/{@code _chunk2.json}) exist for
 *       {@code FundamentalsServiceTest}'s two-chunk-merge test; that test enqueues them directly and
 *       never goes through this dispatcher.
 *   <li>{@code /v1/test/getcrumb}: a fixed crumb, so a {@code YFinance.create(config)} pointed at
 *       the mock server completes its handshake (the cookie URL falls through to the 404 below,
 *       which the handshake tolerates)
 * </ul>
 */
public class YahooDispatcher extends Dispatcher {

    /**
     * A symbol no capture knows: absent from v7, 404 on quoteSummary, C5's "Not Found" 404 on chart,
     * C8's empty result on options.
     */
    public static final String UNKNOWN = "NO_SUCH_SYMBOL_XYZ";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /**
     * A symbol whose daily chart is C1 ({@code max-range-1d}): coarse bars that Yahoo labels with the
     * coarse interval it served, under an {@code interval=1d} request.
     */
    public static final String COARSE = "COARSE_XYZ";

    @Override
    public MockResponse dispatch(RecordedRequest request) {
        HttpUrl url = request.getRequestUrl();
        String path = url.encodedPath();
        if (path.equals("/v7/finance/quote")) {
            return json(InstrumentFixtures.v7Response(url.queryParameter("symbols").split(",")));
        }
        if (path.equals("/v1/finance/search")) {
            return Fixtures.jsonResponse("search_apple.json");
        }
        if (path.equals("/v1/finance/lookup")) {
            return Fixtures.jsonResponse("lookup_apple.json");
        }
        if (path.equals("/") && "POST".equals(request.getMethod())) {
            return news(request.getBody().snapshot().utf8());
        }
        if (path.startsWith("/v1/finance/sectors/") || path.startsWith("/v1/finance/industries/")) {
            return domain(path.startsWith("/v1/finance/sectors/") ? "sector" : "industry", url.pathSegments().getLast());
        }
        if (path.equals("/v1/finance/screener/predefined/saved")) {
            return predefinedScreen(url.queryParameter("scrIds"));
        }
        if (path.equals("/v1/finance/visualization")) {
            return calendar(request.getBody().snapshot().utf8());
        }
        if (path.equals("/v1/finance/screener")) {
            String body = request.getBody().snapshot().utf8();
            if (MAPPER.readTree(body).path("quoteType").asString().equals("ETF")) {
                return Fixtures.jsonResponse("screener/custom_etf.json");
            }
            if (body.contains("\"isin\"")) {
                return Fixtures.jsonResponse("screener/custom_isin_apple.json");
            }
            return Fixtures.jsonResponse(body.contains("MUTUALFUND")
                    ? "screener/predefined_top_mutual_funds.json" : "screener/custom_equity.json");
        }
        if (path.equals("/v2/ratings/")) {
            return Fixtures.jsonResponse("AAPL".equals(url.queryParameter("symbol"))
                    ? "ratings/ratings_AAPL.json" : "ratings/ratings_unknown.json");
        }
        if (path.equals("/v1/test/getcrumb")) {
            return new MockResponse().setResponseCode(200).setBody("mock-crumb");
        }
        if (path.startsWith("/ws/fundamentals-timeseries/")) {
            return timeseries(url.queryParameter("type"));
        }
        String symbol = url.pathSegments().getLast();
        if (path.startsWith("/v10/finance/quoteSummary/")) {
            return quoteSummary(symbol, url.queryParameter("modules"));
        }
        if (path.startsWith("/v8/finance/chart/")) {
            return chart(url);
        }
        if (path.startsWith("/v7/finance/options/")) {
            return options(symbol, url.queryParameter("date"), url.queryParameter("getAllData") != null);
        }
        return new MockResponse().setResponseCode(404).setBody("{}");
    }

    /** See the class javadoc's {@code /ws/fundamentals-timeseries/} entry for the routing rules. */
    private static MockResponse timeseries(String type) {
        if (type == null) {
            return Fixtures.jsonResponse("timeseries_income_annual.json");
        }
        if (type.equals("shares_out")) {
            return Fixtures.jsonResponse("timeseries_shares_out_aapl.json");
        }
        if (type.contains("PeRatio")) {   // a valuation-measure request; no statement key contains this
            return Fixtures.jsonResponse(type.startsWith("annual")
                    ? "timeseries_valuation_annual_aapl.json" : "timeseries_valuation_quarterly_aapl.json");
        }
        boolean pureAnnualIncome = Arrays.stream(type.split(",")).allMatch(YahooDispatcher::isAnnualIncomeKey);
        return Fixtures.jsonResponse(pureAnnualIncome ? "timeseries_income_annual.json" : "timeseries_multi.json");
    }

    private static boolean isAnnualIncomeKey(String key) {
        return key.endsWith("_12M") || key.startsWith("annual") && LineItem.forStatement(StatementType.INCOME).stream()
                .anyMatch(li -> key.equals("annual" + li.key()));
    }

    private static MockResponse quoteSummary(String symbol, @Nullable String modules) {
        List<String> requested = modules == null ? List.of() : List.of(modules.split(","));
        if (requested.stream().anyMatch(m -> m.endsWith("Gaap"))) {
            return epsQuoteSummary(symbol, requested);
        }
        try {
            String body = Fixtures.load("instruments/qs_" + InstrumentFixtures.safe(symbol) + ".json");
            return new MockResponse().setResponseCode(body.contains("\"result\":null") ? 404 : 200).setBody(body);
        } catch (IllegalArgumentException noFixture) {
            return Captures.quoteSummary("qs-unknown").response();   // C9, whatever the symbol
        }
    }

    /** The methodology capture of {@code symbol}, holding only the {@code requested} modules. */
    private static MockResponse epsQuoteSummary(String symbol, List<String> requested) {
        ObjectNode body = (ObjectNode) MAPPER.readTree(Fixtures.load("instruments/qs_eps_" + InstrumentFixtures.safe(symbol) + ".json"));
        ObjectNode result = (ObjectNode) body.get("quoteSummary").get("result").get(0);
        result.retain(requested);
        return json(MAPPER.writeValueAsString(body));
    }

    /** See the class javadoc's {@code /v8/finance/chart/} entry for the routing rules. */
    private static MockResponse chart(HttpUrl url) {
        return Captures.chart(chartCase(url.pathSegments().getLast(), url.queryParameter("interval"),
                url.queryParameter("range") != null)).response();
    }

    private static String chartCase(String symbol, String interval, boolean ranged) {
        return switch (symbol) {
            case UNKNOWN -> "unknown";
            case "RIDE" -> "delisted-ride";
            case "VFIAX" -> "vfiax-5y-1d";
            case COARSE -> "max-range-1d";
            default -> switch (String.valueOf(interval)) {
                case "60m", "1h" -> "aapl-5d-" + interval;
                case "1m", "2m", "5m", "15m", "90m" -> "cap-" + interval + "-at";
                case "5d", "1wk", "1mo", "3mo" -> (ranged ? "aapl-2y-" : "aapl-max-") + interval;
                default -> "max-period-1d";
            };
        };
    }

    private static MockResponse calendar(String body) {
        JsonNode request = MAPPER.readTree(body);
        if (request.path("entityIdType").asString().equals("splits")) {
            return Fixtures.jsonResponse("calendar/splits_days.json");
        }
        List<String> symbols = symbolsAsked(request.path("query"));
        String fixture = symbols.isEmpty() || symbols.contains("TTE.PA") ? "earnings_multi"
                : symbols.contains("AAPL") ? "earnings_AAPL" : "earnings_unknown";
        return Fixtures.jsonResponse("calendar/" + fixture + ".json");
    }

    /** The symbols a calendar query's {@code EQ} conditions name, however deep they are nested. */
    private static List<String> symbolsAsked(JsonNode condition) {
        JsonNode operands = condition.path("operands");
        return condition.path("operator").asString().equals("EQ")
                ? List.of(operands.path(1).asString())
                : operands.valueStream().flatMap(operand -> symbolsAsked(operand).stream()).toList();
    }

    private static MockResponse options(String symbol, String date, boolean all) {
        if (symbol.equals(UNKNOWN)) {
            return Captures.options("options-unknown").response();
        }
        if (all) {
            return Fixtures.jsonResponse(symbol.equals("PLUG") ? "options/options_all_PLUG.json" : "options/options_empty.json");
        }
        String base = "options/options_" + InstrumentFixtures.safe(symbol);
        if (date != null) {
            try {
                return Fixtures.jsonResponse(base + "_" + date + ".json");
            } catch (IllegalArgumentException noExpirationCapture) {
                // fall through to the symbol's nearest-expiration capture
            }
        }
        try {
            return Fixtures.jsonResponse(base + ".json");
        } catch (IllegalArgumentException noFixture) {
            return Fixtures.jsonResponse("options/options_empty.json");
        }
    }

    private static MockResponse news(String body) {
        if (body.contains(UNKNOWN) || !body.contains("\"after\":null")) {
            return Fixtures.jsonResponse("news/gateway_news_unknown.json");
        }
        String tab = body.contains(NewsTab.ALL.wireValue()) ? "all"
                : body.contains(NewsTab.PRESS_RELEASES.wireValue()) ? "press"
                : "news";
        return Fixtures.jsonResponse("news/gateway_" + tab + "_AAPL.json");
    }

    private static MockResponse domain(String kind, String key) {
        try {
            return Fixtures.jsonResponse("domain/" + kind + "_" + key.replace('-', '_') + ".json");
        } catch (IllegalArgumentException noFixture) {
            return new MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html")
                    .setBody(Fixtures.load("domain/industry_not_found.html"));
        }
    }

    private static MockResponse predefinedScreen(String id) {
        try {
            return Fixtures.jsonResponse("screener/predefined_" + id + ".json");
        } catch (IllegalArgumentException noFixture) {
            return new MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json")
                    .setBody(Fixtures.load("screener/predefined_unknown.json"));
        }
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }
}
