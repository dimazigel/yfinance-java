package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dimazigel.yfinance.http.EndpointConfig;
import io.github.dimazigel.yfinance.internal.http.YahooClientFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Records {@code /v2/ratings/} answers (yfinance#3072) under src/test/resources/fixtures/ratings, with the
 * request {@code RatingsApi} sends: {@code CAPTURE_FIXTURES=1 ./gradlew integrationTest --rerun --tests
 * '*CaptureRatingsFixtures'}. {@code ratings_paged_AAPL_<offset>} are AAPL's list in pages of ten, to test paging: no surveyed
 * symbol reaches Yahoo's limit of 100.
 */
@Tag("live")
@EnabledIfEnvironmentVariable(named = "CAPTURE_FIXTURES", matches = "1")
class CaptureRatingsFixtures {

    @Test
    void capture() throws Exception {
        OkHttpClient client = YahooClientFactory.apiClient(EndpointConfig.production());
        Path out = Files.createDirectories(Path.of("src/test/resources/fixtures/ratings"));
        fetch(client, out.resolve("ratings_BKNG.json"), "BKNG", 100, 0);   // a price target from before its split
        for (var entry : Map.of("AAPL", "AAPL", "TTE_PA", "TTE.PA", "SPY", "SPY", "unknown", "NO_SUCH_SYMBOL_XYZ")
                .entrySet()) {
            fetch(client, out.resolve("ratings_" + entry.getKey() + ".json"), entry.getValue(), 100, 0);
        }
        for (int offset : List.of(0, 10, 20)) {
            fetch(client, out.resolve("ratings_paged_AAPL_" + offset + ".json"), "AAPL", 10, offset);
        }
    }

    private static void fetch(OkHttpClient client, Path file, String symbol, int limit,
            int offset) throws IOException,
            InterruptedException {
        HttpUrl url = HttpUrl.get("https://query1.finance.yahoo.com/v2/ratings/").newBuilder()
                .addQueryParameter("symbol", symbol).addQueryParameter("limit", String.valueOf(limit))
                .addQueryParameter("offset", String.valueOf(offset)).addQueryParameter("order_by", "fin_score")
                .addQueryParameter("desc", "true").addQueryParameter("exclude_noncurrent", "true").build();
        try (Response response = client.newCall(new Request.Builder().url(url).build()).execute()) {
            String body = response.body().string();
            // A refused or HTML answer must not replace a good fixture.
            assertThat(response.isSuccessful() && body.startsWith("{")).as("%s -> %d", symbol, response.code()).isTrue();
            Files.writeString(file, body);
            System.out.printf("CAPTURE %s offset=%d -> %d %d %s%n", symbol, offset, response.code(), body.length(),
                    body.substring(0, Math.min(700, body.length())));
        }
        Thread.sleep(500);
    }
}
