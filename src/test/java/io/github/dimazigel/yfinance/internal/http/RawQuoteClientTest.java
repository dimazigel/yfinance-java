package io.github.dimazigel.yfinance.internal.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.internal.api.QuoteApi;
import io.github.dimazigel.yfinance.internal.api.QuoteSummaryApi;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RawQuoteClientTest {

    private MockWebServer server;
    private RawQuoteClient client;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        client = new RawQuoteClient(Fixtures.api(server, QuoteApi.class), Fixtures.api(server, QuoteSummaryApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void quoteRowsAreKeyedByRequestedSymbolCaseInsensitively() throws Exception {
        server.enqueue(Fixtures.jsonResponse("instruments/v7_AAPL.json"));

        var rows = client.quoteRows(List.of(Symbol.of("aapl"), Symbol.of("NOPE")));

        assertThat(server.takeRequest().getRequestUrl().queryParameter("symbols")).isEqualTo("AAPL,NOPE");
        assertThat(rows).containsOnlyKeys(Symbol.of("AAPL"));          // Symbol normalises case; NOPE absent = unknown
        assertThat(rows.get(Symbol.of("AAPL")).path("quoteType").asString()).isEqualTo("EQUITY");
    }

    @Test
    void quoteRowsIsOneRequestForUpToOneChunkOfDistinctSymbols() throws Exception {
        // Chunking (and per-chunk failure isolation) lives in InstrumentService; this is the one-request primitive.
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"quoteResponse\":{\"result\":[],\"error\":null}}"));
        var symbols = new java.util.ArrayList<>(IntStream.range(0, RawQuoteClient.CHUNK).mapToObj(i -> Symbol.of("S" + i)).toList());
        symbols.add(Symbol.of("S0"));   // a duplicate does not count against the chunk

        client.quoteRows(symbols);

        assertThat(server.getRequestCount()).isEqualTo(1);
        assertThat(server.takeRequest().getRequestUrl().queryParameter("symbols").split(",")).hasSize(100);

        var tooMany = IntStream.range(0, RawQuoteClient.CHUNK + 1).mapToObj(i -> Symbol.of("S" + i)).toList();
        assertThatThrownBy(() -> client.quoteRows(tooMany))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("100");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void emptyInputMakesNoRequest() {
        assertThat(client.quoteRows(List.of())).isEmpty();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void modulesReturnsTheModulesOfTheFirstResult() throws Exception {
        server.enqueue(Fixtures.jsonResponse("instruments/qs_AAPL.json"));

        var modules = client.modules(Symbol.of("AAPL"), List.of("price", "summaryDetail", "quoteType"));

        var url = server.takeRequest().getRequestUrl();
        assertThat(url.encodedPath()).isEqualTo("/v10/finance/quoteSummary/AAPL");
        assertThat(url.queryParameter("modules")).isEqualTo("price,summaryDetail,quoteType");
        assertThat(url.queryParameter("formatted")).isEqualTo("false");
        assertThat(modules).isPresent();
        assertThat(modules.get()).containsKeys("price", "summaryDetail", "quoteType", "financialData");
        assertThat(modules.get().get("price").path("regularMarketPrice").isNumber()).isTrue();
    }

    @Test
    void theQuoteSummaryNotFoundCaptureIsNoResult() {
        server.enqueue(Captures.quoteSummary("qs-unknown").response());   // C9: 404 + quoteSummary envelope, code Not Found

        assertThat(client.modules(Symbol.of("NO_SUCH_SYMBOL_XYZ"), List.of("price"))).isEmpty();
    }

    @Test
    void aTwoHundredWithANullOrEmptyResultIsNoResult() {
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"quoteSummary\":{\"result\":null,\"error\":null}}"));
        assertThat(client.modules(Symbol.of("NOPE"), List.of("price"))).as("200 with null result").isEmpty();

        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"quoteSummary\":{\"result\":[],\"error\":null}}"));
        assertThat(client.modules(Symbol.of("NOPE"), List.of("price"))).as("200 with empty result").isEmpty();
    }

    @Test
    void anyOther404IsAnHttpException() {
        var others = Map.of(
                "an HTML 404 (Yahoo's error page)", new MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html")
                        .setBody(Fixtures.load("domain/industry_not_found.html")),
                "a non-JSON 404 (C15, a misrouted path)", Captures.chart("misroute").response(),
                "a {} 404", new MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json").setBody("{}"),
                "the finance-envelope Not Found 404", new MockResponse().setResponseCode(404)
                        .setHeader("Content-Type", "application/json").setBody(Fixtures.load("screener/predefined_unknown.json")),
                "a quoteSummary envelope with the not-found description but no code", new MockResponse().setResponseCode(404)
                        .setHeader("Content-Type", "application/json")
                        .setBody("{\"quoteSummary\":{\"result\":null,\"error\":{\"description\":\"Quote not found for symbol: NOPE\"}}}"));

        others.forEach((name, response) -> {
            server.enqueue(response);
            assertThatThrownBy(() -> client.modules(Symbol.of("NOPE"), List.of("price"))).as(name)
                    .isInstanceOfSatisfying(YFHttpException.class, e -> assertThat(e.status()).isEqualTo(404));
        });
    }

    @Test
    void aServerErrorPropagates() {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("boom"));
        assertThatThrownBy(() -> client.modules(Symbol.of("AAPL"), List.of("price")))
                .isInstanceOfSatisfying(YFHttpException.class, e -> assertThat(e.status()).isEqualTo(500));
    }
}
