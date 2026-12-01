package io.github.dimazigel.yfinance.internal.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import feign.Param;
import feign.RequestLine;
import io.github.dimazigel.yfinance.exception.YFAuthException;
import io.github.dimazigel.yfinance.exception.YFDataException;
import io.github.dimazigel.yfinance.exception.YFHttpException;
import io.github.dimazigel.yfinance.exception.YFRateLimitException;
import io.github.dimazigel.yfinance.exception.YFTransportException;
import io.github.dimazigel.yfinance.exception.YFinanceException;
import io.github.dimazigel.yfinance.http.AdaptiveRateLimitConfig;
import io.github.dimazigel.yfinance.http.RetryConfig;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The Feign boundary: request shape (path/query encoding, omitted nulls), the exception contract for
 * every failure class, and that the configured OkHttp client is used as is (timeouts, one attempt).
 */
class YahooFeignTest {

    interface ProbeApi {
        @RequestLine("GET /probe/{symbol}?range={range}&period1={period1}&modules={modules}&flag={flag}")
        JsonNode probe(@Param("symbol") String symbol, @Param("range") @Nullable String range,
                @Param("period1") @Nullable Long period1, @Param("modules") @Nullable String modules,
                @Param("flag") boolean flag);
    }

    private MockWebServer server;
    private final AtomicInteger attempts = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private ProbeApi api(OkHttpClient client) {
        return YahooFeign.of(client).target(ProbeApi.class, server.url("/"));
    }

    private OkHttpClient countingClient(Duration readTimeout) {
        return new OkHttpClient.Builder()
                .readTimeout(readTimeout)
                .addInterceptor(chain -> {
                    attempts.incrementAndGet();
                    return chain.proceed(chain.request());
                })
                .build();
    }

    private static HttpUrl sent(MockWebServer server) throws InterruptedException {
        return server.url(java.util.Objects.requireNonNull(server.takeRequest().getPath()));
    }

    @Test
    void pathAndQueryValuesRoundTrip() throws Exception {   // Review Focus 2
        server.enqueue(new MockResponse().setBody("{}"));
        server.enqueue(new MockResponse().setBody("{}"));
        var api = api(new OkHttpClient());

        api.probe("^GSPC", "1mo", null, "price,summaryDetail", true);
        RecordedRequest firstRequest = server.takeRequest();
        String firstPath = java.util.Objects.requireNonNull(firstRequest.getPath());
        HttpUrl first = server.url(firstPath);
        assertThat(first.pathSegments()).containsExactly("probe", "^GSPC");
        assertThat(first.queryParameter("range")).isEqualTo("1mo");
        assertThat(first.queryParameter("modules")).isEqualTo("price,summaryDetail");
        assertThat(first.queryParameter("flag")).isEqualTo("true");
        // wire form Yahoo is known to accept (live suite green); decoded assertions above stay unchanged
        assertThat(firstPath).contains("price%2CsummaryDetail");

        api.probe("EURUSD=X", null, 1700000000L, null, false);
        RecordedRequest secondRequest = server.takeRequest();
        String secondPath = java.util.Objects.requireNonNull(secondRequest.getPath());
        HttpUrl second = server.url(secondPath);
        assertThat(second.pathSegments()).containsExactly("probe", "EURUSD=X");
        assertThat(second.queryParameter("period1")).isEqualTo("1700000000");
        assertThat(secondPath).contains("EURUSD%3DX");
    }

    @Test
    void nullParamsAreOmittedFromTheQuery() throws Exception {   // Review Focus 1
        server.enqueue(new MockResponse().setBody("{}"));
        api(new OkHttpClient()).probe("AAPL", null, null, null, false);
        HttpUrl url = sent(server);
        assertThat(url.queryParameterNames()).containsExactly("flag");
    }

