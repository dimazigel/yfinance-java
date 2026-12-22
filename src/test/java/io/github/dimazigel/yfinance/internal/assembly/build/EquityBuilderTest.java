package io.github.dimazigel.yfinance.internal.assembly.build;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.enums.CorporateActionType;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.CorporateAction;
import io.github.dimazigel.yfinance.instrument.Equity;
import io.github.dimazigel.yfinance.internal.assembly.Payload;
import io.github.dimazigel.yfinance.internal.assembly.Resolver;
import io.github.dimazigel.yfinance.internal.assembly.specs.EquitySpecs;
import io.github.dimazigel.yfinance.testsupport.InstrumentFixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class EquityBuilderTest {

    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");

    @Test
    void appleHasEveryGuaranteeAndMostOptionals() {
        var r = Resolver.resolve(InstrumentFixtures.payload("AAPL", false), EquitySpecs.SNAPSHOT);
        assertThat(r.missingRequired()).isEmpty();

        Equity aapl = EquityBuilder.build(r, NOW);
        assertThat(aapl.assetClass()).isEqualTo(AssetClass.EQUITY);
        assertThat(aapl.valuation().marketCap()).hasValueSatisfying(c -> assertThat(c).isGreaterThan(new BigDecimal("1000000000000")));
        assertThat(aapl.valuation().sharesOutstanding()).hasValueSatisfying(n -> assertThat(n).isPositive());
        assertThat(aapl.valuation().impliedSharesOutstanding()).hasValueSatisfying(n -> assertThat(n).isPositive());
        assertThat(aapl.valuation().financialCurrency().code()).isEqualTo("USD");
        assertThat(aapl.nextEarnings().windowStart()).isBeforeOrEqualTo(aapl.nextEarnings().windowEnd());
        assertThat(aapl.session().volume()).hasValueSatisfying(v -> assertThat(v).isPositive());
        assertThat(aapl.book()).isPresent();
        assertThat(aapl.bookValue()).isPresent();
        assertThat(aapl.trailingEps()).isPresent();
        assertThat(aapl.trailingPE()).isPresent();
        assertThat(aapl.averageAnalystRating()).isPresent();
        assertThat(aapl.currentYearEps()).isPresent();
        assertThat(aapl.fetchedAt()).isEqualTo(NOW);
    }

    @Test
    void lossMakingEquityHasNoTrailingPeOrDividend() {
        var r = Resolver.resolve(InstrumentFixtures.payload("PLUG", false), EquitySpecs.SNAPSHOT);
        assertThat(r.missingRequired()).isEmpty();
        Equity plug = EquityBuilder.build(r, NOW);
        assertThat(plug.trailingPE()).isEmpty();
        assertThat(plug.currentDividend()).isEmpty();
        assertThat(plug.valuation().marketCap()).hasValueSatisfying(c -> assertThat(c).isPositive());   // still a full equity
    }

    @Test
    void samsungLacksBookValueButIsStillAnEquity() {
        var r = Resolver.resolve(InstrumentFixtures.payload("005930.KS", true), EquitySpecs.SNAPSHOT);
        assertThat(r.missingRequired()).as("Intrinsic rule: nothing Samsung lacks is required").isEmpty();
        Equity samsung = EquityBuilder.build(r, NOW);
        assertThat(samsung.bookValue()).isEmpty();
        assertThat(samsung.trailingEps()).isEmpty();
        assertThat(samsung.valuation().marketCap()).hasValueSatisfying(c -> assertThat(c).isPositive());
    }

    @Test
    void preferredShareIsAnEquityWithoutMarketCap() {
        var r = Resolver.resolve(InstrumentFixtures.payload("BAC-PL", true), EquitySpecs.SNAPSHOT);
        assertThat(r.missingRequired()).isEmpty();
        Equity bacpl = EquityBuilder.build(r, NOW);
        assertThat(bacpl.valuation().marketCap()).isEmpty();
        assertThat(bacpl.valuation().impliedSharesOutstanding()).isEmpty();
        // Yahoo sends sharesOutstanding as 0, in v7 and defaultKeyStatistics alike: a placeholder, not a size
        assertThat(bacpl.valuation().sharesOutstanding()).isEmpty();
        assertThat(r.zeroPlaceholders()).containsExactly("sharesOutstanding");
    }

    @Test
    void equityWithheldItsSizeFieldsByRegionIsStillAnEquity() {
        // RELIANCE.NS as a US client (a GitHub runner) got it on 2026-12-08: no market cap or share
        // counts in v7 nor in any quoteSummary module; a client in the UAE got all three
        for (boolean withModules : new boolean[] {false, true}) {
            var r = Resolver.resolve(InstrumentFixtures.payload("RELIANCE.NS", withModules), EquitySpecs.SNAPSHOT);
            assertThat(r.missingRequired()).isEmpty();
            Equity reliance = EquityBuilder.build(r, NOW);
            assertThat(reliance.valuation().marketCap()).isEmpty();
            assertThat(reliance.valuation().sharesOutstanding()).isEmpty();
            assertThat(reliance.valuation().impliedSharesOutstanding()).isEmpty();
            assertThat(reliance.valuation().financialCurrency().code()).isEqualTo("INR");
            assertThat(reliance.session().volume()).hasValueSatisfying(v -> assertThat(v).isPositive());
        }
    }

    @Test
    void currentDividendYieldIsAFractionFromEitherSource() {   // Review Focus 4
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        row.put("dividendRate", 1.08).put("dividendYield", 0.32);            // v7: percent
        var fromV7 = EquityBuilder.build(Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT), NOW);
        assertThat(fromV7.currentDividend()).isPresent();
        assertThat(fromV7.currentDividend().get().yield()).isEqualByComparingTo("0.0032");

        row.remove("dividendYield");
        row.remove("dividendRate");
        var modules = new java.util.HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        ObjectNode sd = (ObjectNode) modules.get("summaryDetail").deepCopy();
        sd.put("dividendRate", 1.08).put("dividendYield", 0.0032);          // summaryDetail: fraction
        modules.put("summaryDetail", sd);
        var fromQs = EquityBuilder.build(Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), modules), EquitySpecs.SNAPSHOT), NOW);
        assertThat(fromQs.currentDividend().get().yield()).isEqualByComparingTo("0.0032");
    }

    @Test
    void changePercentIsAFractionFromEitherSource() {   // final review, finding 1: v7 percent, price module fraction
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        assertThat(row.get("regularMarketChangePercent").decimalValue()).isEqualByComparingTo("1.5331");
        var fromV7 = EquityBuilder.build(Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT), NOW);
        assertThat(fromV7.core().changePercent()).isEqualByComparingTo("0.015331");

        row.remove("regularMarketChangePercent");
        var modules = InstrumentFixtures.qsModules("AAPL");
        assertThat(modules.get("price").get("regularMarketChangePercent").decimalValue()).isEqualByComparingTo("0.015331");
        var fromQs = EquityBuilder.build(Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), modules), EquitySpecs.SNAPSHOT), NOW);
        assertThat(fromQs.core().changePercent()).as("the price module already serves a fraction").isEqualByComparingTo("0.015331");
    }

    @Test
    void postMarketChangePercentIsAFractionFromEitherSource() {   // final review, finding 1
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        assertThat(row.get("postMarketChangePercent").decimalValue()).isEqualByComparingTo("0.11443085");
        var fromV7 = EquityBuilder.build(Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT), NOW);
        assertThat(fromV7.postMarket()).isPresent();
        assertThat(fromV7.postMarket().get().changePercent()).isEqualByComparingTo("0.0011443085");

        row.remove("postMarketChangePercent");
        var modules = InstrumentFixtures.qsModules("AAPL");
        assertThat(modules.get("price").get("postMarketChangePercent").decimalValue()).isEqualByComparingTo("0.0011443085");
        var fromQs = EquityBuilder.build(Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), modules), EquitySpecs.SNAPSHOT), NOW);
        assertThat(fromQs.postMarket()).as("the cluster completes through the price module").isPresent();
        assertThat(fromQs.postMarket().get().changePercent()).isEqualByComparingTo("0.0011443085");
    }

    @Test
    void postMarketIsAllOrNothing() {
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        row.remove("postMarketTime");   // three of four present
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT);
        assertThat(EquityBuilder.build(r, NOW).postMarket()).isEmpty();
    }

    // ---- announced corporate actions (yfinance#3073), from the v7 row

    private static Equity corporate(String symbol) {
        var r = Resolver.resolve(InstrumentFixtures.payload("corporate_" + symbol, false), EquitySpecs.SNAPSHOT);
        assertThat(r.missingRequired()).isEmpty();
        return EquityBuilder.build(r, NOW);
    }

    @Test
    void anAnnouncedDividendInNewYorkIsDatedByItsExDate() {   // 2026-12-18 00:00 New York = 05:00Z, rounds down
        assertThat(corporate("MAIN").corporateActions()).containsExactly(new CorporateAction(
                CorporateActionType.DIVIDEND, LocalDate.of(2026, 12, 18), Optional.of(new BigDecimal("0.30")), Optional.empty(),
                Optional.of("Dividend"), Optional.of("MAIN announced a cash dividend of $0.30 with an ex-date of Dec. 18, 2026")));
    }

    @Test
    void anAnnouncedDividendInTokyoKeepsItsExDate() {   // 2026-12-29 00:00 Tokyo = 12-28 15:00Z; truncating would say the 28th
        CorporateAction dividend = corporate("2914.T").corporateActions().getFirst();
        assertThat(dividend.date()).isEqualTo(LocalDate.of(2026, 12, 29));
        assertThat(dividend.amount()).contains(new BigDecimal("68.00"));
        assertThat(dividend.description()).hasValueSatisfying(d -> assertThat(d).contains("ex-date of Dec. 29, 2026"));
    }

    @Test
    void anAnnouncedDividendInParisKeepsItsExDate() {   // 2026-09-30 00:00 Paris = 09-29 22:00Z
        var r = Resolver.resolve(InstrumentFixtures.payload("TTE.PA", false), EquitySpecs.SNAPSHOT);
        CorporateAction dividend = EquityBuilder.build(r, NOW).corporateActions().getFirst();
        assertThat(dividend.type()).isEqualTo(CorporateActionType.DIVIDEND);
        assertThat(dividend.date()).isEqualTo(LocalDate.of(2026, 9, 30));
        assertThat(dividend.amount()).contains(new BigDecimal("0.90"));
    }

    @Test
    void noAnnouncedActionIsAnEmptyList() {
        assertThat(corporate("AAPL").corporateActions()).isEmpty();
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        row.remove("corporateActions");
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT);
        assertThat(EquityBuilder.build(r, NOW).corporateActions()).as("a row without the array").isEmpty();
    }

    @Test
    void theV7RowCarriesTheModulesActionsVerbatim() {   // why the appendix lists no qs: source
        for (String symbol : java.util.List.of("MAIN", "2914.T", "AAPL")) {
            assertThat(InstrumentFixtures.v7Row("corporate_" + symbol).get("corporateActions"))
                    .isEqualTo(InstrumentFixtures.qsModules("corporate_" + symbol).get("corporateActions").get("corporateActions"));
        }
    }

    @Test
    void anAnnouncedDividendKeepsItsDayInEveryExchangeZoneFromHonoluluToAuckland() {   // yfinance#3125
        // Midnight in the exchange's zone on the 15th (July) or 1st (December): UTC+13 and UTC+12 fall 13 and
        // 12 hours before UTC midnight, where rounding to the nearest UTC day reads the day before.
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("corporate_MAIN").deepCopy();
        ArrayNode actions = (ArrayNode) JsonMapper.builder().build().readTree("""
                [{"header":"Dividend","meta":{"eventType":"DIVIDEND","amount":"0.1","dateEpochMs":1796036400000}},
                 {"header":"Dividend","meta":{"eventType":"DIVIDEND","amount":"0.1","dateEpochMs":1784030400000}},
                 {"header":"Dividend","meta":{"eventType":"DIVIDEND","amount":"0.1","dateEpochMs":1784109600000}}]""");
        row.set("corporateActions", actions);
        var r = Resolver.resolve(new Payload(Symbol.of("NZX"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT);
        assertThat(EquityBuilder.build(r, NOW).corporateActions()).extracting(CorporateAction::date).containsExactly(
                LocalDate.of(2026, 12, 1),    // Auckland, UTC+13
                LocalDate.of(2026, 7, 15),    // Auckland, UTC+12
                LocalDate.of(2026, 7, 15));   // Honolulu, UTC-10
    }

    @Test
    void handBuiltSplitUnknownTypeAndUndatedEntries() {   // no split, unknown type or undated entry was live on the capture day
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("corporate_MAIN").deepCopy();
        ArrayNode actions = (ArrayNode) JsonMapper.builder().build().readTree("""
                [{"header":"Split","message":"KO announced a 1:20 split","meta":{"eventType":"SPLIT","dateEpochMs":1796101200000,"splitRatio":"1:20"}},
                 {"header":"Merger","message":"","meta":{"eventType":"MERGER","dateEpochMs":1796101200000}},
                 {"header":"Dividend","message":"","meta":{"amount":"0.10","dateEpochMs":1796101200000}},
                 {"header":"Dividend","message":"","meta":{"eventType":"DIVIDEND","amount":"0.10"}},
                 {"header":"Dividend"}]""");
        row.set("corporateActions", actions);
        try (var log = LogCapture.of(RowMappers.class)) {
            var r = Resolver.resolve(new Payload(Symbol.of("MAIN"), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT);
            assertThat(EquityBuilder.build(r, NOW).corporateActions()).containsExactly(new CorporateAction(
                    CorporateActionType.SPLIT, LocalDate.of(2026, 12, 1), Optional.empty(), Optional.of("1:20"),
                    Optional.of("Split"), Optional.of("KO announced a 1:20 split")));
            assertThat(log.messages(Level.DEBUG)).singleElement().satisfies(m -> assertThat(m).contains("Dropped 4 of 5"));
        }
    }
}
