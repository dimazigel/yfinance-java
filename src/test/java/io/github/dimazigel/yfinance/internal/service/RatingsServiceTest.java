package io.github.dimazigel.yfinance.internal.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.fundamentals.AnalystRating;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.internal.api.RatingsApi;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.Instruments;
import java.time.LocalDate;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RatingsServiceTest {

    private static final Equity AAPL = Instruments.equity("AAPL");

    private MockWebServer server;
    private RatingsService service;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        service = new RatingsService(Fixtures.api(server, RatingsApi.class));
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void mapsEveryFirmsLatestRatingInYahoosOrder() throws Exception {
        server.enqueue(Fixtures.jsonResponse("ratings/ratings_AAPL.json"));

        var ratings = service.getTopAnalysts(AAPL);

        assertThat(ratings).hasSize(24);
        AnalystRating first = ratings.getFirst();
        assertThat(first.firm()).isEqualTo("Wedbush");
        assertThat(first.overallScore().orElseThrow()).isEqualByComparingTo("71.52882340001614");
        assertThat(first.directionScore().orElseThrow()).isEqualByComparingTo("75.43983293157382");
        assertThat(first.priceTargetScore().orElseThrow()).isEqualByComparingTo("93.44527226278633");
        assertThat(first.rating()).contains("Outperform");
        assertThat(first.priceTarget().orElseThrow()).isEqualByComparingTo("400");
        assertThat(first.date()).contains(LocalDate.of(2026, 6, 26));
        assertThat(ratings).filteredOn(r -> r.priceTarget().isEmpty()).as("firms without a price target").hasSize(2);

        var url = server.takeRequest().getRequestUrl();
        assertThat(url.encodedPath()).isEqualTo("/v2/ratings/");
        assertThat(url.queryParameter("symbol")).isEqualTo("AAPL");
        assertThat(url.queryParameter("limit")).isEqualTo("100");
        assertThat(url.queryParameter("offset")).isEqualTo("0");
        assertThat(url.queryParameter("order_by")).isEqualTo("fin_score");
        assertThat(url.queryParameter("desc")).isEqualTo("true");
        assertThat(url.queryParameter("exclude_noncurrent")).isEqualTo("true");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void pagesByTheNumberOfRowsReadUntilTheTotal() throws Exception {
        for (int offset : new int[] {0, 10, 20}) {
            server.enqueue(Fixtures.jsonResponse("ratings/ratings_paged_AAPL_" + offset + ".json"));
        }

        assertThat(service.getTopAnalysts(AAPL)).hasSize(24);

        for (String offset : new String[] {"0", "10", "20"}) {
            assertThat(server.takeRequest().getRequestUrl().queryParameter("offset")).isEqualTo(offset);
        }
        assertThat(server.getRequestCount()).isEqualTo(3);
    }

    @Test
    void aSymbolWithoutRatingsIsAnEmptyListFromOneRequest() {
        server.enqueue(Fixtures.jsonResponse("ratings/ratings_SPY.json"));

        assertThat(service.getTopAnalysts(Instruments.equity("SPY"))).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void anEmptyPageEndsThePagingWhateverTheTotalSays() {
        server.enqueue(json("{\"items\":[],\"total\":24}"));

        assertThat(service.getTopAnalysts(AAPL)).isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void pagingStopsAfterTenRequests() {
        for (int i = 0; i < 11; i++) {
            server.enqueue(json("{\"items\":[{\"analyst\":\"Firm " + i + "\"}],\"total\":1000}"));
        }

        assertThat(service.getTopAnalysts(AAPL)).hasSize(10);
        assertThat(server.getRequestCount()).isEqualTo(10);
    }

    @Test
    void aRowWithoutAFirmIsDropped() {
        server.enqueue(json("{\"items\":[{\"rating_current\":\"Buy\"},{\"analyst\":\"UBS\"}],\"total\":2}"));

        assertThat(service.getTopAnalysts(AAPL)).extracting(AnalystRating::firm).containsExactly("UBS");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void anAnswerWithoutItemsIsMalformed() {
        server.enqueue(json("{}"));

        assertThatThrownBy(() -> service.getTopAnalysts(AAPL)).isInstanceOf(YFDataException.class);
    }

    @Test
    void thePriceTargetIsTheSplitAdjustedOne() {
        // BKNG split 25 for 1 in April 2026: Keybanc's February target is 6500 as announced, 260 adjusted.
        server.enqueue(Fixtures.jsonResponse("ratings/ratings_BKNG.json"));

        var keybanc = service.getTopAnalysts(Instruments.equity("BKNG")).stream()
                .filter(r -> r.firm().equals("Keybanc")).findFirst().orElseThrow();

        assertThat(keybanc.priceTarget().orElseThrow()).isEqualByComparingTo("260");
    }

    @Test
    void aBlankRatingIsAbsent() {
        server.enqueue(json("{\"items\":[{\"analyst\":\"UBS\",\"rating_current\":\"\"}],\"total\":1}"));

        assertThat(service.getTopAnalysts(AAPL).getFirst().rating()).isEmpty();
    }

    @Test
    void withoutATotalAFullPageIsFollowedByAnother() {
        var full = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            full.append(i == 0 ? "" : ",").append("{\"analyst\":\"Firm ").append(i).append("\"}");
        }
        server.enqueue(json("{\"items\":[" + full + "]}"));
        server.enqueue(json("{\"items\":[{\"analyst\":\"UBS\"}]}"));

        assertThat(service.getTopAnalysts(AAPL)).hasSize(101);
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void aFirmRepeatedOnALaterPageComesBackOnce() {
        server.enqueue(json("{\"items\":[{\"analyst\":\"UBS\"}],\"total\":2}"));
        server.enqueue(json("{\"items\":[{\"analyst\":\"UBS\"}],\"total\":2}"));

        assertThat(service.getTopAnalysts(AAPL)).extracting(AnalystRating::firm).containsExactly("UBS");
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }
}
