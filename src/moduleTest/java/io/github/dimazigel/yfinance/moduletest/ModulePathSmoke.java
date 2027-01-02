package io.github.dimazigel.yfinance.moduletest;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.dimazigel.yfinance.YFinance;
import io.github.dimazigel.yfinance.batch.Batch;
import io.github.dimazigel.yfinance.batch.Outcome;
import io.github.dimazigel.yfinance.calendar.EarningsEvent;
import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.Interval;
import io.github.dimazigel.yfinance.enums.LookupType;
import io.github.dimazigel.yfinance.enums.PredefinedScreen;
import io.github.dimazigel.yfinance.enums.Range;
import io.github.dimazigel.yfinance.enums.SectorKey;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.exception.YFClassMismatchException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.fundamentals.AnalystRating;
import io.github.dimazigel.yfinance.fundamentals.FinancialStatement;
import io.github.dimazigel.yfinance.fundamentals.SharesOutstanding;
import io.github.dimazigel.yfinance.fundamentals.ValuationMeasures;
import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Etf;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.market.OptionChain;
import io.github.dimazigel.yfinance.market.PriceHistory;
import io.github.dimazigel.yfinance.news.NewsItem;
import io.github.dimazigel.yfinance.screener.EquityScreenField;
import io.github.dimazigel.yfinance.screener.ScreenQuery;
import io.github.dimazigel.yfinance.screener.ScreenResult;
import io.github.dimazigel.yfinance.search.LookupQuote;
import io.github.dimazigel.yfinance.search.SearchResult;
import io.github.dimazigel.yfinance.sector.Industry;
import io.github.dimazigel.yfinance.sector.Sector;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import okhttp3.HttpUrl;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the library as a named module, the way a JPMS consumer does, against a local stub server
 * that replays the unit-test fixtures. The unit tests run on the classpath, where strong
 * encapsulation is off, so only this catches a package {@code module-info.java} forgot to export
 * or to open to Jackson, or a Feign proxy that cannot be created inside the module.
 *
 * <p>Every endpoint family is exercised once: raw {@code JsonNode} responses (quote, quoteSummary),
 * record DTOs (chart, options, search, lookup, sector and industry, analyst ratings), the any-setter DTO (timeseries:
 * statements, valuation history and shares outstanding) and
 * the encoded request bodies (news, a calendar's, and a custom screen's operator tree). Last, a consumer {@code JsonMapper}
 * round-trips each of those results, a {@code Batch<Instrument>} and a {@code Batch} holding a {@code Failed}
 * (design D17), so every exported model package is read back without an {@code opens}.
 */
public final class ModulePathSmoke {

