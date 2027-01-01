package io.github.dimazigel.yfinance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.instrument.Fund;
import io.github.dimazigel.yfinance.instrument.Instrument;
import io.github.dimazigel.yfinance.instrument.IntradayTraded;
import io.github.dimazigel.yfinance.instrument.Quoted;
import io.github.dimazigel.yfinance.testsupport.Fixtures;
import io.github.dimazigel.yfinance.testsupport.JsonMappers;
import io.github.dimazigel.yfinance.testsupport.YahooDispatcher;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link Instrument} is polymorphic on its existing {@code assetClass} (design D13): every class, read back as
 * {@code Instrument} or as one of the tier interfaces, equals what was written, on both consumer mappers. Lives in the
 * root package because {@code YFinance.fromApis} is package-private; the instruments are the fixture-backed ones, one
 * per class (APC.SG, Apple's Stuttgart listing, which Yahoo serves without a financial currency, is the
 * {@code Unclassified}).
 */
class InstrumentJsonTest {

    private static final List<JsonMapper> MAPPERS = List.of(JsonMappers.DEFAULT, JsonMappers.STRICT);

    private MockWebServer server;
    private List<Instrument> instruments;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        server.setDispatcher(new YahooDispatcher());
        YFinance yf = YFinance.fromApis(Fixtures.apis(server));
        instruments = yf.instruments(Stream.of("AAPL", "SPY", "VFIAX", "^GSPC", "BTC-USD", "EURUSD=X", "ES=F", "APC.SG")
                .map(Symbol::of).toList()).values();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void everyInstrumentClassRoundTripsAsInstrument() {
        assertThat(instruments).as("one fixture instrument per permitted class")
                .extracting(Object::getClass)
                .containsExactlyInAnyOrder(Instrument.class.getPermittedSubclasses());
        for (JsonMapper mapper : MAPPERS) {
            for (Instrument instrument : instruments) {
                String json = mapper.writeValueAsString(instrument);

                assertThat(json).as(instrument.symbol() + " carries its discriminator")
                        .contains("\"assetClass\":\"" + instrument.assetClass().name() + "\"");
                assertThat(mapper.readValue(json, Instrument.class)).as(json).isEqualTo(instrument);
                assertThat(mapper.readValue(json, instrument.getClass())).as("read as its record: " + json)
                        .isEqualTo(instrument);
            }
        }
    }

    /** D13: no {@code requireTypeIdForSubtypes = FALSE}, so JSON without the discriminator fails instead of guessing. */
    @Test
    void anInstrumentWithoutItsAssetClassDoesNotRead() {
        for (JsonMapper mapper : MAPPERS) {
            for (Instrument instrument : instruments) {
                ObjectNode tree = mapper.valueToTree(instrument);
                tree.remove("assetClass");
                String json = mapper.writeValueAsString(tree);

                assertThatThrownBy(() -> mapper.readValue(json, Instrument.class)).as(json)
                        .isInstanceOf(JacksonException.class)
                        .hasMessageContaining("missing type id");
            }
        }
    }

    @Test
    void subtypeNamesAreABijectionWithAssetClassAndPermits() {
        JsonSubTypes subTypes = Instrument.class.getAnnotation(JsonSubTypes.class);
        assertThat(subTypes).as("@JsonSubTypes on Instrument").isNotNull();

        assertThat(Arrays.stream(subTypes.value()).map(JsonSubTypes.Type::name))
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrder(Arrays.stream(AssetClass.values()).map(Enum::name).toArray(String[]::new));
        assertThat(Arrays.stream(subTypes.value()).map(JsonSubTypes.Type::value))
                .doesNotHaveDuplicates()
                .containsExactlyInAnyOrder(Instrument.class.getPermittedSubclasses());
        for (Instrument instrument : instruments) {   // each name is the asset class its record reports
            assertThat(Arrays.stream(subTypes.value()).filter(t -> t.value() == instrument.getClass()))
                    .singleElement()
                    .extracting(JsonSubTypes.Type::name)
                    .isEqualTo(instrument.assetClass().name());
        }
    }

    /** D13's riskiest interaction: one record implementing several annotated interfaces. */
    @Test
    void tierInterfaceListsRoundTrip() {
        roundTrip(Quoted.class, new TypeReference<List<Quoted>>() {});
        roundTrip(Fund.class, new TypeReference<List<Fund>>() {});
        roundTrip(IntradayTraded.class, new TypeReference<List<IntradayTraded>>() {});
    }

    private <T> void roundTrip(Class<T> tier, TypeReference<List<T>> listType) {
        List<T> list = instruments.stream().filter(tier::isInstance).map(tier::cast).toList();
        assertThat(list).as("one fixture instrument per class %s permits", tier.getSimpleName())
                .extracting(Object::getClass)
                .containsExactlyInAnyOrder(tier.getPermittedSubclasses());
        for (JsonMapper mapper : MAPPERS) {
            String json = mapper.writerFor(listType).writeValueAsString(list);

            assertThat(mapper.readValue(json, listType)).as(json).isEqualTo(list);
        }
    }

    @Test
    void anEquityWrittenBy3xStillReads() {   // it has nextEarnings.expected and no lastEarnings
        Equity aapl = io.github.dimazigel.yfinance.testsupport.Instruments.equity("AAPL");
        for (JsonMapper mapper : MAPPERS) {
            var old = (tools.jackson.databind.node.ObjectNode) mapper.valueToTree(aapl);
            ((tools.jackson.databind.node.ObjectNode) old.get("nextEarnings")).put("expected", "2026-07-30T20:00:00Z");
            old.remove("lastEarnings");

            assertThat(mapper.readValue(old.toString(), Instrument.class)).isInstanceOfSatisfying(Equity.class, e -> {
                assertThat(e.nextEarnings()).isPresent().isEqualTo(aapl.nextEarnings());
                assertThat(e.lastEarnings()).isEmpty();
            });
        }
    }
}
