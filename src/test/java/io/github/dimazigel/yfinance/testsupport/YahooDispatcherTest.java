package io.github.dimazigel.yfinance.testsupport;

import static org.assertj.core.api.Assertions.assertThat;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Pins the chart routing table later tests rely on: each request gets the named capture and its status. */
class YahooDispatcherTest {

    private MockWebServer server;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new YahooDispatcher());
        server.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @ParameterizedTest(name = "{0}?{1} -> {2}")
    @CsvSource({
        "NO_SUCH_SYMBOL_XYZ, range=1mo&interval=1d, unknown",
        // C7's body is byte-identical to C5's (delisted answers as unknown), so this row pins the 404 only
        "RIDE, range=1mo&interval=1d, delisted-ride",
        "VFIAX, range=5y&interval=1d, vfiax-5y-1d",
        "COARSE_XYZ, range=max&interval=1d, max-range-1d",
        "AAPL, range=5d&interval=60m, aapl-5d-60m",
        "AAPL, range=5d&interval=1h, aapl-5d-1h",
        "AAPL, period1=1&period2=2&interval=1m, cap-1m-at",
        "AAPL, period1=1&period2=2&interval=2m, cap-2m-at",
        "AAPL, period1=1&period2=2&interval=5m, cap-5m-at",
        "AAPL, period1=1&period2=2&interval=15m, cap-15m-at",
        "AAPL, period1=1&period2=2&interval=90m, cap-90m-at",
        "AAPL, range=2y&interval=5d, aapl-2y-5d",
        "AAPL, range=2y&interval=1wk, aapl-2y-1wk",
        "AAPL, range=1y&interval=1mo, aapl-2y-1mo",
        "AAPL, range=2y&interval=3mo, aapl-2y-3mo",
        "AAPL, period1=-2208988800&period2=2&interval=5d, aapl-max-5d",
        "AAPL, period1=-2208988800&period2=2&interval=1wk, aapl-max-1wk",
        "AAPL, period1=-2208988800&period2=2&interval=1mo, aapl-max-1mo",
        "AAPL, period1=-2208988800&period2=2&interval=3mo, aapl-max-3mo",
        "AAPL, range=1mo&interval=1d, max-period-1d",
        "MSFT, period1=1&period2=2&interval=1d, max-period-1d",
        "AAPL, range=5d&interval=30m, max-period-1d",
    })
    void chartRequestsGetTheirCapture(String symbol, String query, String caseId) throws Exception {
        var capture = Captures.chart(caseId);
        var request = new Request.Builder().url(server.url("/v8/finance/chart/" + symbol + "?" + query)).build();

        try (var response = new OkHttpClient().newCall(request).execute()) {
            assertThat(response.code()).isEqualTo(capture.status());
            assertThat(response.body().string()).isEqualTo(capture.body());
        }
    }
}
