package io.github.dimazigel.yfinance.internal.assembly.build;

import io.github.dimazigel.yfinance.detail.EquityDetail;
import io.github.dimazigel.yfinance.detail.EquityDetail.AnalystView;
import io.github.dimazigel.yfinance.detail.EquityDetail.Breakdown;
import io.github.dimazigel.yfinance.detail.EquityDetail.CompanyProfile;
import io.github.dimazigel.yfinance.detail.EquityDetail.FinancialHealth;
import io.github.dimazigel.yfinance.detail.EquityDetail.FiscalCalendar;
import io.github.dimazigel.yfinance.detail.EquityDetail.Governance;
import io.github.dimazigel.yfinance.detail.EquityDetail.LastDividend;
import io.github.dimazigel.yfinance.detail.EquityDetail.LastSplit;
import io.github.dimazigel.yfinance.detail.EquityDetail.Liquidity;
import io.github.dimazigel.yfinance.detail.EquityDetail.Margins;
import io.github.dimazigel.yfinance.detail.EquityDetail.Officer;
import io.github.dimazigel.yfinance.detail.EquityDetail.Ownership;
import io.github.dimazigel.yfinance.detail.EquityDetail.Rating;
import io.github.dimazigel.yfinance.detail.EquityDetail.ShortInterest;
import io.github.dimazigel.yfinance.detail.EquityDetail.Statistics;
import io.github.dimazigel.yfinance.detail.EquityDetail.Targets;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.enums.WireEnum;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.internal.assembly.Resolved;
import io.github.dimazigel.yfinance.internal.assembly.specs.DetailSpecs;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** {@link Resolved} → {@link EquityDetail}. Callers must have checked {@code missingRequired()} first. */
public final class EquityDetailBuilder {

    private static final Logger LOG = LoggerFactory.getLogger(EquityDetailBuilder.class);

    private EquityDetailBuilder() {}

    public static EquityDetail build(Resolved r, Map<String, JsonNode> modules, Symbol symbol, Instant fetchedAt) {
        return build(r, modules, symbol, fetchedAt, Optional.empty());
    }

    /**
     * As {@link #build(Resolved, Map, Symbol, Instant)}; with a {@code requested} methodology the four
     * EPS lists come from its variant modules in {@code modules} ({@link DetailSpecs#epsVariant}),
     * empty when Yahoo answered none — never the default basis's lists under the requested label.
     * The variants carry the ticker's default label, not their own, so the requested methodology is
     * reported instead, when a variant module came back with rows.
     */
    public static EquityDetail build(
            Resolved r, Map<String, JsonNode> modules, Symbol symbol, Instant fetchedAt, Optional<EpsMethodology> requested) {
        return new EquityDetail(symbol, profile(r), statistics(r), financials(r), analysts(r, modules, requested), ownership(r, modules), fetchedAt);
    }

    // ---- profile ----

    private static CompanyProfile profile(Resolved r) {
        return new CompanyProfile(
                r.string("profile.sector"),
                r.string("profile.industry"),
                r.string("profile.sectorKey"),
                r.string("profile.industryKey"),
                r.string("profile.country"),
                r.string("profile.city"),
                r.string("profile.address1"),
                website(r),
                r.string("profile.longBusinessSummary"),
                officers(r),
                r.optInt("profile.fullTimeEmployees"),
                r.optString("profile.phone"),
                r.optString("profile.state"),
                r.optString("profile.zip"),
                r.optString("profile.irWebsite").flatMap(Nodes::uri),
                r.optCluster("governance", EquityDetailBuilder::governance));
    }

    /** {@code profile.website} is required but "lenient URI" per the appendix: tolerate unencoded spaces. */
    private static URI website(Resolved r) {
        String raw = r.string("profile.website");
        return Nodes.uri(raw)
                .or(() -> Nodes.uri(raw.replace(" ", "%20")))
                .orElseThrow(() -> new IllegalStateException("profile.website is not a valid URI: " + raw));
    }

    private static Governance governance(Resolved r) {
        return new Governance(
                r.intValue("profile.governance.auditRisk"),
                r.intValue("profile.governance.boardRisk"),
                r.intValue("profile.governance.compensationRisk"),
                r.intValue("profile.governance.shareholderRightsRisk"),
                r.intValue("profile.governance.overallRisk"));
    }

