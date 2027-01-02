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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

class EquityBuilderTest {

    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");

    @ParameterizedTest
    @CsvSource({
        "AAPL,      USD, USD, false",
        "005930.KS, KRW, KRW, false",
        "NBK.KW,    KWF, KWD, false",   // fils and dinars are one currency
        "TTE.PA,    EUR, USD, true",
        "1299.HK,   HKD, USD, true",
        "VOD.L,     GBp, EUR, true",
    })
    void tellsWhenTheAccountsAreInAnotherCurrency(String symbol, String price, String accounts, boolean another) {
        Equity equity = EquityBuilder.build(
                Resolver.resolve(InstrumentFixtures.payload(symbol, false), EquitySpecs.SNAPSHOT), NOW);

        assertThat(equity.core().currency().code()).isEqualTo(price);
        assertThat(equity.valuation().financialCurrency().code()).isEqualTo(accounts);
        assertThat(equity.reportsInAnotherCurrency()).isEqualTo(another);
    }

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
        assertThat(aapl.nextEarnings()).contains(new Equity.NextEarnings(
                Instant.ofEpochSecond(1793304000), Instant.ofEpochSecond(1793304000), false));
        assertThat(aapl.lastEarnings()).contains(Instant.ofEpochSecond(1785441600));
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

    private static Equity built(ObjectNode row, Instant at) {
        var r = Resolver.resolve(new Payload(Symbol.of(row.get("symbol").asString()), Optional.of(row), Map.of()), EquitySpecs.SNAPSHOT);
        assertThat(r.missingRequired()).isEmpty();
        return EquityBuilder.build(r, at);
    }

    /** Apple's row with these earnings fields, as New York local times; a dot for none. */
    @ParameterizedTest(name = "{5}")
    @CsvSource({
        "2026-07-30T16:30, 2026-10-29T16:30, 2026-09-26T12:00, 2026-10-29T16:30, 2026-07-30T16:30, the last release and the next window",
        "2026-10-29T16:30, 2026-10-29T16:30, 2026-09-26T12:00, 2026-10-29T16:30, ., Yahoo has moved the timestamp to the next",
        "2026-10-29T16:30, 2026-10-29T16:30, 2026-11-05T12:00, ., 2026-10-29T16:30, the window is over",
        "2026-07-30T16:30, 2026-10-29T16:30, 2026-11-05T12:00, ., 2026-10-29T16:30, over and newer than the timestamp",
        "2026-07-30T16:30, 2026-10-29T05:00, 2026-10-29T18:00, 2026-10-29T05:00, 2026-07-30T16:30, on the day of the release",
        "2026-07-30T16:30, 2026-10-29T16:30, 2026-10-29T20:30, 2026-10-29T16:30, 2026-07-30T16:30, the same evening: the next day in UTC",
        "2026-10-29T05:00, 2026-10-29T05:00, 2026-10-29T18:00, 2026-10-29T05:00, ., one release is not both",
        "2026-07-30T16:30, 2026-10-29T05:00, 2026-10-30T00:01, ., 2026-10-29T05:00, the day after",
        "2026-07-30T16:30, ., 2026-09-26T12:00, ., 2026-07-30T16:30, no window",
        "., ., 2026-09-26T12:00, ., ., nothing at all",
        "2026-10-29T16:30, ., 2026-09-26T12:00, ., ., a future timestamp alone is neither",
    })
    void nextEarningsIsAheadAndLastEarningsIsNot(
            String timestamp, String window, String at, String next, String last, String why) {
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        row.remove(java.util.List.of("earningsTimestamp", "earningsTimestampStart", "earningsTimestampEnd"));
        newYork(timestamp).ifPresent(t -> row.put("earningsTimestamp", t.getEpochSecond()));
        newYork(window).ifPresent(t -> row.put("earningsTimestampStart", t.getEpochSecond()).put("earningsTimestampEnd", t.getEpochSecond()));

        Equity aapl = built(row, newYork(at).orElseThrow());

        assertThat(aapl.nextEarnings().map(Equity.NextEarnings::windowStart)).as(why).isEqualTo(newYork(next));
        assertThat(aapl.lastEarnings()).as(why).isEqualTo(newYork(last));
    }

