package io.github.dimazigel.yfinance.internal.assembly.build;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.detail.rows.RevenueEarningsQuarter;
import io.github.dimazigel.yfinance.detail.rows.RevenueEarningsYear;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.instrument.AssetClass;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.assembly.Payload;
import io.github.dimazigel.yfinance.internal.assembly.Resolver;
import io.github.dimazigel.yfinance.internal.assembly.specs.DetailSpecs;
import io.github.dimazigel.yfinance.internal.assembly.specs.EquityDetailSpecs;
import io.github.dimazigel.yfinance.testsupport.InstrumentFixtures;
import io.github.dimazigel.yfinance.testsupport.LogCapture;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

class EquityDetailBuilderTest {

    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");

    private static EquityDetail build(String symbol) {
        Map<String, JsonNode> modules = InstrumentFixtures.qsModules(symbol);
        var payload = new Payload(Symbol.of(symbol), Optional.of(InstrumentFixtures.v7Row(symbol)), modules);
        var r = Resolver.resolve(payload, EquityDetailSpecs.DETAIL);
        assertThat(r.missingRequired()).as(symbol + " missing").isEmpty();
        return EquityDetailBuilder.build(r, modules, Symbol.of(symbol), NOW);
    }

    @Test
    void appleDetailIsComplete() {
        EquityDetail d = build("AAPL");
        assertThat(d.profile().sector()).isEqualTo("Technology");
        assertThat(d.profile().sectorKey()).as("opens yf.sector(...)").isEqualTo("technology");
        assertThat(d.profile().industryKey()).as("opens yf.industry(...)").isEqualTo("consumer-electronics");
        assertThat(d.profile().officers()).isNotEmpty().allSatisfy(o -> assertThat(o.name()).isNotBlank());
        assertThat(d.profile().governance()).isPresent();
        assertThat(d.statistics().floatShares()).isPositive();
        assertThat(d.statistics().heldPercentInstitutions()).isBetween(BigDecimal.ZERO, BigDecimal.ONE);
        assertThat(d.statistics().beta()).isPresent();
        assertThat(d.statistics().fiscal()).isPresent();
        assertThat(d.statistics().shortInterest()).isPresent();
        assertThat(d.statistics().dividendDate()).contains(LocalDate.parse("2026-08-13"));
        assertThat(d.financials().totalRevenue()).isPositive();
        assertThat(d.financials().margins().gross()).isBetween(BigDecimal.ZERO, BigDecimal.ONE);
        assertThat(d.financials().liquidity()).isPresent();
        assertThat(d.analysts().recommendationKey()).isNotBlank();
        assertThat(d.analysts().targets()).isPresent();
        assertThat(d.analysts().targets().get().low()).isLessThanOrEqualTo(d.analysts().targets().get().high());
        assertThat(d.analysts().rating()).isPresent();
        assertThat(d.analysts().rating().get().mean()).isBetween(BigDecimal.ONE, BigDecimal.valueOf(5));
        assertThat(d.analysts().recommendationTrend()).isNotEmpty();
        assertThat(d.analysts().earningsEstimates()).isNotEmpty();
        assertThat(d.analysts().epsTrend()).isNotEmpty();
        assertThat(d.ownership().breakdown().institutionsCount()).isPositive();
        assertThat(d.ownership().institutions()).isNotEmpty().allSatisfy(h -> assertThat(h.organization()).isNotBlank());
        assertThat(d.ownership().insiders()).isNotEmpty();
        assertThat(d.ownership().netSharePurchaseActivity().period()).isNotBlank();
    }