    private static List<Officer> officers(Resolved r) {
        return RowMappers.mapRows(r.list("profile.officers"), "company officers", node -> {
            Optional<String> name = Nodes.optString(node, "name");
            Optional<String> title = Nodes.optString(node, "title");
            if (name.isEmpty() || title.isEmpty()) {
                return null;
            }
            return new Officer(name.get(), title.get(), Nodes.optInt(node, "age"), Nodes.optLong(node, "totalPay"));
        });
    }

    // ---- statistics ----

    private static Statistics statistics(Resolved r) {
        return new Statistics(
                r.longValue("statistics.floatShares"),
                r.decimal("statistics.heldPercentInsiders"),
                r.decimal("statistics.heldPercentInstitutions"),
                r.decimal("statistics.profitMargins"),
                r.optDecimal("statistics.beta"),
                r.optDecimal("statistics.enterpriseValue"),
                r.optDecimal("statistics.enterpriseToRevenue"),
                r.optDecimal("statistics.enterpriseToEbitda"),
                r.optCluster("fiscal", EquityDetailBuilder::fiscal),
                r.optDecimal("statistics.pegRatio"),
                r.optDecimal("statistics.payoutRatio"),
                r.optDecimal("statistics.priceToSales"),
                r.optDecimal("statistics.earningsQuarterlyGrowth"),
                r.optCluster("shortInterest", EquityDetailBuilder::shortInterest),
                r.optCluster("lastSplit", EquityDetailBuilder::lastSplit),
                r.optCluster("lastDividend", EquityDetailBuilder::lastDividend),
                r.optDate("statistics.exDividendDate"),
                r.optDecimal("statistics.fiveYearAvgDividendYield"),
                r.optDate("statistics.dividendDate"));
    }

    private static FiscalCalendar fiscal(Resolved r) {
        return new FiscalCalendar(
                r.date("statistics.fiscal.lastFiscalYearEnd"),
                r.date("statistics.fiscal.nextFiscalYearEnd"),
                r.date("statistics.fiscal.mostRecentQuarter"));
    }

    private static ShortInterest shortInterest(Resolved r) {
        return new ShortInterest(
                r.longValue("statistics.shortInterest.sharesShort"),
                r.decimal("statistics.shortInterest.shortRatio"),
                r.date("statistics.shortInterest.date"),
                r.longValue("statistics.shortInterest.sharesShortPriorMonth"),
                r.decimal("statistics.shortInterest.percentSharesOut"),
                r.optDecimal("statistics.shortInterest.percentOfFloat"));
    }

    private static LastSplit lastSplit(Resolved r) {
        return new LastSplit(r.date("statistics.lastSplit.date"), r.string("statistics.lastSplit.factor"));
    }

    private static LastDividend lastDividend(Resolved r) {
        return new LastDividend(r.decimal("statistics.lastDividend.value"), r.date("statistics.lastDividend.date"));
    }

    // ---- financials ----

    private static FinancialHealth financials(Resolved r) {
        return new FinancialHealth(
                r.decimal("financials.currentPrice"),
                r.decimal("financials.totalRevenue"),
                r.decimal("financials.revenuePerShare"),
                r.decimal("financials.grossProfits"),
                new Margins(
                        r.decimal("financials.margins.gross"),
                        r.decimal("financials.margins.operating"),
                        r.decimal("financials.margins.ebitda")),
                r.decimal("financials.totalCash"),
                r.decimal("financials.totalCashPerShare"),
                r.decimal("financials.totalDebt"),
                r.optDecimal("financials.revenueGrowth"),
                r.optDecimal("financials.debtToEquity"),
                r.optDecimal("financials.ebitda"),
                r.optDecimal("financials.freeCashflow"),
                r.optDecimal("financials.operatingCashflow"),
                r.optDecimal("financials.returnOnEquity"),
                r.optDecimal("financials.returnOnAssets"),
                r.optCluster("liquidity", r2 -> new Liquidity(
                        r2.decimal("financials.liquidity.currentRatio"), r2.decimal("financials.liquidity.quickRatio"))),
                r.optDecimal("financials.earningsGrowth"),
                RowMappers.yearlyRevenueEarnings(r.list("financials.yearlyRevenueEarnings")),
                RowMappers.quarterlyRevenueEarnings(r.list("financials.quarterlyRevenueEarnings")),
                r.optString("financials.revenueEarningsCurrency").map(QuoteCurrency::of));
    }

    // ---- analysts ----