    @ParameterizedTest(name = "{2}")
    @CsvSource({
        "., ., an estimate alone is no release",
        "2026-07-30T16:30, 2026-07-30T16:30, the release before it is",
        "2026-10-29T16:30, ., nor is a timestamp that repeats the estimate",
    })
    void anEstimatedWindowThatIsOverWasNoRelease(String timestamp, String last, String why) {
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        row.remove("earningsTimestamp");
        newYork(timestamp).ifPresent(t -> row.put("earningsTimestamp", t.getEpochSecond()));
        long window = newYork("2026-10-29T16:30").orElseThrow().getEpochSecond();
        row.put("earningsTimestampStart", window).put("earningsTimestampEnd", window).put("isEarningsDateEstimate", true);

        Equity aapl = built(row, newYork("2026-11-05T12:00").orElseThrow());

        assertThat(aapl.nextEarnings()).isEmpty();
        assertThat(aapl.lastEarnings()).as(why).isEqualTo(newYork(last));
    }

    @Test
    void aWindowOfSeveralDaysIsAheadUntilItsLastDay() {
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        Instant start = newYork("2026-10-27T16:30").orElseThrow();
        row.put("earningsTimestampStart", start.getEpochSecond())
                .put("earningsTimestampEnd", newYork("2026-10-30T16:30").orElseThrow().getEpochSecond());

        Equity within = built(row, newYork("2026-10-29T12:00").orElseThrow());
        assertThat(within.nextEarnings().map(Equity.NextEarnings::windowStart)).contains(start);
        assertThat(within.lastEarnings()).contains(Instant.ofEpochSecond(1785441600));

        Equity after = built(row, newYork("2026-10-31T12:00").orElseThrow());
        assertThat(after.nextEarnings()).isEmpty();
        assertThat(after.lastEarnings()).contains(start);
    }

    private static Optional<Instant> newYork(String local) {
        return local.equals(".") ? Optional.empty()
                : Optional.of(java.time.LocalDateTime.parse(local).atZone(java.time.ZoneId.of("America/New_York")).toInstant());
    }

    @Test
    void theTrailingYieldOfAPriceInAMinorUnitIsAFractionOfThatPrice() {
        // Yahoo's are 0.00037154148 (0.047 pounds by 126.5 pence) and 0.00003758542 (0.033 dinar by 878 fils)
        assertThat(built((ObjectNode) InstrumentFixtures.v7Row("VOD.L"), NOW).trailingDividend().orElseThrow().yield())
                .isEqualByComparingTo("0.037154148");
        assertThat(built((ObjectNode) InstrumentFixtures.v7Row("NBK.KW"), NOW).trailingDividend().orElseThrow().yield())
                .isEqualByComparingTo("0.03758542");
        assertThat(built((ObjectNode) InstrumentFixtures.v7Row("AAPL"), NOW).trailingDividend().orElseThrow().yield())
                .isEqualByComparingTo("0.003125744");

        ObjectNode corrected = (ObjectNode) InstrumentFixtures.v7Row("VOD.L").deepCopy();
        assertThat(built(corrected.put("trailingAnnualDividendYield", 0.0372), NOW).trailingDividend().orElseThrow().yield())
                .as("already right").isEqualByComparingTo("0.0372");
        assertThat(built(corrected.put("trailingAnnualDividendRate", 0).put("trailingAnnualDividendYield", 0), NOW)
                .trailingDividend().orElseThrow().yield()).as("no dividend").isEqualByComparingTo("0");
    }

    @Test
    void aNotFiniteRatioIsAbsentAndANameIsText() {
        ObjectNode row = (ObjectNode) InstrumentFixtures.v7Row("AAPL").deepCopy();
        Equity aapl = built(row.put("trailingPE", "Infinity").put("shortName", "Infinity"), NOW);
        assertThat(aapl.trailingPE()).isEmpty();
        assertThat(aapl.core().shortName()).isEqualTo("Infinity");
    }
}
