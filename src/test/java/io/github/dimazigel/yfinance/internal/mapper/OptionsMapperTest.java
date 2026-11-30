package io.github.dimazigel.yfinance.internal.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.internal.dto.options.OptionChainResponse;
import io.github.dimazigel.yfinance.internal.http.YahooJsonMapper;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import org.junit.jupiter.api.Test;

/** Pins how {@link OptionsMapper} maps a decoded contract's volume and open interest (D18). */
class OptionsMapperTest {

    private static final Symbol AAPL = Symbol.of("AAPL");

    @Test
    void aBadCountEmptiesTheFieldButKeepsTheContract() {
        OptionChainResponse response = YahooJsonMapper.create().readValue(
                "{\"optionChain\":{\"result\":[{\"underlyingSymbol\":\"AAPL\","
                        + "\"expirationDates\":[1714752000],"
                        + "\"options\":[{\"expirationDate\":1714752000,"
                        + "\"calls\":["
                        + completeCall("AAPL240503C00190000", "1.5", "-3") + ","
                        + completeCall("AAPL240503C00200000", "10", "{\"raw\": 4}")
                        + "],\"puts\":[]}]}],\"error\":null}}",
                OptionChainResponse.class);

        try (var log = LogCapture.of(OptionsMapper.class)) {
            var chain = OptionsMapper.toOptionChain(response, AAPL).orElseThrow();

            assertThat(chain.calls()).hasSize(2);   // a bad count never drops the contract
            assertThat(chain.calls().get(0).volume()).isEmpty();
            assertThat(chain.calls().get(0).openInterest()).isEmpty();
            assertThat(chain.calls().get(1).volume()).contains(10L);
            assertThat(chain.calls().get(1).openInterest()).contains(4L);
            assertThat(log.messages(Level.DEBUG)).containsExactly(
                    "Dropped 2 volume or open-interest values of 2 contracts: not a whole number in range");
        }
    }

    /** A call carrying every 100 %-survey field, with the JSON values given for {@code volume} and {@code openInterest}. */
    private static String completeCall(String contractSymbol, String volumeJson, String openInterestJson) {
        return "{\"contractSymbol\":\"" + contractSymbol + "\",\"strike\":190.0,\"currency\":\"USD\","
                + "\"lastPrice\":3.25,\"change\":0.15,\"percentChange\":4.8,\"volume\":" + volumeJson + ","
                + "\"openInterest\":" + openInterestJson + ",\"bid\":3.2,\"ask\":3.3,\"contractSize\":\"REGULAR\","
                + "\"expiration\":1714752000,\"lastTradeDate\":1714680000,\"impliedVolatility\":0.2351,"
                + "\"inTheMoney\":true}";
    }
}
