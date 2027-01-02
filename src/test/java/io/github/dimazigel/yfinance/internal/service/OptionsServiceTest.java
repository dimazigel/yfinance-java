package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.batch.SkipReason;
import io.github.dimazigel.yfinance.enums.OptionType;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFSkippedException;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.api.OptionsApi;
import io.github.dimazigel.yfinance.market.OptionChain;
import io.github.dimazigel.yfinance.testsupport.Captures;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OptionsServiceTest {

    private static final Symbol UNKNOWN = Symbol.of("NO_SUCH_SYMBOL_XYZ");
    /** An {@code optionChain} "Not Found" envelope; C8 answered without one, so it is written here. */
    private static final String NOT_FOUND_ENVELOPE =
            "{\"optionChain\":{\"result\":null,\"error\":{\"code\":\"Not Found\",\"description\":\"No data found\"}}}";

    private MockWebServer server;
    private OptionsService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new OptionsService(Fixtures.api(server, OptionsApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void parsesOptionChainFromTheRealFixture() throws Exception {
        server.enqueue(Fixtures.jsonResponse("options/options_AAPL.json"));

        var chain = service.getOptionChain(Symbol.of("AAPL")).orElseThrow();

        assertThat(chain.underlyingSymbol()).isEqualTo(Symbol.of("AAPL"));
        assertThat(chain.expirationDates()).hasSize(23)
                .startsWith(Instant.ofEpochSecond(1790553600), Instant.ofEpochSecond(1790726400));
        assertThat(chain.expiration()).isEqualTo(Instant.ofEpochSecond(1790553600));
        assertThat(chain.calls()).hasSize(36);
        assertThat(chain.puts()).hasSize(36);

        // Every contract, regardless of survey result, is identified by these four by construction.
        assertThat(chain.calls()).allSatisfy(c -> {
            assertThat(c.contractSymbol()).isNotBlank();
            assertThat(c.type()).isEqualTo(OptionType.CALL);
            assertThat(c.strike()).isNotNull();
            assertThat(c.expiration()).isEqualTo(chain.expiration());
        });
        assertThat(chain.puts()).allSatisfy(p -> assertThat(p.type()).isEqualTo(OptionType.PUT));

        var firstItmCall = chain.calls().stream().filter(c -> c.inTheMoney()).findFirst().orElseThrow();
        assertThat(firstItmCall.contractSymbol()).isEqualTo("AAPL260928C00250000");
        assertThat(firstItmCall.strike()).isEqualByComparingTo("250.0");
        assertThat(firstItmCall.inTheMoney()).isTrue();

        // Keys the per-row survey found in 100% of 987 live contracts: non-null.
        assertThat(firstItmCall.currency()).isEqualTo(QuoteCurrency.of("USD"));
        assertThat(firstItmCall.lastPrice()).isEqualByComparingTo("89.85");
        assertThat(firstItmCall.change()).isEqualByComparingTo("9.389999");
        assertThat(firstItmCall.changePercent()).as("wire 11.670394 % stored as a fraction").isEqualByComparingTo("0.11670394");
        assertThat(firstItmCall.ask()).isEqualByComparingTo("92.7");
        assertThat(firstItmCall.contractSize()).isEqualTo("REGULAR");
        assertThat(firstItmCall.lastTradeDate()).isEqualTo(Instant.ofEpochSecond(1790354792));
        assertThat(firstItmCall.impliedVolatility()).isEqualByComparingTo("2.24365673461914");

        // Keys the survey found short of 100% (bid 99.7%, openInterest 97.2%, volume 95.4%): Optional,
        // but present on this contract.
        assertThat(firstItmCall.bid()).isPresent();
        assertThat(firstItmCall.bid().orElseThrow()).isEqualByComparingTo("89.25");
        assertThat(firstItmCall.openInterest()).contains(1L);
        assertThat(firstItmCall.volume()).contains(1L);

        RecordedRequest req = server.takeRequest();
        assertThat(req.getRequestUrl().encodedPath()).isEqualTo("/v7/finance/options/AAPL");
        assertThat(req.getRequestUrl().queryParameter("date")).isNull();
    }

    @Test
    void requestsAndParsesANonNearestExpiration() throws Exception {
        server.enqueue(Fixtures.jsonResponse("options/options_AAPL_1790726400.json"));

        var chain = service.getOptionChain(Symbol.of("AAPL"), Instant.ofEpochSecond(1790726400)).orElseThrow();

        assertThat(chain.expiration()).isEqualTo(Instant.ofEpochSecond(1790726400));
        assertThat(chain.calls()).hasSize(36);
        assertThat(chain.puts()).hasSize(37);
        assertThat(chain.calls()).allSatisfy(c -> assertThat(c.expiration()).isEqualTo(chain.expiration()));

        RecordedRequest req = server.takeRequest();
        assertThat(req.getRequestUrl().queryParameter("date")).isEqualTo("1790726400");
    }

    @Test
    void readsEveryExpirationFromOneAnswer() throws Exception {
        server.enqueue(Fixtures.jsonResponse("options/options_all_PLUG.json"));

        List<OptionChain> chains = service.getAllOptionChains(Symbol.of("PLUG"));

        assertThat(chains).hasSize(10);
        assertThat(chains).extracting(OptionChain::expiration).isEqualTo(chains.getFirst().expirationDates());
        assertThat(chains).allSatisfy(chain -> {
            assertThat(chain.underlyingSymbol()).isEqualTo(Symbol.of("PLUG"));
            assertThat(chain.expirationDates()).hasSize(10);
            assertThat(chain.calls()).isNotEmpty().allSatisfy(c -> assertThat(c.expiration()).isEqualTo(chain.expiration()));
            assertThat(chain.puts()).allSatisfy(p -> assertThat(p.expiration()).isEqualTo(chain.expiration()));
        });
        assertThat(chains).extracting(c -> c.calls().size()).containsExactly(4, 12, 4, 4, 1, 3, 9, 6, 12, 9);
        assertThat(chains).extracting(c -> c.puts().size()).containsExactly(4, 12, 4, 3, 0, 3, 9, 6, 12, 9);
        assertThat(server.takeRequest().getPath()).isEqualTo("/v7/finance/options/PLUG?getAllData=true");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void allExpirationsOfASymbolWithoutOptionsOrUnknown() {
        server.enqueue(Fixtures.jsonResponse("options/options_empty.json"));
        assertThat(service.getAllOptionChains(Symbol.of("SAP.DE"))).isEmpty();

        server.enqueue(Captures.options("options-unknown").response());
        assertThatThrownBy(() -> service.getAllOptionChains(UNKNOWN))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA));

        server.enqueue(new MockResponse().setResponseCode(404).setBody(NOT_FOUND_ENVELOPE));
        assertThatThrownBy(() -> service.getAllOptionChains(UNKNOWN)).isInstanceOf(YFSkippedException.class);
    }

    @Test
    void expirationsTheWholeChainLacksAreAskedForOneByOne() throws Exception {
        server.enqueue(chainsFor(1, 3));
        server.enqueue(chainsFor(2));
        server.enqueue(chainsFor(1));   // asked for 4: another expiration's chain
        server.enqueue(chainsFor());    // asked for 5: no chain at all

        assertThat(service.getAllOptionChains(Symbol.of("AAPL"))).extracting(chain -> chain.expiration().getEpochSecond())
                .containsExactly(1L, 2L, 3L);

        assertThat(server.takeRequest().getPath()).isEqualTo("/v7/finance/options/AAPL?getAllData=true");
        assertThat(server.takeRequest().getPath()).isEqualTo("/v7/finance/options/AAPL?date=2");
        assertThat(server.takeRequest().getPath()).isEqualTo("/v7/finance/options/AAPL?date=4");
        assertThat(server.takeRequest().getPath()).isEqualTo("/v7/finance/options/AAPL?date=5");
        assertThat(server.getRequestCount()).isEqualTo(4);
    }

    /** An answer listing the expirations 1 to 5 with a chain for each of {@code expirations}. */
    private static MockResponse chainsFor(int... expirations) {
        String chains = Arrays.stream(expirations).mapToObj("""
                {
                  "expirationDate": %d,
                  "calls": [],
                  "puts": []
                }
                """::formatted).collect(Collectors.joining(","));
        return new MockResponse().setBody("""
                {
                  "optionChain": {
                    "result": [
                      {
                        "underlyingSymbol": "AAPL",
                        "expirationDates": [1, 2, 3, 4, 5],
                        "options": [
                          %s
                        ]
                      }
                    ],
                    "error": null
                  }
                }
                """.formatted(chains));
    }

    @Test
    void anEmptyOptionsEntryIsADataError() {
        for (int i = 0; i < 2; i++) {
            server.enqueue(new MockResponse().setBody("""
                    {
                      "optionChain": {
                        "result": [
                          {
                            "underlyingSymbol": "AAPL",
                            "expirationDates": [1],
                            "options": [null]
                          }
                        ],
                        "error": null
                      }
                    }
                    """));
        }
        assertThatThrownBy(() -> service.getOptionChain(Symbol.of("AAPL"))).isExactlyInstanceOf(YFDataException.class);
        assertThatThrownBy(() -> service.getAllOptionChains(Symbol.of("AAPL"))).isExactlyInstanceOf(YFDataException.class);
    }

    @Test
    void emptyExpirationDatesYieldNoChain() {
        server.enqueue(Fixtures.jsonResponse("options/options_empty.json"));

        assertThat(service.getOptionChain(Symbol.of("SAP.DE"))).isEmpty();
    }

    @Test
    void unknownUnderlyingIsSkipped() {
        // C8 at its recorded status: a 200 whose result is empty.
        server.enqueue(Captures.options("options-unknown").response());

        assertThatThrownBy(() -> service.getOptionChain(UNKNOWN))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.symbol()).isEqualTo(UNKNOWN);
                    assertThat(e.field()).isEqualTo("Yahoo returned no option chain");
                    assertThat(e).hasNoCause();
                });
    }

    @Test
    void aMissingResultIsSkippedLikeAnEmptyOne() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{\"optionChain\":{\"result\":null,\"error\":null}}"));

        assertThatThrownBy(() -> service.getOptionChain(UNKNOWN))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA));
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 200})
    void theOptionsNotFoundEnvelopeIsSkippedAtEitherStatus(int status) {
        // 404 exercises the OptionsService catch, 200 the OptionsMapper check.
        server.enqueue(new MockResponse().setResponseCode(status).setBody(NOT_FOUND_ENVELOPE));

        assertThatThrownBy(() -> service.getOptionChain(UNKNOWN))
                .isInstanceOfSatisfying(YFSkippedException.class, e -> {
                    assertThat(e.reason()).isEqualTo(SkipReason.NO_DATA);
                    assertThat(e.field()).isEqualTo("No data found");
                    if (status == 404) {
                        assertThat(e).hasCauseInstanceOf(YFHttpException.class);
                    } else {
                        assertThat(e).hasNoCause();
                    }
                });
    }

    @Test
    void anotherOptionsEnvelopeErrorStaysADataError() {
        // Only "Not Found" is a skip; any other code with no result is Yahoo's error, surfaced verbatim.
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"optionChain\":{\"result\":null,\"error\":{\"code\":\"Bad Request\",\"description\":\"Invalid date\"}}}"));

        assertThatThrownBy(() -> service.getOptionChain(Symbol.of("AAPL")))
                .isExactlyInstanceOf(YFDataException.class)
                .hasMessage("Yahoo error for AAPL: Invalid date");
    }

    @Test
    void notFoundElsewhereOnOptionsStaysAnHttpException() {
        server.enqueue(new MockResponse().setResponseCode(404).setHeader("Content-Type", "text/html")
                .setBody("<!doctype html><html><body>Not Found</body></html>"));
        assertThatThrownBy(() -> service.getOptionChain(UNKNOWN))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e).isExactlyInstanceOf(YFHttpException.class);
                    assertThat(e.status()).isEqualTo(404);
                });

        server.enqueue(new MockResponse().setResponseCode(404).setBody(Fixtures.load("screener/predefined_unknown.json")));
        assertThatThrownBy(() -> service.getOptionChain(UNKNOWN))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e).isExactlyInstanceOf(YFHttpException.class);
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.yahooEnvelope()).contains("finance");
                    assertThat(e.yahooCode()).contains("Not Found");
                });

        // A 404 under the optionChain envelope counts only with the "Not Found" code.
        server.enqueue(new MockResponse().setResponseCode(404).setBody(
                "{\"optionChain\":{\"result\":null,\"error\":{\"code\":\"Bad Request\",\"description\":\"Invalid input\"}}}"));
        assertThatThrownBy(() -> service.getOptionChain(UNKNOWN))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e).isExactlyInstanceOf(YFHttpException.class);
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.yahooEnvelope()).contains("optionChain");
                    assertThat(e.yahooCode()).contains("Bad Request");
                });
    }

    @Test
    void getExpirationDatesIsEmptyWhenThereIsNoChain() {
        server.enqueue(Fixtures.jsonResponse("options/options_empty.json"));

        assertThat(service.getExpirationDates(Symbol.of("SAP.DE"))).isEmpty();
    }

    @Test
    void dropsAContractMissingA100PercentKeyAndLogsTheCount() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(
                "{\"optionChain\":{\"result\":[{\"underlyingSymbol\":\"AAPL\","
                        + "\"expirationDates\":[1714752000],"
                        + "\"options\":[{\"expirationDate\":1714752000,"
                        + "\"calls\":["
                        + "{\"contractSymbol\":\"AAPL240503C00190000\",\"strike\":190.0,\"currency\":\"USD\","
                        + "\"lastPrice\":3.25,\"change\":0.15,\"percentChange\":4.8,\"volume\":12000,"
                        + "\"openInterest\":34000,\"bid\":3.2,\"ask\":3.3,\"contractSize\":\"REGULAR\","
                        + "\"expiration\":1714752000,\"lastTradeDate\":1714680000,\"impliedVolatility\":0.2351,"
                        + "\"inTheMoney\":true},"
                        + "{\"contractSymbol\":\"AAPL240503C00200000\",\"strike\":200.0,"
                        + "\"lastPrice\":1.1,\"change\":0.05,\"percentChange\":4.8,\"ask\":1.2,"
                        + "\"contractSize\":\"REGULAR\",\"expiration\":1714752000,\"lastTradeDate\":1714680000,"
                        + "\"impliedVolatility\":0.21,\"inTheMoney\":false}],"
                        + "\"puts\":[]}]}],\"error\":null}}"));

        try (var log = LogCapture.ofLibrary()) {
            var chain = service.getOptionChain(Symbol.of("AAPL")).orElseThrow();

            // The second call has no "currency", a 100% key, so it is dropped.
            assertThat(chain.calls()).hasSize(1);
            assertThat(chain.calls().getFirst().contractSymbol()).isEqualTo("AAPL240503C00190000");
            assertThat(chain.calls().getFirst().changePercent()).as("wire 4.8 % stored as a fraction")
                    .isEqualByComparingTo("0.048");
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m)
                    .isEqualTo("Dropped 1 of 2 contracts without a complete required field"));
        }
    }
}
