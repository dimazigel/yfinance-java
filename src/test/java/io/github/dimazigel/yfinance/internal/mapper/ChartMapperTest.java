package io.github.dimazigel.yfinance.internal.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.internal.dto.chart.ChartResponse;
import io.github.dimazigel.yfinance.internal.http.YahooJsonMapper;
import io.github.dimazigel.yfinance.market.PriceBar;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Pins how {@link ChartMapper} maps a decoded chart answer's volume (D18). */
class ChartMapperTest {

    private static final Symbol AAPL = Symbol.of("AAPL");

    @Test
    void volumeIsKeptOnlyAsAWholeNonNegativeLong() {
        ChartResponse response = YahooJsonMapper.create().readValue(sixCompleteBars(
                "[1.0, 1.5, 9.3e18, -1, null, {\"raw\": 7}]"), ChartResponse.class);

        try (var log = LogCapture.of(ChartMapper.class)) {
            assertThat(ChartMapper.toPriceHistory(response, AAPL).bars()).extracting(PriceBar::volume)
                    .containsExactly(Optional.of(1L), Optional.empty(), Optional.empty(), Optional.empty(),
                            Optional.empty(), Optional.of(7L));
            // null is absent, not dropped: four empties, three counted drops
            assertThat(log.messages(Level.DEBUG))
                    .containsExactly("Dropped volume of 3 of 6 bars: not a whole number in range");
        }
    }

    /** A 200 chart answer with a complete {@code meta} and six bars of complete OHLC carrying {@code volumeJson}. */
    private static String sixCompleteBars(String volumeJson) {
        return "{\"chart\":{\"result\":[{\"meta\":{\"currency\":\"USD\",\"symbol\":\"AAPL\","
                + "\"exchangeName\":\"NMS\",\"fullExchangeName\":\"NasdaqGS\",\"instrumentType\":\"EQUITY\","
                + "\"firstTradeDate\":345479400,\"regularMarketTime\":1700172800,"
                + "\"exchangeTimezoneName\":\"America/New_York\",\"regularMarketPrice\":190.5,"
                + "\"chartPreviousClose\":186.9,\"priceHint\":2,\"hasPrePostMarketData\":true,"
                + "\"dataGranularity\":\"1d\",\"validRanges\":[],"
                + "\"currentTradingPeriod\":{"
                + "\"pre\":{\"start\":1700126400,\"end\":1700146200},"
                + "\"regular\":{\"start\":1700146200,\"end\":1700169600},"
                + "\"post\":{\"start\":1700169600,\"end\":1700184000}}},"
                + "\"timestamp\":[1700000000,1700086400,1700172800,1700259200,1700345600,1700432000],"
                + "\"indicators\":{\"quote\":[{"
                + "\"open\":[1.0,1.0,1.0,1.0,1.0,1.0],"
                + "\"high\":[1.2,1.2,1.2,1.2,1.2,1.2],"
                + "\"low\":[0.9,0.9,0.9,0.9,0.9,0.9],"
                + "\"close\":[1.1,1.1,1.1,1.1,1.1,1.1],"
                + "\"volume\":" + volumeJson + "}]}}],\"error\":null}}";
    }
}
