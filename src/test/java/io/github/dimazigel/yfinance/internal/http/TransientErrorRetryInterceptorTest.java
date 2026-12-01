package io.github.dimazigel.yfinance.internal.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.http.RetryConfig;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TransientErrorRetryInterceptorTest {

    private MockWebServer server;
    private final List<Duration> sleeps = new ArrayList<>();
    private Runnable onSleep = () -> { };

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private OkHttpClient client(RetryConfig config) {
        return new OkHttpClient.Builder()
                .addInterceptor(new TransientErrorRetryInterceptor(config, d -> { sleeps.add(d); onSleep.run(); }))
                .build();
    }

    private int call(OkHttpClient client) throws Exception {
        try (var response = open(client)) {
            return response.code();
        }
    }

    /** The call's response, left open for the caller to read and close. */
    private Response open(OkHttpClient client) throws Exception {
        return client.newCall(new Request.Builder().url(server.url("/v1/finance/lookup")).build()).execute();
    }

    @Test
    void retriesServerErrorsWithExponentialBackoff() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("<html>Yahoo! - Error report</html>"));
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setResponseCode(200));

        int code = call(client(new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(5))));

        assertThat(code).isEqualTo(200);
        assertThat(server.getRequestCount()).isEqualTo(3);
        assertThat(sleeps).containsExactly(Duration.ofMillis(100), Duration.ofMillis(200));
    }

    @Test
    void givesUpAfterMaxAttemptsAndReturnsTheLastResponse() throws Exception {
        for (int i = 0; i < 3; i++) {
            server.enqueue(new MockResponse().setResponseCode(502));
        }

        int code = call(client(new RetryConfig(3, Duration.ofMillis(1), Duration.ofSeconds(1))));

        assertThat(code).isEqualTo(502);
        assertThat(server.getRequestCount()).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
    }

    @Test
    void doesNotRetryClientErrorsOrRateLimits() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThat(call(client(RetryConfig.defaults()))).isEqualTo(404);

        server.enqueue(new MockResponse().setResponseCode(429));
        assertThat(call(client(RetryConfig.defaults()))).isEqualTo(429); // the rate limiter's job

        assertThat(server.getRequestCount()).isEqualTo(2);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void honoursRetryAfterAndCapsTheDelay() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "2"));
        server.enqueue(new MockResponse().setResponseCode(503));
        server.enqueue(new MockResponse().setResponseCode(200));

        call(client(new RetryConfig(3, Duration.ofSeconds(2), Duration.ofSeconds(3))));

        // attempt 2 honours Retry-After (2 s, under the cap); attempt 3 would back off 4 s, capped to 3 s;
        // both waits run in 1 s slices so a cancelled call is noticed promptly
        assertThat(sleeps).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(1),
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));
    }

    @Test
    void disabledConfigNeverRetries() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500));

        assertThat(call(client(RetryConfig.disabled()))).isEqualTo(500);
        assertThat(server.getRequestCount()).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void configIsValidated() {
        assertThatThrownBy(() -> new RetryConfig(0, Duration.ofMillis(1), Duration.ofMillis(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryConfig(2, Duration.ofSeconds(2), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(RetryConfig.defaults().maxAttempts()).isEqualTo(3);
        assertThat(RetryConfig.disabled().maxAttempts()).isEqualTo(1);
    }

    @Test
    void warnsOnceWhenGivingUp() throws Exception {
        for (int i = 0; i < 3; i++) {
            server.enqueue(new MockResponse().setResponseCode(503));
        }
        try (var log = io.github.dimazigel.yfinance.testsupport.LogCapture.of(TransientErrorRetryInterceptor.class)) {
            call(client(new RetryConfig(3, Duration.ofMillis(10), Duration.ofSeconds(1))));

            assertThat(log.messages(ch.qos.logback.classic.Level.WARN)).singleElement().satisfies(m -> assertThat(m)
                    .isEqualTo("Giving up on /v1/finance/lookup after 3 attempts (last HTTP 503, waited 30 ms in total)"));
            assertThat(log.messages(ch.qos.logback.classic.Level.DEBUG)).hasSize(2); // one per retry
        }
    }

    @Test
    void backoffSleepsInSlicesAndStopsWhenTheCallIsCanceled() {   // review, minor 6
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "3"));
        var client = client(new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)));
        okhttp3.Call call = client.newCall(new Request.Builder().url(server.url("/v1/finance/lookup")).build());
        onSleep = call::cancel;   // the caller gives up during the first slice

        assertThatThrownBy(call::execute).isInstanceOf(java.io.InterruptedIOException.class).hasMessage("Canceled");

        assertThat(sleeps).as("one 1 s slice, then the cancel is noticed").containsExactly(Duration.ofSeconds(1));
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void returnsTheServerErrorWhenTheBackoffCannotFitTheCallTimeout() throws Exception {   // D7
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "5").setBody("busy"));
        var client = new OkHttpClient.Builder()
                .addInterceptor(new TransientErrorRetryInterceptor(new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)), sleeps::add))
                .callTimeout(Duration.ofSeconds(1))
                .build();

        try (var log = LogCapture.of(TransientErrorRetryInterceptor.class); Response r = open(client)) {
            assertThat(r.code()).isEqualTo(503);
            assertThat(r.body().string()).as("the 5xx goes back open, body intact").isEqualTo("busy");
            assertThat(sleeps).as("no point sleeping into a certain timeout").isEmpty();
            assertThat(server.getRequestCount()).isEqualTo(1);
            assertThat(log.messages(Level.WARN)).singleElement().asString().startsWith("Giving up on /")
                    .isEqualTo("Giving up on /v1/finance/lookup after 1 attempts (last HTTP 503, waited 0 ms in total)");
        }
    }

    @Test
    void aReissuedRequestKeepsTheBudgetItsFirstRoundSpent() throws Exception {   // final review errors-2
        // The first round (pacing plus a 401) took 6 s of a 10 s budget; AuthRetryInterceptor re-issues the request,
        // and the 503's 5 s backoff no longer fits: the 503 is the answer, not a sleep into the timeout.
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "5").setBody("busy"));
        server.enqueue(new MockResponse().setResponseCode(200));
        var clock = new AtomicLong();
        var client = new OkHttpClient.Builder()
                .addInterceptor(AuthRetryInterceptor.onRejectedCrumb(rejected -> clock.set(Duration.ofSeconds(6).toNanos())))
                .addInterceptor(new TransientErrorRetryInterceptor(
                        new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)), sleeps::add, clock::get))
                .callTimeout(Duration.ofSeconds(10))
                .build();

        try (Response r = open(client)) {
            assertThat(r.code()).isEqualTo(503);
            assertThat(r.body().string()).isEqualTo("busy");
        }
        assertThat(sleeps).as("the first round's 6 s count against the budget").isEmpty();
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void theGiveUpLineCountsOnlyTheBackoffsActuallySlept() throws Exception {   // D7
        server.enqueue(new MockResponse().setResponseCode(502));                              // 100 ms backoff: fits
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "5")); // 5 s: does not
        // a stopped clock, so whether each backoff fits never depends on how fast the first request ran
        var client = new OkHttpClient.Builder()
                .addInterceptor(new TransientErrorRetryInterceptor(new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)), sleeps::add, () -> 0L))
                .callTimeout(Duration.ofSeconds(1))
                .build();

        try (var log = LogCapture.of(TransientErrorRetryInterceptor.class)) {
            assertThat(call(client)).isEqualTo(503);
            assertThat(sleeps).containsExactly(Duration.ofMillis(100));
            assertThat(server.getRequestCount()).isEqualTo(2);
            assertThat(log.messages(Level.WARN)).singleElement().isEqualTo(
                    "Giving up on /v1/finance/lookup after 2 attempts (last HTTP 503, waited 100 ms in total)");
            assertThat(log.messages(Level.DEBUG)).as("one retry line, for the backoff that ran").hasSize(1);
        }
    }

    @Test
    void noWarningWhenRetriesAreDisabled() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500));
        try (var log = io.github.dimazigel.yfinance.testsupport.LogCapture.of(TransientErrorRetryInterceptor.class)) {
            call(client(RetryConfig.disabled()));
            assertThat(log.events()).isEmpty(); // the user opted out; the exception says what happened
        }
    }
}