    @Test
    void insidersCarryTheirIndirectPositionWhenYahooServesOne() {
        // TSLA (captured 2026-12-07): some insiders hold only indirectly, with positionIndirect and
        // positionIndirectDate (epoch seconds) instead of the direct pair (yfinance#3051).
        var insiders = build("TSLA").ownership().insiders();

        assertThat(insiders).filteredOn(h -> h.name().equals("GEBBIA JOSEPH")).singleElement().satisfies(h -> {
            assertThat(h.positionIndirect()).contains(4111L);
            assertThat(h.positionIndirectDate()).contains(Instant.parse("2025-04-24T00:00:00Z"));
            assertThat(h.positionDirect()).isEmpty();
            assertThat(h.positionDirectDate()).isEmpty();
        });
        assertThat(insiders).filteredOn(h -> h.name().equals("MUSK ELON REEVE")).singleElement().satisfies(h -> {
            assertThat(h.positionDirect()).isPresent();
            assertThat(h.positionDirectDate()).isPresent();
            assertThat(h.positionIndirect()).isEmpty();
            assertThat(h.positionIndirectDate()).isEmpty();
        });
        assertThat(build("AAPL").ownership().insiders()).isNotEmpty().allSatisfy(h -> {
            assertThat(h.positionIndirect()).isEmpty();
            assertThat(h.positionIndirectDate()).isEmpty();
        });
    }

    @Test
    void revenueAndEarningsComeFromTheEarningsModule() {
        // The earnings module (yfinance#3071), captured 2026-12-07: four fiscal years, four quarters;
        // AAPL's fiscal year ends in September, so calendar 4Q2025 is its fiscal 1Q2026.
        var f = build("AAPL").financials();

        assertThat(f.revenueEarningsCurrency()).contains(QuoteCurrency.of("USD"));
        assertThat(f.yearlyRevenueEarnings()).extracting(RevenueEarningsYear::fiscalYear).containsExactly(2023, 2024, 2025, 2026);
        assertThat(f.yearlyRevenueEarnings().getFirst()).isEqualTo(new RevenueEarningsYear(2023,
                Optional.of(new BigDecimal("383285000000")), Optional.of(new BigDecimal("96995000000")),
                Optional.of(new BigDecimal("0.25306234"))));
        assertThat(f.quarterlyRevenueEarnings()).extracting(RevenueEarningsQuarter::quarter)
                .containsExactly("4Q2025", "1Q2026", "2Q2026", "3Q2026");
        assertThat(f.quarterlyRevenueEarnings().getFirst()).isEqualTo(new RevenueEarningsQuarter("4Q2025", Optional.of("1Q2026"),
                Optional.of(new BigDecimal("143756000000")), Optional.of(new BigDecimal("42097000000")),
                Optional.of(new BigDecimal("0.2928365"))));
    }

    @Test
    void revenueAndEarningsKeepTheIssuersCurrencyAndMayLackQuarters() {
        var samsung = build("005930.KS").financials();
        assertThat(samsung.revenueEarningsCurrency()).contains(QuoteCurrency.of("KRW"));
        assertThat(samsung.yearlyRevenueEarnings()).hasSize(4);
        assertThat(samsung.quarterlyRevenueEarnings()).hasSize(4);

        var plug = build("PLUG").financials();   // a loss is a negative earnings and margin
        assertThat(plug.yearlyRevenueEarnings().getFirst().earnings()).contains(new BigDecimal("-724008000"));
        assertThat(plug.yearlyRevenueEarnings().getFirst().profitMargin()).contains(new BigDecimal("-1.0321739"));

        var aia = build("1299.HK").financials();   // Yahoo serves AIA's years but no quarters
        assertThat(aia.yearlyRevenueEarnings()).hasSize(4);
        assertThat(aia.quarterlyRevenueEarnings()).isEmpty();
    }

    @Test
    void anEquityWithoutTheEarningsModuleHasNoRevenueEarnings() {
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        modules.remove("earnings");
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        var f = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW).financials();

