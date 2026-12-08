package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.enums.NewsTab;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.internal.api.NewsApi;
import io.github.dimazigel.yfinance.internal.dto.news.NewsRequest;
import io.github.dimazigel.yfinance.news.NewsItem;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class NewsServiceTest {

    private static final Symbol AAPL = Symbol.of("AAPL");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MockWebServer server;
    private NewsService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new NewsService(Fixtures.api(server, NewsApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void parsesNewsFromTheRealFixtureInOneRequest() {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_AAPL.json"));

        var items = service.getNews(AAPL, NewsTab.NEWS, 10);

        assertThat(items).hasSize(10);
        assertThat(server.getRequestCount()).as("ten items fit in the first page").isEqualTo(1);
        NewsItem first = items.getFirst();
        assertThat(first.id()).isEqualTo("67e58550-61c8-33a9-bf22-94f08eac4532");
        assertThat(first.title()).startsWith("Sandisk Sinks 12% as Bernstein Warns Memory Prices");
        assertThat(first.published()).isEqualTo(Instant.parse("2026-12-07T14:50:30Z"));
        assertThat(first.url()).isEqualTo(URI.create("https://www.tikr.com/blog/sandisk-sinks-12-as-bernstein-warns-memory-prices-will-peak-in-6-12-months?ref=yahoofinance&tlnk=yf-261207-7h25qfcr"));
        assertThat(first.provider().name()).isEqualTo("TIKR");
        assertThat(first.provider().url()).contains(URI.create("https://www.tikr.com/"));
        assertThat(first.contentType()).contains("STORY");
        assertThat(first.summary()).hasValueSatisfying(s -> assertThat(s).startsWith("Key TakeawaysSandisk fell 12% today"));
        assertThat(first.clickThroughUrl())
                .as("Yahoo's own copy of the syndicated article")
                .contains(URI.create("https://finance.yahoo.com/markets/stocks/articles/sandisk-sinks-12-bernstein-warns-145030098.html"));
        assertThat(first.thumbnail()).hasValueSatisfying(t -> {
            assertThat(t.url()).isEqualTo(URI.create("https://media.zenfs.com/en/tikr_258/8dd44631ccb7487b1692269df6ace732"));
            assertThat(t.width()).isEqualTo(1280);
            assertThat(t.height()).isEqualTo(720);
        });
        assertThat(first.premium()).contains(false);
    }

    @Test
    void parsesAVideoFromTheRealFixture() {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_TTE_PA.json"));

        NewsItem video = service.getNews(Symbol.of("TTE.PA"), NewsTab.NEWS, 10).get(6);

        assertThat(video.id()).isEqualTo("408995f4-a98d-38cd-a2b1-0981a7dbbc42");
        assertThat(video.contentType()).contains("VIDEO");
        assertThat(video.published()).isEqualTo(Instant.parse("2026-12-03T19:35:47Z"));
        assertThat(video.provider().name()).isEqualTo("Proactive");
        assertThat(video.thumbnail()).hasValueSatisfying(t -> assertThat(t.width()).isEqualTo(1920));
        assertThat(video.premium()).as("a video has no premium flag").isEmpty();
    }

    @Test
    void keepsYahoosOrderAndLeavesAbsentOptionalsEmpty() {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_SPY.json"));

        var items = service.getNews(Symbol.of("SPY"), NewsTab.NEWS, 10);

        assertThat(items).extracting(NewsItem::id).containsExactlyElementsOf(fixtureIds("news/gateway_news_SPY.json"));
        assertThat(items).filteredOn(i -> i.thumbnail().isEmpty()).as("SPY's capture has stories without a picture").isNotEmpty();
        assertThat(items).filteredOn(i -> i.premium().orElseThrow()).as("and a premium story").isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"gateway_news_AAPL", "gateway_all_AAPL", "gateway_press_AAPL", "gateway_news_SPY", "gateway_news_BTC_USD",
        "gateway_news_TTE_PA", "gateway_paged_MSFT_1", "gateway_paged_MSFT_2", "gateway_paged_MSFT_3", "gateway_paged_MSFT_4"})
    void everyCapturedItemCarriesTheRequiredFields(String fixture) {
        server.enqueue(Fixtures.jsonResponse("news/" + fixture + ".json"));
        var ids = fixtureIds("news/" + fixture + ".json");

        assertThat(service.getNews(AAPL, NewsTab.NEWS, ids.size())).as("none of the captured items is dropped")
                .extracting(NewsItem::id).containsExactlyElementsOf(ids);
    }

    @Test
    void postsTheTickerNewsQueryToTheGatewayRoot() throws Exception {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_AAPL.json"));

        service.getNews(AAPL, NewsTab.NEWS, 5);

        RecordedRequest req = server.takeRequest();
        assertThat(req.getMethod()).isEqualTo("POST");
        assertThat(req.getRequestUrl().encodedPath()).isEqualTo("/");
        assertThat(req.getRequestUrl().query()).isNull();
        assertThat(req.getHeader("Content-Type")).startsWith("application/json");
        assertThat(req.getHeader(NewsApi.CLIENT_NAME_HEADER)).isEqualTo("finance");
        JsonNode body = JSON.readTree(req.getBody().readUtf8());
        assertThat(body.get("operationName").asString()).isEqualTo("TickerNews");
        assertThat(body.get("query").asString()).isEqualTo(NewsRequest.QUERY);
        JsonNode vars = body.get("variables");
        assertThat(vars.get("first").asInt()).isEqualTo(5);
        assertThat(vars.has("after")).as("sent, as null, on the first page").isTrue();
        assertThat(vars.get("after").isNull()).isTrue();
        assertThat(vars.get("mlRecsInput").get("count").asInt()).as("sizes the stream; without it Yahoo stops at ten")
                .isEqualTo(NewsRequest.STREAM_SIZE).isEqualTo(200);
        JsonNode weights = vars.get("mlRecsInput").get("rankInput").get("financeQuoteNewsV2");
        assertThat(weights.get("aboutnessWeight").asDouble()).as("recency only: newest first").isZero();
        assertThat(weights.get("boostDurationHours").asInt()).as("no featured head").isZero();
        assertThat(weights.get("recencyWeight").asDouble()).isEqualTo(1.0);
        assertThat(weights.get("halfLifeHours").asInt()).isEqualTo(24);
        assertThat(vars.get("listInput").get("slug").asString()).isEqualTo("list=finance-US-en-US-ticker-news");
        assertThat(vars.get("listInput").get("queryVariables").get("tickerSymbol"))
                .isEqualTo(JSON.readTree("[\"AAPL\"]"));
        assertThat(vars.get("listInput").get("getFullList").asBoolean()).isTrue();
        assertThat(vars.get("mlRecsInput").get("rankInput").get("financeQuoteNewsV2").get("tickerSymbol"))
                .isEqualTo(JSON.readTree("[\"AAPL\"]"));
        assertThat(vars.get("clientContext"))
                .isEqualTo(JSON.readTree("{\"device\":\"desktop\",\"lang\":\"en-US\",\"region\":\"US\",\"site\":\"finance\"}"));
    }

    @ParameterizedTest
    @CsvSource({
        "ALL, list=finance-US-en-US-ticker-all",
        "NEWS, list=finance-US-en-US-ticker-news",
        "PRESS_RELEASES, list=finance-US-en-US-ticker-pressrelease"})
    void eachTabSendsItsListSlug(NewsTab tab, String slug) throws Exception {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_unknown.json"));

        service.getNews(AAPL, tab, 10);

        JsonNode body = JSON.readTree(server.takeRequest().getBody().readUtf8());
        assertThat(body.get("variables").get("listInput").get("slug").asString()).isEqualTo(slug);
    }

    @Test
    void aSymbolYahooHasNoNewsForIsAnEmptyList() {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_unknown.json"));

        assertThat(service.getNews(Symbol.of("ZZZZNOTREAL"), NewsTab.NEWS, 10)).isEmpty();
    }

    @Test
    void aResponseWithoutAStreamIsAnEmptyList() {
        server.enqueue(json("{\"data\":{\"lightyearList\":null}}"));

        assertThat(service.getNews(AAPL, NewsTab.NEWS, 10)).isEmpty();
    }

    @Test
    void graphqlErrorsWithoutAStreamAreADataException() {
        server.enqueue(json("{\"data\":{\"lightyearList\":null},\"errors\":[{\"message\":\"Error from networkapi_subgraph\","
                + "\"extensions\":{\"code\":\"BAD_USER_INPUT\"}}]}"));

        assertThatThrownBy(() -> service.getNews(AAPL, NewsTab.NEWS, 10))
                .isInstanceOf(YFDataException.class)
                .hasMessageContaining("Error from networkapi_subgraph");
    }

    @Test
    void dropsAnItemMissingARequiredFieldAndLogsIt() {
        server.enqueue(stream(item("a1", "\"title\":\"Kept\",") + "," + item("a2", "")));

        try (var log = LogCapture.ofLibrary()) {
            var items = service.getNews(AAPL, NewsTab.NEWS, 10);

            assertThat(items).singleElement().satisfies(i -> assertThat(i.id()).isEqualTo("a1"));
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m)
                    .isEqualTo("Dropped 1 of 2 news items without a complete required field"));
        }
    }

    @Test
    void dropsAnItemWhosePublicationTimeCannotBeParsed() {
        String broken = item("a2", "\"title\":\"Broken\",").replace("2026-09-30T13:57:00Z", "yesterday");
        server.enqueue(stream(item("a1", "\"title\":\"Kept\",") + "," + broken));

        assertThat(service.getNews(AAPL, NewsTab.NEWS, 10)).singleElement()
                .satisfies(i -> assertThat(i.id()).isEqualTo("a1"));
    }

    /** Past the entries it can hydrate (about fifty), Yahoo pads the stream with {@code AssetError} nodes. */
    @Test
    void dropsEntriesYahooCouldNotHydrateAndLogsThemSeparately() {
        server.enqueue(stream(item("a1", "\"title\":\"Kept\",") + ",{\"node\":{\"asset\":{\"__typename\":\"AssetError\"}}}"
                + ",{\"node\":{\"asset\":null}}"));

        try (var log = LogCapture.ofLibrary()) {
            var items = service.getNews(AAPL, NewsTab.NEWS, 10);

            assertThat(items).singleElement().satisfies(i -> assertThat(i.id()).isEqualTo("a1"));
            assertThat(log.messages(Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Dropped 2 of 3 news entries Yahoo could not hydrate"))
                    .noneSatisfy(m -> assertThat(m).contains("without a complete required field"));
        }
    }

    @Test
    void theFirstRequestAsksForAtMostOnePage() throws Exception {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_unknown.json"));

        service.getNews(AAPL, NewsTab.NEWS, 120);

        JsonNode vars = JSON.readTree(server.takeRequest().getBody().readUtf8()).get("variables");
        assertThat(vars.get("first").asInt()).isEqualTo(NewsService.PAGE_SIZE).isEqualTo(50);
    }

    @Test
    void pagesThroughTheStreamWithYahoosCursorUntilTheCountIsReached() throws Exception {
        for (int page = 1; page <= 3; page++) {
            server.enqueue(Fixtures.jsonResponse("news/gateway_paged_MSFT_" + page + ".json"));
        }

        var items = service.getNews(Symbol.of("MSFT"), NewsTab.NEWS, 120);

        var expected = new java.util.ArrayList<String>();
        for (int page = 1; page <= 3; page++) {
            expected.addAll(fixtureIds("news/gateway_paged_MSFT_" + page + ".json"));
        }
        assertThat(items).extracting(NewsItem::id).containsExactlyElementsOf(expected.subList(0, 120));
        assertThat(server.getRequestCount()).isEqualTo(3);
        String after = null;
        for (int page = 1; page <= 3; page++) {
            JsonNode vars = JSON.readTree(server.takeRequest().getBody().readUtf8()).get("variables");
            assertThat(vars.get("first").asInt()).isEqualTo(50);
            assertThat(vars.get("after").isNull() ? null : vars.get("after").asString())
                    .as("page %d carries the previous page's endCursor", page).isEqualTo(after);
            after = endCursor("news/gateway_paged_MSFT_" + page + ".json");
        }
    }

    @Test
    void stopsAtTheEndOfTheStream() {
        for (int page = 1; page <= 4; page++) {
            server.enqueue(Fixtures.jsonResponse("news/gateway_paged_MSFT_" + page + ".json"));
        }

        var items = service.getNews(Symbol.of("MSFT"), NewsTab.NEWS, 500);

        assertThat(items).as("the whole captured stream").hasSize(173)
                .extracting(NewsItem::id).doesNotHaveDuplicates();
        assertThat(server.getRequestCount()).as("the fourth page says there is no next one").isEqualTo(4);
    }

    /**
     * An item published between two page requests shifts the stream under the cursor: page 2 is
     * built from the real captures as it would then come back, opening with page 1's last five
     * entries and losing its own last five. The repeats are skipped, Yahoo's order is kept, and a
     * third page fills the count.
     */
    @Test
    void skipsItemsALaterPageRepeatsAndPagesOnUntilTheCountIsReached() {
        var page1 = (ObjectNode) JSON.readTree(Fixtures.load("news/gateway_paged_MSFT_1.json"));
        var page2 = (ObjectNode) JSON.readTree(Fixtures.load("news/gateway_paged_MSFT_2.json"));
        ArrayNode edges1 = (ArrayNode) page1.path("data").path("lightyearList").path("main").path("edges");
        ArrayNode edges2 = (ArrayNode) page2.path("data").path("lightyearList").path("main").path("edges");
        for (int i = 0; i < 5; i++) {
            edges2.remove(edges2.size() - 1);
            edges2.insert(0, edges1.get(edges1.size() - 1 - i).deepCopy());
        }
        server.enqueue(Fixtures.jsonResponse("news/gateway_paged_MSFT_1.json"));
        server.enqueue(json(JSON.writeValueAsString(page2)));
        server.enqueue(Fixtures.jsonResponse("news/gateway_paged_MSFT_3.json"));

        try (var log = LogCapture.ofLibrary()) {
            var items = service.getNews(Symbol.of("MSFT"), NewsTab.NEWS, 100);

            var expected = new java.util.ArrayList<>(fixtureIds("news/gateway_paged_MSFT_1.json"));
            expected.addAll(fixtureIds("news/gateway_paged_MSFT_2.json").subList(0, 45));
            expected.addAll(fixtureIds("news/gateway_paged_MSFT_3.json").subList(0, 5));
            assertThat(items).extracting(NewsItem::id).doesNotHaveDuplicates().containsExactlyElementsOf(expected);
            assertThat(server.getRequestCount()).as("the repeats leave page 2 five short").isEqualTo(3);
            assertThat(log.messages(Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).isEqualTo("Skipped 5 news items a later page repeated"));
        }
    }

    @Test
    void aStreamWithoutRepeatsLogsNoSkip() {
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_AAPL.json"));

        try (var log = LogCapture.ofLibrary()) {
            service.getNews(AAPL, NewsTab.NEWS, 10);

            assertThat(log.messages(Level.DEBUG)).noneSatisfy(m -> assertThat(m).contains("repeated"));
        }
    }

    /** Like a failed chunk of a statement: a later page's failure fails the call, never a partial list. */
    @ParameterizedTest
    @ValueSource(ints = {500, 429})
    void aFailedLaterPageFailsTheWholeCall(int status) {
        server.enqueue(Fixtures.jsonResponse("news/gateway_paged_MSFT_1.json"));
        server.enqueue(new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
                .setBody("{}"));

        Class<? extends YFinanceException> expected = status == 429 ? YFRateLimitException.class : YFHttpException.class;
        assertThatThrownBy(() -> service.getNews(Symbol.of("MSFT"), NewsTab.NEWS, 100)).isInstanceOf(expected);
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    /**
     * Hand-built pages (the captures have no AssetError run): a stream that keeps promising a next
     * page of entries Yahoo cannot hydrate costs a bounded number of requests.
     */
    @Test
    void anUnhydratableTailCostsABoundedNumberOfRequests() {
        for (int page = 1; page <= 10; page++) {
            String edges = (page == 1 ? item("a1", "\"title\":\"Kept\",") + "," : "")
                    + "{\"node\":{\"asset\":{\"__typename\":\"AssetError\"}}}";
            server.enqueue(json("{\"data\":{\"lightyearList\":{\"main\":{\"edges\":[" + edges + "],\"totalCount\":200,"
                    + "\"pageInfo\":{\"hasNextPage\":true,\"endCursor\":\"c" + page + "\"}}}}}"));
        }

        var items = service.getNews(AAPL, NewsTab.NEWS, 10);

        assertThat(items).singleElement().satisfies(i -> assertThat(i.id()).isEqualTo("a1"));
        assertThat(server.getRequestCount()).as("at most the pages a full stream fills, plus one").isEqualTo(5);
    }

    /** Hand-built: a cursor that does not advance would ask for the same page forever. */
    @Test
    void stopsWhenTheCursorDoesNotAdvance() {
        String page = "{\"data\":{\"lightyearList\":{\"main\":{\"edges\":[" + item("a1", "\"title\":\"Kept\",") + "],"
                + "\"totalCount\":200,\"pageInfo\":{\"hasNextPage\":true,\"endCursor\":\"same\"}}}}}";
        server.enqueue(json(page));
        server.enqueue(json(page));
        server.enqueue(json(page));

        service.getNews(AAPL, NewsTab.NEWS, 10);

        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void rejectsANonPositiveCountBeforeAnyRequest() {
        assertThatThrownBy(() -> service.getNews(AAPL, NewsTab.NEWS, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("count");
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void requestsRunInsideALogContextScope() {
        var seen = new HashMap<String, String>();
        var api = Fixtures.apis(server, chain -> {
            seen.putAll(MDC.getCopyOfContextMap());
            return chain.proceed(chain.request());
        }).news();
        server.enqueue(Fixtures.jsonResponse("news/gateway_news_unknown.json"));

        new NewsService(api).getNews(AAPL, NewsTab.NEWS, 10);

        assertThat(seen).containsEntry("yf.op", "news").containsEntry("yf.symbol", "AAPL");
        assertThat(MDC.get("yf.op")).isNull(); // cleared once the call returns
    }

    /** The ids of a fixture's entries, in Yahoo's order. */
    private static java.util.List<String> fixtureIds(String fixture) {
        JsonNode edges = JSON.readTree(Fixtures.load(fixture)).path("data").path("lightyearList").path("main").path("edges");
        var ids = new java.util.ArrayList<String>();
        for (JsonNode edge : edges) {
            ids.add(edge.path("node").path("asset").path("id").asString());
        }
        return ids;
    }

    private static String endCursor(String fixture) {
        return JSON.readTree(Fixtures.load(fixture)).path("data").path("lightyearList").path("main").path("pageInfo")
                .path("endCursor").asString();
    }

    /** A minimal stream entry in the wire shape; {@code titleField} is {@code "title":"…",} or empty to omit it. */
    private static String item(String id, String titleField) {
        return "{\"node\":{\"asset\":{\"__typename\":\"Story\",\"id\":\"" + id + "\"," + titleField
                + "\"contentAttributes\":{\"pubDate\":\"2026-09-30T13:57:00Z\","
                + "\"provider\":{\"displayName\":\"Reuters\"},"
                + "\"canonicalUrl\":\"https://example.com/" + id + "\"}}}}";
    }

    private static MockResponse stream(String edges) {
        return json("{\"data\":{\"lightyearList\":{\"main\":{\"edges\":[" + edges + "],\"totalCount\":9}}}}");
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }
}