    private static AnalystView analysts(Resolved r, Map<String, JsonNode> modules, Optional<EpsMethodology> requested) {
        List<JsonNode> history;
        List<JsonNode> estimates;
        List<JsonNode> epsTrend;
        List<JsonNode> epsRevisions;
        Optional<EpsMethodology> methodology;
        if (requested.isPresent()) {   // the variants alone: the default modules are on the default basis
            history = variantRows(modules, "earningsHistory", "history", requested.get());
            estimates = epsTrend = epsRevisions = variantRows(modules, "earningsTrend", "trend", requested.get());
            methodology = history.isEmpty() && estimates.isEmpty() ? Optional.empty() : requested;
        } else {
            history = r.list("analysts.earningsHistory");
            estimates = r.list("analysts.earningsEstimates");
            epsTrend = r.list("analysts.epsTrend");
            epsRevisions = r.list("analysts.epsRevisions");
            methodology = r.optString("analysts.epsMethodology").flatMap(EquityDetailBuilder::epsMethodology);
        }
        return new AnalystView(
                r.string("analysts.recommendationKey"),
                r.optCluster("targets", EquityDetailBuilder::targets),
                r.optCluster("rating", EquityDetailBuilder::rating),
                RowMappers.recommendationTrend(r.list("analysts.recommendationTrend")),
                RowMappers.earningsHistory(history),
                RowMappers.estimates(estimates, "earningsEstimate"),
                RowMappers.estimates(r.list("analysts.revenueEstimates"), "revenueEstimate"),
                RowMappers.epsTrend(epsTrend),
                RowMappers.epsRevisions(epsRevisions),
                RowMappers.growth(r.list("analysts.growthEstimates")),
                methodology,
                RowMappers.upgradesDowngrades(r.list("analysts.upgradesDowngrades")),
                RowMappers.secFilings(r.list("analysts.secFilings")));
    }

    /** The rows under {@code field} of {@code module}'s {@code methodology} variant; empty when Yahoo did not answer it. */
    private static List<JsonNode> variantRows(
            Map<String, JsonNode> modules, String module, String field, EpsMethodology methodology) {
        JsonNode variant = modules.get(DetailSpecs.epsVariant(module, methodology));
        if (variant == null || !variant.path(field).isArray()) {
            return List.of();
        }
        var rows = new ArrayList<JsonNode>();
        variant.path(field).forEach(rows::add);
        return List.copyOf(rows);
    }

    /** Yahoo's {@code defaultMethodology} label; one it may add later is dropped, not fatal. */
    private static Optional<EpsMethodology> epsMethodology(String wire) {
        Optional<EpsMethodology> methodology = WireEnum.find(EpsMethodology.values(), wire);
        if (methodology.isEmpty()) {
            LOG.atDebug().addKeyValue("reason", "unknown").log("Dropped EPS methodology {}: not a known label", wire);
        }
        return methodology;
    }

    private static Targets targets(Resolved r) {
        return new Targets(
                r.decimal("analysts.targets.low"),
                r.decimal("analysts.targets.mean"),
                r.decimal("analysts.targets.median"),
                r.decimal("analysts.targets.high"),
                r.intValue("analysts.targets.analystCount"));
    }

    private static Rating rating(Resolved r) {
        return new Rating(r.decimal("analysts.rating.mean"));
    }

    // ---- ownership ----

    private static Ownership ownership(Resolved r, Map<String, JsonNode> modules) {
        JsonNode netShareModule = modules.get("netSharePurchaseActivity");
        if (netShareModule == null) {
            throw new IllegalStateException("netSharePurchaseActivity module missing though the field resolved");
        }
        return new Ownership(
                breakdown(r),
                RowMappers.holders(r.list("ownership.institutions")),
                RowMappers.holders(r.list("ownership.funds")),
                RowMappers.insiders(r.list("ownership.insiders")),
                RowMappers.insiderTransactions(r.list("ownership.insiderTransactions")),
                RowMappers.netSharePurchaseActivity(netShareModule));
    }

    private static Breakdown breakdown(Resolved r) {
        return new Breakdown(
                r.decimal("ownership.breakdown.insidersPercentHeld"),
                r.decimal("ownership.breakdown.institutionsPercentHeld"),
                r.decimal("ownership.breakdown.institutionsFloatPercentHeld"),
                r.intValue("ownership.breakdown.institutionsCount"));
    }
}