        assertThat(f.yearlyRevenueEarnings()).isEmpty();
        assertThat(f.quarterlyRevenueEarnings()).isEmpty();
        assertThat(f.revenueEarningsCurrency()).isEmpty();
    }

    @Test
    void revenueEarningsRowsWithoutAUsableDateAreDroppedWithADebugLine() {   // hand-edited AAPL module: no capture lacks a date
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        ObjectNode earnings = (ObjectNode) modules.get("earnings").deepCopy();
        JsonNode chart = earnings.get("financialsChart");
        ((ObjectNode) chart.get("yearly").get(0)).remove("date");
        ((ObjectNode) chart.get("yearly").get(1)).put("date", "FY2024");
        ((ObjectNode) chart.get("yearly").get(2)).put("date", 2025.5);
        ((ObjectNode) chart.get("quarterly").get(0)).remove("date");
        modules.put("earnings", earnings);
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        try (var log = LogCapture.of(RowMappers.class)) {
            var f = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW).financials();

            assertThat(f.yearlyRevenueEarnings()).extracting(RevenueEarningsYear::fiscalYear).containsExactly(2026);
            assertThat(f.quarterlyRevenueEarnings()).extracting(RevenueEarningsQuarter::quarter).containsExactly("1Q2026", "2Q2026", "3Q2026");
            assertThat(log.messages(Level.DEBUG))
                    .anySatisfy(m -> assertThat(m).startsWith("Dropped 3 of 4").contains("yearly revenue/earnings rows"))
                    .anySatisfy(m -> assertThat(m).startsWith("Dropped 1 of 4").contains("quarterly revenue/earnings rows"));
        }
    }

    @Test
    void equityDetailRequestsTheEarningsModule() {
        assertThat(DetailSpecs.modules(AssetClass.EQUITY)).containsExactly("price", "quoteType", "summaryDetail",
                "defaultKeyStatistics", "financialData", "assetProfile", "summaryProfile", "calendarEvents", "secFilings",
                "recommendationTrend", "upgradeDowngradeHistory", "earningsTrend", "earningsHistory", "majorHoldersBreakdown",
                "institutionOwnership", "fundOwnership", "insiderHolders", "insiderTransactions", "netSharePurchaseActivity",
                "earnings");
        assertThat(DetailSpecs.equityModules(EpsMethodology.GAAP))
                .startsWith(DetailSpecs.modules(AssetClass.EQUITY).toArray(String[]::new))
                .endsWith("earningsTrendGaap", "earningsHistoryGaap")
                .hasSize(DetailSpecs.modules(AssetClass.EQUITY).size() + 2);
        assertThat(DetailSpecs.equityModules(EpsMethodology.NORMALIZED)).endsWith("earningsTrendNonGaap", "earningsHistoryNonGaap");
    }

    @Test
    void epsMethodologyIsTheBasisYahooServesTheEpsListsIn() {
        // earningsTrend/earningsHistory name the ticker's default basis in defaultMethodology
        // (yfinance#2999): "gaap" for AAPL, "nongaap" for every other equity capture (TTE.PA, PLUG, TSLA, …).
        assertThat(build("AAPL").analysts().epsMethodology()).contains(EpsMethodology.GAAP);
        assertThat(build("TTE.PA").analysts().epsMethodology()).contains(EpsMethodology.NORMALIZED);
        assertThat(build("PLUG").analysts().epsMethodology()).contains(EpsMethodology.NORMALIZED);
    }

    @Test
    void epsMethodologyFallsBackToEarningsHistoryWhenTheTrendModuleLacksIt() {   // hand-edited AAPL modules
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        ObjectNode trend = (ObjectNode) modules.get("earningsTrend").deepCopy();
        trend.remove("defaultMethodology");
        modules.put("earningsTrend", trend);
        ObjectNode history = (ObjectNode) modules.get("earningsHistory").deepCopy();
        history.put("defaultMethodology", "nongaap");
        modules.put("earningsHistory", history);
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        assertThat(EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW).analysts().epsMethodology())
                .contains(EpsMethodology.NORMALIZED);
    }

    @Test
    void anUnknownEpsMethodologyLabelIsEmptyWithADebugLine() {   // hand-edited AAPL modules: no capture has one
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        for (String module : new String[] {"earningsTrend", "earningsHistory"}) {
            ObjectNode node = (ObjectNode) modules.get(module).deepCopy();
            node.put("defaultMethodology", "ifrs");
            modules.put(module, node);
        }
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        try (var log = LogCapture.of(EquityDetailBuilder.class)) {
            EquityDetail d = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW);

            assertThat(d.analysts().epsMethodology()).isEmpty();
            assertThat(d.analysts().earningsEstimates()).isNotEmpty();
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m).contains("EPS methodology").contains("ifrs"));
        }
    }

    @Test
    void anEquityWithoutEpsModulesHasNoEpsMethodology() {
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        modules.remove("earningsTrend");
        modules.remove("earningsHistory");
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        EquityDetail d = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW);

        assertThat(d.analysts().epsMethodology()).isEmpty();
        assertThat(d.analysts().earningsEstimates()).isEmpty();
    }

    @Test
    void anEquityWithoutAPostalCodeStillHasItsDetail() {
        // AIA Group: Hong Kong has no postal codes, so Yahoo serves "zip": null. The only equity of
        // the 172 in the live survey that lacked a required detail field (probed 2026-10-01).
        EquityDetail aia = build("1299.HK");

        assertThat(aia.profile().city()).isEqualTo("Central");
        assertThat(aia.profile().address1()).isEqualTo("AIA Central");
        assertThat(aia.profile().zip()).isEmpty();
        assertThat(build("AAPL").profile().zip()).contains("95014");
    }

    @Test
    void lossMakingSmallCapHasEmptyOptionalsNotFailures() {
        EquityDetail plug = build("PLUG");
        assertThat(plug.statistics().pegRatio().get()).isEqualByComparingTo("0.84"); // present; drifted from the 84% survey figure
        assertThat(plug.statistics().fiveYearAvgDividendYield()).isEmpty();
        assertThat(plug.statistics().exDividendDate()).isEmpty();
        assertThat(plug.statistics().dividendDate()).isEmpty();
        assertThat(plug.statistics().lastDividend()).isEmpty();
        assertThat(plug.financials().earningsGrowth()).isEmpty();
        assertThat(plug.financials().debtToEquity().get()).isEqualByComparingTo("1.76565"); // wire 176.565, PERCENT -> fraction
        assertThat(plug.analysts().upgradesDowngrades()).isNotNull();    // possibly empty list, never absent
        assertThat(plug.analysts().secFilings()).isNotNull();
    }

    @Test
    void missingRequiredModuleIsReportedByFieldName() {
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        modules.remove("financialData");
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);
        assertThat(r.missingRequired()).contains("financials.totalRevenue", "analysts.recommendationKey");
    }

    @Test
    void recommendationPeriodsMissingACountAreDroppedNotZeroed() {   // final review, finding 8
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        ObjectNode trend = (ObjectNode) modules.get("recommendationTrend").deepCopy();
        ((ObjectNode) trend.get("trend").get(0)).remove("buy");
        modules.put("recommendationTrend", trend);
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        try (var log = LogCapture.of(RowMappers.class)) {
            EquityDetail d = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW);

            assertThat(d.analysts().recommendationTrend()).hasSize(trend.get("trend").size() - 1);
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m).startsWith("Dropped 1 of").contains("recommendation periods"));
        }
    }

    @Test
    void officersMissingATitleAreDroppedWithADebugLine() {   // final review, finding 10
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        ObjectNode profile = (ObjectNode) modules.get("assetProfile").deepCopy();
        ((ObjectNode) profile.get("companyOfficers").get(0)).remove("title");
        modules.put("assetProfile", profile);
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);

        try (var log = LogCapture.of(RowMappers.class)) {
            EquityDetail d = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW);

            assertThat(d.profile().officers()).hasSize(profile.get("companyOfficers").size() - 1);
            assertThat(log.messages(Level.DEBUG)).anySatisfy(m -> assertThat(m).startsWith("Dropped 1 of").contains("company officers"));
        }
    }

    @Test
    void rowsMissingTheirIdentifierAreDropped() throws Exception {
        var modules = new HashMap<>(InstrumentFixtures.qsModules("AAPL"));
        var trend = (ObjectNode) modules.get("recommendationTrend").deepCopy();
        ((ObjectNode) trend.get("trend").get(0)).remove("period");
        modules.put("recommendationTrend", trend);
        var r = Resolver.resolve(new Payload(Symbol.of("AAPL"), Optional.empty(), modules), EquityDetailSpecs.DETAIL);
        EquityDetail d = EquityDetailBuilder.build(r, modules, Symbol.of("AAPL"), NOW);
        assertThat(d.analysts().recommendationTrend()).hasSize(trend.get("trend").size() - 1);
    }
}