    private ModulePathSmoke() {}

    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args[0]);
        require(YFinance.class.getModule().isNamed(), "the library is not running as a named module");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> respond(exchange, fixtures));
        server.start();
        try {
            HttpUrl base = HttpUrl.get("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            try (var yf = YFinance.create(EndpointConfig.production().withHosts(base))) {
                var aapl = yf.ticker("AAPL");
                Equity equity = aapl.as(Equity.class);
                require(equity.valuation().marketCap().orElseThrow().signum() > 0, "snapshot");
                var detail = aapl.detail(equity);
                require(!detail.profile().sector().isBlank(), "detail");
                var history = aapl.history(Range.ONE_MONTH, Interval.ONE_DAY);
                require(!history.bars().isEmpty(), "history");
                var statement = aapl.statements(equity, StatementType.INCOME, Frequency.ANNUAL);
                require(!statement.periods().isEmpty(), "statements");
                var valuation = aapl.valuationHistory(equity);
                require(!valuation.isEmpty(), "valuation history");
                var shares = aapl.sharesOutstanding(equity);
                require(!shares.isEmpty(), "shares outstanding");
                var options = aapl.options();
                require(options.isPresent(), "options");
                var news = aapl.news();
                require(!news.isEmpty(), "news");
                var ratings = aapl.topAnalysts(equity);
                require(!ratings.isEmpty(), "ratings");
                var search = yf.search("apple");
                require(!search.quotes().isEmpty(), "search");
                var lookup = yf.lookup("apple", LookupType.EQUITY);
                require(!lookup.isEmpty(), "lookup");
                var sector = yf.sector(SectorKey.TECHNOLOGY);
                require(!sector.topCompanies().isEmpty(), "sector");
                var industry = yf.industry("semiconductors");
                require(!industry.topCompanies().isEmpty(), "industry");
                var predefined = yf.screen(PredefinedScreen.DAY_GAINERS);
                require(!predefined.instruments().values().isEmpty(), "predefined screen");
                var custom = yf.screenEquities(ScreenQuery.gt(EquityScreenField.INTRADAYMARKETCAP, 1e11));
                require(!custom.instruments().values().isEmpty(), "custom screen");
                var earnings = aapl.earningsDates();
                require(!earnings.isEmpty(), "earnings dates");
                // Every model package a facade result reaches, read back without any opens (design D17).
                JsonMapper mapper = JsonMapper.builder().build();
                roundTrip(mapper, new TypeReference<EquityDetail>() {}, detail, "detail");
                roundTrip(mapper, new TypeReference<PriceHistory>() {}, history, "history");
                roundTrip(mapper, new TypeReference<FinancialStatement>() {}, statement, "statements");
                roundTrip(mapper, new TypeReference<List<ValuationMeasures>>() {}, valuation, "valuation history");
                roundTrip(mapper, new TypeReference<List<SharesOutstanding>>() {}, shares, "shares outstanding");
                roundTrip(mapper, new TypeReference<Optional<OptionChain>>() {}, options, "options");
                roundTrip(mapper, new TypeReference<List<NewsItem>>() {}, news, "news");
                roundTrip(mapper, new TypeReference<List<AnalystRating>>() {}, ratings, "ratings");
                roundTrip(mapper, new TypeReference<List<EarningsEvent>>() {}, earnings, "earnings dates");
                roundTrip(mapper, new TypeReference<SearchResult>() {}, search, "search");
                roundTrip(mapper, new TypeReference<List<LookupQuote>>() {}, lookup, "lookup");
                roundTrip(mapper, new TypeReference<Sector>() {}, sector, "sector");
                roundTrip(mapper, new TypeReference<Industry>() {}, industry, "industry");
                roundTrip(mapper, new TypeReference<ScreenResult>() {}, predefined, "predefined screen");
                roundTrip(mapper, new TypeReference<ScreenResult>() {}, custom, "custom screen");
                jsonRoundTrip(yf.instruments(List.of(Symbol.of("AAPL"))), classMismatch(() -> aapl.as(Etf.class)));
            }
        } finally {
            server.stop(0);
        }
        System.out.println("module path smoke: OK (" + YFinance.class.getModule().getName() + ")");
    }

    /**
     * The D17 guarantee on the module path: a consumer {@code JsonMapper} (defaults, no library module) writes a
     * {@code Batch<Instrument>} and a {@code Batch} holding a {@code Failed}, and reads both back. The instruments
     * compare with {@code equals}; the failure piecewise, because exceptions have identity {@code equals}.
     */
    private static void jsonRoundTrip(Batch<Instrument> instruments, YFinanceException error) {
        JsonMapper mapper = JsonMapper.builder().build();
        TypeReference<Batch<Instrument>> type = new TypeReference<>() {};
        require(!instruments.values().isEmpty(), "instruments to round-trip");
        require(mapper.readValue(write(mapper, type, instruments), type).equals(instruments),
                "Batch<Instrument> JSON round trip");

        Batch<Instrument> failed = new Batch<>(List.of(Outcome.failed(Symbol.of("AAPL"), error)));
        Batch<Instrument> back = mapper.readValue(write(mapper, type, failed), type);
        require(back.size() == 1 && back.outcomes().getFirst() instanceof Outcome.Failed<Instrument> f
                && f.symbol().equals(Symbol.of("AAPL"))
                && f.error().getClass() == error.getClass()
                && f.error().getMessage().equals(error.getMessage())
                && f.error().isRetryable() == error.isRetryable()
                && f.error().toError().equals(error.toError()), "Batch with a Failed JSON round trip");
    }

    private static <T> void roundTrip(JsonMapper mapper, TypeReference<T> type, T value, String what) {
        require(mapper.readValue(write(mapper, type, value), type).equals(value), what + " JSON round trip");
    }

    /**
     * Writes untyped, as a consumer does: erasure hides {@code Outcome.Ok<T>.value}'s declared type, so only this write
     * proves the discriminators come from the value itself (D13). The write with the declared type must match it.
     */
    private static <T> String write(JsonMapper mapper, TypeReference<T> type, T value) {
        String json = mapper.writeValueAsString(value);
        require(mapper.writerFor(type).writeValueAsString(value).equals(json), "typed and untyped JSON writes agree");
        return json;
    }

    private static YFinanceException classMismatch(Runnable call) {
        try {
            call.run();
        } catch (YFClassMismatchException e) {
            return e;
        }
        throw new IllegalStateException("module path smoke failed: AAPL read as an Etf");
    }

    private static void respond(HttpExchange exchange, Path fixtures) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = String.valueOf(exchange.getRequestURI().getQuery());
        exchange.getRequestBody().readAllBytes();
        String fixture;
        if (path.equals("/v1/test/getcrumb")) {
            send(exchange, 200, "text/plain", "mock-crumb".getBytes());
            return;
        } else if (path.equals("/v7/finance/quote")) {
            fixture = "instruments/v7_AAPL.json";
        } else if (path.startsWith("/v10/finance/quoteSummary/")) {
            fixture = "instruments/qs_AAPL.json";
        } else if (path.startsWith("/v8/finance/chart/")) {
            fixture = "chart/max-period-1d.200.json";
        } else if (path.startsWith("/ws/fundamentals-timeseries/")) {
            fixture = query.contains("type=shares_out") ? "timeseries_shares_out_aapl.json"
                    : query.contains("PeRatio") ? "timeseries_valuation_quarterly_aapl.json" : "timeseries_income_annual.json";
        } else if (path.startsWith("/v7/finance/options/")) {
            fixture = "options/options_AAPL.json";
        } else if (path.equals("/") && exchange.getRequestMethod().equals("POST")) {
            fixture = "news/gateway_news_AAPL.json";   // the news gateway: a GraphQL POST at the host root
        } else if (path.equals("/v1/finance/screener/predefined/saved")) {
            fixture = "screener/predefined_day_gainers.json";
        } else if (path.equals("/v1/finance/screener")) {
            fixture = "screener/custom_equity.json";
        } else if (path.startsWith("/v1/finance/sectors/")) {
            fixture = "domain/sector_technology.json";
        } else if (path.startsWith("/v1/finance/industries/")) {
            fixture = "domain/industry_semiconductors.json";
        } else if (path.equals("/v1/finance/visualization")) {
            fixture = "calendar/earnings_AAPL.json";
        } else if (path.equals("/v2/ratings/")) {
            fixture = "ratings/ratings_AAPL.json";
        } else if (path.equals("/v1/finance/search")) {
            fixture = "search_apple.json";
        } else if (path.equals("/v1/finance/lookup")) {
            fixture = "lookup_apple.json";
        } else {
            send(exchange, 404, "application/json", "{}".getBytes());   // the cookie seed; the handshake tolerates it
            return;
        }
        send(exchange, 200, "application/json", Files.readAllBytes(fixtures.resolve(fixture)));
    }

    private static void send(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("module path smoke failed: " + what);
        }
    }
}