    @Test
    void successfulBodyDecodesToJson() {
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"quoteResponse\":{\"result\":[{\"symbol\":\"AAPL\",\"regularMarketPrice\":{\"raw\":1.5}}]}}"));
        JsonNode node = api(new OkHttpClient()).probe("AAPL", null, null, null, true);
        assertThat(node.path("quoteResponse").path("result").path(0).path("symbol").asString()).isEqualTo("AAPL");
    }

    @Test
    void httpErrorMessageIncludesStatusPathAndBody() {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("upstream boom details"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isInstanceOf(YFHttpException.class)
                .hasMessage("Yahoo Finance returned HTTP 500 for /probe/AAPL: upstream boom details")
                .satisfies(e -> {
                    assertThat(((YFHttpException) e).status()).isEqualTo(500);
                    assertThat(((YFHttpException) e).path()).isEqualTo("/probe/AAPL");
                    assertThat(((YFHttpException) e).yahooEnvelope()).isEmpty();   // D8: a non-JSON body has none
                    assertThat(((YFHttpException) e).yahooCode()).isEmpty();
                    assertThat(((YFHttpException) e).yahooDescription()).isEmpty();
                });
    }

    @Test
    void httpErrorMessageDecodesPathForEncodedSymbols() {   // final review, finding 5
        server.enqueue(new MockResponse().setResponseCode(500).setBody("upstream boom details"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("EURUSD=X", null, null, null, true))
                .isInstanceOf(YFHttpException.class)
                .hasMessage("Yahoo Finance returned HTTP 500 for /probe/EURUSD=X: upstream boom details")
                .satisfies(e -> assertThat(((YFHttpException) e).path()).isEqualTo("/probe/EURUSD=X"));
    }

    @Test
    void anEnvelopeExposesItsKeyCodeAndDescription() {   // D8
        server.enqueue(new MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json")
                .setBody("{\"chart\":{\"result\":null,\"error\":{\"code\":\"Not Found\","
                        + "\"description\":\"No data found, symbol may be delisted\"}}}"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("NOPE", null, null, null, true))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e.yahooEnvelope()).contains("chart");
                    assertThat(e.yahooCode()).contains("Not Found");
                    assertThat(e.yahooDescription()).contains("No data found, symbol may be delisted");
                    assertThat(e).hasMessage(
                            "Yahoo Finance returned HTTP 404 for /probe/NOPE: No data found, symbol may be delisted");
                });
    }

    @Test
    void aDescriptionIsKeptWhenTheCodeIsAbsent() {   // D8: quoteSummary's fallback (D9) needs it
        server.enqueue(new MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json")
                .setBody("{\"quoteSummary\":{\"result\":null,"
                        + "\"error\":{\"description\":\"Quote not found for symbol: XYZ\"}}}"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("XYZ", null, null, null, true))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e.yahooEnvelope()).contains("quoteSummary");
                    assertThat(e.yahooCode()).isEmpty();
                    assertThat(e.yahooDescription()).contains("Quote not found for symbol: XYZ");
                    assertThat(e).hasMessage(
                            "Yahoo Finance returned HTTP 404 for /probe/XYZ: Quote not found for symbol: XYZ");
                });
    }

    @Test
    void theScreenerMissIsRecordedUnderFinance() {   // D8
        server.enqueue(new MockResponse().setResponseCode(404).setHeader("Content-Type", "application/json")
                .setBody(Fixtures.load("screener/predefined_unknown.json")));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("NOPE", null, null, null, true))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e.yahooEnvelope()).contains("finance");
                    assertThat(e.yahooCode()).contains("Not Found");
                    assertThat(e.yahooDescription()).contains(
                            "No screener records found. Check if scrIds and marketRegion combination are correct");
                });
    }

    @Test
    void theFirstEnvelopeWithAnErrorWinsAndAKeyWithoutOneIsSkipped() {   // D8: "first top-level key whose error …"
        server.enqueue(new MockResponse().setResponseCode(400).setHeader("Content-Type", "application/json")
                .setBody("{\"meta\":{\"error\":{\"code\":\" \",\"description\":\"\"}},"
                        + "\"optionChain\":{\"result\":null,\"error\":{\"code\":\"Bad Request\"}},"
                        + "\"finance\":{\"error\":{\"code\":\"Not Found\",\"description\":\"later\"}}}"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e.yahooEnvelope()).contains("optionChain");
                    assertThat(e.yahooCode()).contains("Bad Request");
                    assertThat(e.yahooDescription()).isEmpty();
                    assertThat(e.getMessage()).startsWith("Yahoo Finance returned HTTP 400 for /probe/AAPL: {\"meta\"");
                });
    }

    @Test
    void aJsonBodyThatIsNotAnObjectHasNoEnvelope() {   // D8: only a top-level key can be an envelope
        server.enqueue(new MockResponse().setResponseCode(500).setHeader("Content-Type", "application/json")
                .setBody("[{\"error\":{\"code\":\"Not Found\",\"description\":\"in an array\"}}]"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e.yahooEnvelope()).isEmpty();
                    assertThat(e.yahooCode()).isEmpty();
                    assertThat(e.yahooDescription()).isEmpty();
                    assertThat(e).hasMessage("Yahoo Finance returned HTTP 500 for /probe/AAPL: "
                            + "[{\"error\":{\"code\":\"Not Found\",\"description\":\"in an array\"}}]");
                });
    }

    @Test
    void anHtmlErrorPageLeavesEnvelopeCodeAndDescriptionEmpty() {   // D8
        var html = "<!doctype html public \"-//W3C//DTD HTML 4.01//EN\"><html><head><title>Yahoo! - Error report</title></head></html>";
        server.enqueue(new MockResponse().setResponseCode(500).setBody(html));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isInstanceOfSatisfying(YFHttpException.class, e -> {
                    assertThat(e.yahooEnvelope()).isEmpty();
                    assertThat(e.yahooCode()).isEmpty();
                    assertThat(e.yahooDescription()).isEmpty();
                    assertThat(e).hasMessage("Yahoo Finance returned HTTP 500 for /probe/AAPL: HTML error page ("
                            + html.length() + " bytes)");
                });
    }

    @Test
    void rateLimitCarriesRetryAfter() {
        server.enqueue(new MockResponse().setResponseCode(429).setHeader("Retry-After", "12").setBody("slow down"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isInstanceOf(YFRateLimitException.class)
                .hasMessage("Yahoo Finance rate limit hit (HTTP 429) for /probe/AAPL: slow down")
                .satisfies(e -> assertThat(((YFRateLimitException) e).retryAfter()).contains(Duration.ofSeconds(12)));
    }

    @Test
    void rateLimitWithoutHeaderHasEmptyRetryAfter() {
        server.enqueue(new MockResponse().setResponseCode(429).setBody("slow down"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isInstanceOf(YFRateLimitException.class)
                .satisfies(e -> assertThat(((YFRateLimitException) e).retryAfter()).isEmpty());
    }

    @Test
    void emptyBodyIsADataException() {   // Review Focus 4
        server.enqueue(new MockResponse().setResponseCode(200));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFDataException.class)
                .hasMessage("Yahoo Finance returned an empty body");
    }

    @Test
    void malformedJsonIsADataException() {   // Review Focus 4
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody("{\"a\":"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFDataException.class)
                .hasMessage("Yahoo Finance returned malformed JSON for /probe/AAPL")
                .hasCauseInstanceOf(tools.jackson.core.JacksonException.class);
    }

    @Test
    void htmlPageInsteadOfJsonIsAnAuthException() {   // robustness review, item 10
        // The EU consent redirect and WAF block pages answer 200 text/html; naming that beats "malformed JSON".
        server.enqueue(new MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody("<html>consent page</html>"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFAuthException.class)
                .hasMessage("Yahoo returned an HTML page instead of JSON for /probe/AAPL (consent required or access blocked)");

        // ...and a page mislabelled as JSON is recognised by its first character
        server.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody("\n  <!DOCTYPE html><html></html>"));
        assertThatThrownBy(() -> api(new OkHttpClient()).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFAuthException.class)
                .hasMessageStartingWith("Yahoo returned an HTML page instead of JSON for /probe/AAPL");
    }

    @Test
    void aTextHtmlHeaderOnAJsonBodyStillDecodes() {   // review, minor 8: the body sniff decides, never the header alone
        server.enqueue(new MockResponse().setHeader("Content-Type", "text/html").setBody("{\"ok\":true}"));
        assertThat(api(new OkHttpClient()).probe("AAPL", null, null, null, true).path("ok").asBoolean()).isTrue();
    }

    @Test
    void pacingThatCannotFitTheCallTimeoutIsARateLimitException() {   // review recommendation
        // The limiter is degraded and the next slot is 12 s away; the call has 5 s. Failing fast is a
        // rate-limit condition, so callers' 429 handling (and retryAfter()) applies.
        var nowNanos = new AtomicLong();
        var limiter = new AdaptiveRateLimiter(
                new AdaptiveRateLimitConfig(true, Duration.ofMillis(500), Duration.ofSeconds(20), 2.0, 0.5, 0.0, 3),
                nowNanos::get, Instant::now, d -> nowNanos.addAndGet(d.toNanos()), () -> 0.0);
        limiter.onResponse(429, "12");
        var client = new OkHttpClient.Builder()
                .addInterceptor(new AdaptiveRateLimitInterceptor(limiter))
                .callTimeout(Duration.ofSeconds(5))
                .build();

        assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFRateLimitException.class)
                .hasMessage("Rate-limit pacing of 12000 ms exceeds the remaining call timeout for /probe/AAPL")
                .satisfies(e -> assertThat(((YFRateLimitException) e).retryAfter()).contains(Duration.ofSeconds(12)));
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void ioFailureIsATransportExceptionAfterOneAttempt() throws Exception {   // Review Focus 3
        var api = api(countingClient(Duration.ofSeconds(5)));
        server.shutdown();
        assertThatThrownBy(() -> api.probe("AAPL", null, null, null, true))
                .satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .hasCauseInstanceOf(java.io.IOException.class);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void clientTimeoutsAreTransportExceptions() {   // Review Focus 5
        server.enqueue(new MockResponse().setBody("{}").setBodyDelay(3, TimeUnit.SECONDS));
        var api = api(countingClient(Duration.ofMillis(300)));
        long start = System.nanoTime();
        assertThatThrownBy(() -> api.probe("AAPL", null, null, null, true))
                .satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .hasCauseInstanceOf(java.io.IOException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
        assertThat(attempts).hasValue(1);
    }

    @Test
    void disconnectDuringBodyIsATransportException() {   // final review, finding 1
        String body = "{\"quoteResponse\":{\"result\":[" + "{\"symbol\":\"AAPL\"},".repeat(4096) + "{\"symbol\":\"AAPL\"}]}}";
        server.enqueue(new MockResponse().setBody(body).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY));
        var api = api(countingClient(Duration.ofSeconds(5)));
        assertThatThrownBy(() -> api.probe("AAPL", null, null, null, true))
                .satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .hasCauseInstanceOf(java.io.IOException.class);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void interruptDuringA5xxBackoffIsARetryableTransportExceptionAndKeepsTheFlag() {   // Review Focus 5 (plan)
        server.enqueue(new MockResponse().setResponseCode(503));
        var client = new OkHttpClient.Builder()
                .addInterceptor(new TransientErrorRetryInterceptor(RetryConfig.defaults(), delay -> {
                    throw new InterruptedException();
                }))
                .build();
        boolean flagAfterCall;
        try {
            assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                    .isExactlyInstanceOf(YFTransportException.class)
                    .satisfies(e -> assertThat(((YFinanceException) e).isRetryable()).isTrue());
        } finally {
            flagAfterCall = Thread.interrupted();   // cleared here, so a regression cannot leak into later tests
        }
        assertThat(flagAfterCall).as("flag still set, cleared here").isTrue();
        assertThat(server.getRequestCount()).as("the backoff was interrupted before a second attempt").isEqualTo(1);
    }

    @Test
    void a5xxWhoseBackoffCannotFitIsAnHttpExceptionWithThatStatus() {   // D7
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "5").setBody("busy"));
        var client = new OkHttpClient.Builder()
                .addInterceptor(new TransientErrorRetryInterceptor(new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)), delay -> { }))
                .callTimeout(Duration.ofSeconds(1))
                .build();

        assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFHttpException.class)
                .hasMessage("Yahoo Finance returned HTTP 503 for /probe/AAPL: busy")   // Yahoo's body survives
                .satisfies(e -> {
                    assertThat(((YFHttpException) e).status()).isEqualTo(503);
                    assertThat(((YFHttpException) e).isRetryable()).isTrue();
                });
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void a5xxAfterAnAuthRetryIsAnHttpExceptionWhenItsBackoffCannotFitWhatTheFirstRoundLeft() {   // final review errors-2
        // The first round (a 401) took 6 s of a 10 s budget; AuthRetryInterceptor re-issues the request, and the 503's
        // 5 s backoff no longer fits. The caller gets that 503 with Yahoo's body, not a "Canceled" transport failure.
        server.enqueue(new MockResponse().setResponseCode(401));
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "5").setBody("busy"));
        server.enqueue(new MockResponse().setBody("{}"));
        var nowNanos = new AtomicLong();
        var client = new OkHttpClient.Builder()
                .addInterceptor(AuthRetryInterceptor.onRejectedCrumb(rejected -> nowNanos.set(Duration.ofSeconds(6).toNanos())))
                .addInterceptor(new TransientErrorRetryInterceptor(
                        new RetryConfig(3, Duration.ofMillis(100), Duration.ofSeconds(10)), delay -> { }, nowNanos::get))
                .callTimeout(Duration.ofSeconds(10))
                .build();

        assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                .isExactlyInstanceOf(YFHttpException.class)
                .hasMessage("Yahoo Finance returned HTTP 503 for /probe/AAPL: busy")
                .satisfies(e -> assertThat(((YFHttpException) e).status()).isEqualTo(503));
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void aCallCanceledDuringA5xxBackoffIsATransportException() {   // D7: "Canceled" still throws mid-sleep; D6 types it
        server.enqueue(new MockResponse().setResponseCode(503).setHeader("Retry-After", "3"));
        var call = new java.util.concurrent.atomic.AtomicReference<okhttp3.Call>();
        var client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    call.set(chain.call());
                    return chain.proceed(chain.request());
                })
                .addInterceptor(new TransientErrorRetryInterceptor(RetryConfig.defaults(), delay -> call.get().cancel()))
                .build();

        assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                .satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .cause().isInstanceOf(java.io.InterruptedIOException.class).hasMessage("Canceled");
        assertThat(server.getRequestCount()).as("canceled before a second attempt").isEqualTo(1);
    }

    @Test
    void interruptDuringAReadThatGetsNoBytesOverHttp1OnAVirtualThreadFailsAtOnceAndKeepsTheFlag() throws Exception {   // Task 3 review
        // HTTP/1.1: a virtual thread already blocked in the socket read fails at once with a SocketException. The
        // server seeing the request does not prove the caller has reached the read yet: an interrupt that lands
        // first fails at Okio's flag check with its InterruptedIOException. The flag is the signal either way.
        Interrupted run = interruptOnceTheRequestArrives(Thread.ofVirtual(), Duration.ofSeconds(30), neverAnswers());
        assertThat(run.protocol()).as("the call went over HTTP/1.1").isEqualTo(okhttp3.Protocol.HTTP_1_1);
        assertThat(run.error()).satisfies(YahooFeignTest::isTransportFailureOnProbe);
        assertThat(run.error().getCause()).satisfiesAnyOf(
                cause -> assertThat(cause).isExactlyInstanceOf(java.net.SocketException.class),
                cause -> assertThat(cause).isExactlyInstanceOf(java.io.InterruptedIOException.class)
                        .hasMessage("interrupted"));
        assertThat(run.flagSet()).as("interrupt flag after the call").isTrue();
        assertThat(run.afterInterrupt()).as("time from the interrupt to the failure, read timeout 30 s")
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void interruptDuringAReadThatGetsNoBytesOverHttp1OnAPlatformThreadWaitsForTheReadTimeoutAndKeepsTheFlag() throws Exception {   // Task 3 review
        // HTTP/1.1: the server never answers, so once the caller is blocked in the read no read returns for Okio to
        // check the flag before the next one; the interrupt goes unnoticed until the read timeout, which looks like
        // any timeout (YFTransportException's Javadoc). The server seeing the request does not prove the caller has
        // reached the read yet: an interrupt that lands first fails at once at Okio's flag check.
        Interrupted run = interruptOnceTheRequestArrives(Thread.ofPlatform(), Duration.ofSeconds(2), neverAnswers());
        assertThat(run.protocol()).as("the call went over HTTP/1.1").isEqualTo(okhttp3.Protocol.HTTP_1_1);
        assertThat(run.error()).satisfies(YahooFeignTest::isTransportFailureOnProbe);
        assertThat(run).satisfiesAnyOf(
                blocked -> {
                    assertThat(blocked.error().getCause()).isExactlyInstanceOf(java.net.SocketTimeoutException.class);
                    assertThat(blocked.afterInterrupt()).as("time from the interrupt to the failure, read timeout 2 s")
                            .isGreaterThan(Duration.ofSeconds(1));
                },
                early -> assertThat(early.error().getCause())
                        .isExactlyInstanceOf(java.io.InterruptedIOException.class).hasMessage("interrupted"));
        assertThat(run.flagSet()).as("interrupt flag after the call").isTrue();
    }

    @Test
    void interruptWhileTheBodyStreamsOverHttp1OnAPlatformThreadFailsAtTheNextReadAndKeepsTheFlag() throws Exception {   // PR #61 review
        // HTTP/1.1: Okio checks the flag before each socket read, so a platform thread fails as soon as the next bytes
        // arrive, with OkHttp's InterruptedIOException, long before the 30 s read timeout
        Interrupted run = interruptOnceTheRequestArrives(Thread.ofPlatform(), Duration.ofSeconds(30), streamingBody());
        assertThat(run.protocol()).as("the call went over HTTP/1.1").isEqualTo(okhttp3.Protocol.HTTP_1_1);

        assertThat(run.error()).satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .cause().isExactlyInstanceOf(java.io.InterruptedIOException.class).hasMessage("interrupted");
        assertThat(run.flagSet()).as("interrupt flag after the call").isTrue();
        assertThat(run.afterInterrupt()).as("time from the interrupt to the failure, read timeout 30 s")
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void interruptWhileTheBodyStreamsOverHttp1OnAVirtualThreadFailsAtOnceAndKeepsTheFlag() throws Exception {   // PR #61 review
        // HTTP/1.1: a virtual thread blocked in a read fails at once ("Closed by interrupt"); interrupted between two
        // reads, it fails at the next one with Okio's InterruptedIOException
        Interrupted run = interruptOnceTheRequestArrives(Thread.ofVirtual(), Duration.ofSeconds(30), streamingBody());
        assertThat(run.protocol()).as("the call went over HTTP/1.1").isEqualTo(okhttp3.Protocol.HTTP_1_1);

        assertThat(run.error()).satisfies(YahooFeignTest::isTransportFailureOnProbe);
        assertThat(run.error().getCause()).satisfiesAnyOf(
                cause -> assertThat(cause).isExactlyInstanceOf(java.net.SocketException.class)
                        .hasMessage("Closed by interrupt"),
                cause -> assertThat(cause).isExactlyInstanceOf(java.io.InterruptedIOException.class)
                        .hasMessage("interrupted"));
        assertThat(run.flagSet()).as("interrupt flag after the call").isTrue();
        assertThat(run.afterInterrupt()).as("time from the interrupt to the failure, read timeout 30 s")
                .isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void interruptWhileWaitingForTheAnswerOverHttp2FailsAtOnceOnEitherThreadKindAndKeepsTheFlag() throws Exception {   // PR #61 follow-up
        // HTTP/2, which Yahoo negotiates through ALPN: the caller waits on the stream (Http2Stream.waitForIo), not in
        // a socket read, so an interrupt fails it at once with OkHttp's InterruptedIOException on both thread kinds
        for (Thread.Builder kind : java.util.List.of(Thread.ofPlatform(), Thread.ofVirtual())) {
            try (var h2 = new MockWebServer()) {
                h2.setProtocols(java.util.List.of(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE));
                h2.start();
                Interrupted run = interruptOnceTheRequestArrives(h2, kind, http2Client(Duration.ofSeconds(30)), neverAnswers());

                assertThat(run.protocol()).as("the call went over HTTP/2").isEqualTo(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE);
                assertThat(run.error()).satisfies(YahooFeignTest::isTransportFailureOnProbe)
                        .hasCauseExactlyInstanceOf(java.io.InterruptedIOException.class);
                assertThat(run.flagSet()).as("interrupt flag after the call").isTrue();
                assertThat(run.afterInterrupt()).as("time from the interrupt to the failure, read timeout 30 s")
                        .isLessThan(Duration.ofSeconds(10));
            }
        }
    }

    @Test
    void interruptWhileTheBodyStreamsOverHttp2FailsOnEitherThreadKindAndKeepsTheFlag() throws Exception {   // PR #61 follow-up
        // The protocol-independent contract only: a retryable YFTransportException, the flag set, no wait for the
        // read timeout
        for (Thread.Builder kind : java.util.List.of(Thread.ofPlatform(), Thread.ofVirtual())) {
            try (var h2 = new MockWebServer()) {
                h2.setProtocols(java.util.List.of(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE));
                h2.start();
                Interrupted run = interruptOnceTheRequestArrives(h2, kind, http2Client(Duration.ofSeconds(30)), streamingBody());

                assertThat(run.protocol()).as("the call went over HTTP/2").isEqualTo(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE);
                assertThat(run.error()).satisfies(YahooFeignTest::isTransportFailureOnProbe)
                        .hasCauseInstanceOf(java.io.IOException.class);
                assertThat(run.flagSet()).as("interrupt flag after the call").isTrue();
                assertThat(run.afterInterrupt()).as("time from the interrupt to the failure, read timeout 30 s")
                        .isLessThan(Duration.ofSeconds(10));
            }
        }
    }

    /** A client that speaks HTTP/2 without TLS, as MockWebServer's {@code H2_PRIOR_KNOWLEDGE} does. */
    private static OkHttpClient http2Client(Duration readTimeout) {
        return new OkHttpClient.Builder().readTimeout(readTimeout)
                .protocols(java.util.List.of(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE)).build();
    }

    @Test
    void aThreadInterruptedBeforeTheCallOnAFreshConnectionGetsATransportExceptionAndKeepsTheFlag() throws Exception {   // PR #61 follow-up
        // The library's whole client (crumb handshake included) with an empty pool: OkHttp 5's fast-fallback connect
        // waits in LinkedBlockingDeque.poll, whose InterruptedException is thrown undeclared and clears the flag
        server.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                return new MockResponse().setBody("{}");
            }
        });
        var config = io.github.dimazigel.yfinance.http.EndpointConfig.production().withHosts(server.url("/"));
        var api = api(YahooClientFactory.apiClient(config));
        var error = new java.util.concurrent.atomic.AtomicReference<@Nullable Throwable>();
        var flagSet = new java.util.concurrent.atomic.AtomicBoolean();
        Thread worker = Thread.ofPlatform().unstarted(() -> {
            Thread.currentThread().interrupt();
            try {
                api.probe("AAPL", null, null, null, true);
            } catch (Throwable e) {
                error.set(e);
            } finally {
                flagSet.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        assertThat(worker.join(Duration.ofSeconds(30))).as("the call ended").isTrue();

        assertThat(error.get()).as("the call failed").isNotNull().satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .cause().isInstanceOf(java.io.InterruptedIOException.class);
        assertThat(flagSet.get()).as("interrupt flag after the call").isTrue();
    }

    @Test
    void anUndeclaredCheckedExceptionFromTheClientIsATransportException() {   // PR #61 follow-up
        var thrown = new Exception("thrown undeclared");
        var client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    throw YahooFeignTest.<RuntimeException>undeclared(thrown);
                })
                .build();

        assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                .satisfies(YahooFeignTest::isTransportFailureOnProbe)
                .cause().isExactlyInstanceOf(java.io.IOException.class).cause().isSameAs(thrown);
        assertThat(Thread.currentThread().isInterrupted()).as("no interrupt invented").isFalse();
    }

    @Test
    void anIllegalStateExceptionOnAnInterruptedThreadIsATransportExceptionAndKeepsTheFlag() {   // PR #61 residual
        // What OkHttp 5's BasePublicSuffixList.ensureLoaded throws (flag set again) to a thread interrupted while it
        // waits for another thread's first load of the public suffix list, needed to parse a Set-Cookie
        var thrown = new IllegalStateException("Unable to load PublicSuffixDatabase.list resource.");
        var client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    Thread.currentThread().interrupt();
                    throw thrown;
                })
                .build();
        boolean flagAfterCall;
        try {
            assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true))
                    .satisfies(YahooFeignTest::isTransportFailureOnProbe)
                    .cause().isExactlyInstanceOf(java.io.InterruptedIOException.class).cause().isSameAs(thrown);
        } finally {
            flagAfterCall = Thread.interrupted();   // cleared here, so a regression cannot leak into later tests
        }
        assertThat(flagAfterCall).as("flag still set, cleared here").isTrue();
    }

    @Test
    void anIllegalStateExceptionWithoutAnInterruptPassesThroughUntouched() {   // PR #61 residual
        var thrown = new IllegalStateException("a bug, not a transport failure");
        var client = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    throw thrown;
                })
                .build();

        assertThatThrownBy(() -> api(client).probe("AAPL", null, null, null, true)).isSameAs(thrown);
        assertThat(Thread.currentThread().isInterrupted()).as("no interrupt invented").isFalse();
    }

    /** Throws {@code e} without declaring it, as Kotlin code may. */
    @SuppressWarnings({"unchecked", "TypeParameterUnusedInFormals"})
    private static <E extends Throwable> E undeclared(Throwable e) throws E {
        throw (E) e;
    }

    /** A 200 KB body the server sends at 1 KB per 100 ms, so it is still streaming when the thread is interrupted. */
    private static MockResponse streamingBody() {
        return new MockResponse().setBody("{\"x\":\"" + "a".repeat(200_000) + "\"}")
                .throttleBody(1024, 100, TimeUnit.MILLISECONDS);
    }

    /** A server that reads the request and never answers. */
    private static MockResponse neverAnswers() {
        return new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE);
    }

    /** What a call did once its thread was interrupted, and the protocol its connection spoke. */
    private record Interrupted(Throwable error, boolean flagSet, Duration afterInterrupt, okhttp3.@Nullable Protocol protocol) {}

    /** {@link #interruptOnceTheRequestArrives(MockWebServer, Thread.Builder, OkHttpClient, MockResponse)} over HTTP/1.1. */
    private Interrupted interruptOnceTheRequestArrives(Thread.Builder kind, Duration readTimeout, MockResponse answer)
            throws Exception {
        return interruptOnceTheRequestArrives(server, kind, new OkHttpClient.Builder().readTimeout(readTimeout).build(), answer);
    }

    /**
     * Runs the probe through {@code client} on a fresh thread of {@code kind} against {@code target}, which answers
     * with {@code answer}, interrupts that thread once the request has arrived, and reports how the call ended. The
     * JUnit thread is never interrupted, and the join is bounded, so a hang fails instead of stalling.
     */
    private static Interrupted interruptOnceTheRequestArrives(MockWebServer target, Thread.Builder kind, OkHttpClient client,
            MockResponse answer) throws Exception {
        target.enqueue(answer);
        var protocol = new java.util.concurrent.atomic.AtomicReference<okhttp3.@Nullable Protocol>();
        var recording = client.newBuilder()
                .addNetworkInterceptor(chain -> {
                    protocol.set(chain.connection() == null ? null : chain.connection().protocol());
                    return chain.proceed(chain.request());
                })
                .build();
        var api = YahooFeign.of(recording).target(ProbeApi.class, target.url("/"));
        var error = new java.util.concurrent.atomic.AtomicReference<@Nullable Throwable>();
        var flagSet = new java.util.concurrent.atomic.AtomicBoolean();
        var endedAt = new AtomicLong();
        Thread worker = kind.unstarted(() -> {
            try {
                api.probe("AAPL", null, null, null, true);
            } catch (Throwable e) {
                error.set(e);
            } finally {
                endedAt.set(System.nanoTime());
                flagSet.set(Thread.currentThread().isInterrupted());
            }
        });
        worker.start();
        assertThat(target.takeRequest(5, TimeUnit.SECONDS)).as("the request reached the server").isNotNull();
        long interruptedAt = System.nanoTime();
        worker.interrupt();
        assertThat(worker.join(Duration.ofMillis(client.readTimeoutMillis()).plusSeconds(10))).as("the call ended").isTrue();
        Throwable thrown = error.get();
        assertThat(thrown).as("the call failed").isNotNull();
        return new Interrupted(java.util.Objects.requireNonNull(thrown), flagSet.get(),
                Duration.ofNanos(endedAt.get() - interruptedAt), protocol.get());
    }

    /** The decoded path, the fixed wording and retryability, whichever of the three I/O sites raised it. */
    private static void isTransportFailureOnProbe(Throwable e) {
        assertThat(e).isExactlyInstanceOf(YFTransportException.class)
                .hasMessage("I/O error calling Yahoo Finance for /probe/AAPL");
        assertThat(((YFTransportException) e).path()).contains("/probe/AAPL");
        assertThat(((YFTransportException) e).isRetryable()).isTrue();
    }
}
