package io.github.dimazigel.yfinance.detail;

import io.github.dimazigel.yfinance.detail.rows.EarningsHistoryEntry;
import io.github.dimazigel.yfinance.detail.rows.EpsRevisionsPeriod;
import io.github.dimazigel.yfinance.detail.rows.EpsTrendPeriod;
import io.github.dimazigel.yfinance.detail.rows.GrowthEstimate;
import io.github.dimazigel.yfinance.detail.rows.InsiderHolder;
import io.github.dimazigel.yfinance.detail.rows.InsiderTransaction;
import io.github.dimazigel.yfinance.detail.rows.InstitutionalHolder;
import io.github.dimazigel.yfinance.detail.rows.PeriodEstimate;
import io.github.dimazigel.yfinance.detail.rows.RecommendationPeriod;
import io.github.dimazigel.yfinance.detail.rows.RevenueEarningsQuarter;
import io.github.dimazigel.yfinance.detail.rows.RevenueEarningsYear;
import io.github.dimazigel.yfinance.detail.rows.SecFiling;
import io.github.dimazigel.yfinance.detail.rows.UpgradeDowngrade;
import io.github.dimazigel.yfinance.enums.EpsMethodology;
import io.github.dimazigel.yfinance.instrument.QuoteCurrency;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Equity detail: company profile, statistics, financial health, analyst view and ownership,
 * assembled from the equity quoteSummary modules.
 */
public record EquityDetail(
        Symbol symbol,
        CompanyProfile profile,
        Statistics statistics,
        FinancialHealth financials,
        AnalystView analysts,
        Ownership ownership,
        Instant fetchedAt) {

    /**
     * Company profile from the {@code assetProfile}/{@code summaryProfile} modules. {@code sectorKey}
     * and {@code industryKey} are Yahoo's keys for the sector and industry named by {@code sector}
     * and {@code industry}: {@code YFinance.industry(industryKey)} opens the industry page, and
     * {@code SectorKey.ofKey(sectorKey)} gives the argument of {@code YFinance.sector(...)}.
     */
    public record CompanyProfile(
            String sector,
            String industry,
            String sectorKey,
            String industryKey,
            String country,
            String city,
            String address1,
            URI website,
            String longBusinessSummary,
            List<Officer> officers,
            Optional<Integer> fullTimeEmployees,
            Optional<String> phone,
            Optional<String> state,
            Optional<String> zip,
            Optional<URI> irWebsite,
            Optional<Governance> governance) {

        public CompanyProfile {
            officers = List.copyOf(officers);
        }
    }

    /** A named company officer. */
    public record Officer(String name, String title, Optional<Integer> age, Optional<Long> totalPay) {}

    /** Board and management governance risk scores (1 lowest risk, 10 highest). */
    public record Governance(
            int auditRisk, int boardRisk, int compensationRisk, int shareholderRightsRisk, int overallRisk) {}

    /**
     * Ownership and valuation statistics from {@code defaultKeyStatistics} and related modules.
     *
     * <p><b>Four of these are wrong for a company that reports in another currency than its shares are priced in</b>
     * ({@link io.github.dimazigel.yfinance.instrument.Equity#reportsInAnotherCurrency()}), because Yahoo does not
     * convert: {@code priceToSales}, {@code enterpriseValue}, {@code enterpriseToRevenue} and
     * {@code enterpriseToEbitda}. TM, priced in dollars with its accounts in yen, had a price to sales of 0.0049 on
     * 2027-01-02 where 0.80 is right. Multiply {@code priceToSales} by the units of the reporting currency that one
     * unit of the (major) price currency buys. The enterprise value adds a market value in the one currency to debt in
     * the other, so no rate repairs it; the market cap times that rate, plus {@code totalDebt} less {@code totalCash},
     * is roughly the right one, in the reporting currency. {@code YFinance.valuationHistory} has all of them converted, as of the end of
     * a quarter or fiscal year, for about two in three such companies.
     *
     * <p>The three enterprise value figures are also far too high for some depositary receipts that have one currency
     * (DEO and BP in New York, 13 and 4 times). The same sum, market cap plus debt less cash, shows which.
     *
     * @param dividendDate the next dividend payment date
     */
    public record Statistics(
            long floatShares,
            BigDecimal heldPercentInsiders,
            BigDecimal heldPercentInstitutions,
            BigDecimal profitMargins,
            Optional<BigDecimal> beta,
            Optional<BigDecimal> enterpriseValue,
            Optional<BigDecimal> enterpriseToRevenue,
            Optional<BigDecimal> enterpriseToEbitda,
            Optional<FiscalCalendar> fiscal,
            Optional<BigDecimal> pegRatio,
            Optional<BigDecimal> payoutRatio,
            Optional<BigDecimal> priceToSales,
            Optional<BigDecimal> earningsQuarterlyGrowth,
            Optional<ShortInterest> shortInterest,
            Optional<LastSplit> lastSplit,
            Optional<LastDividend> lastDividend,
            Optional<LocalDate> exDividendDate,
            Optional<BigDecimal> fiveYearAvgDividendYield,
            Optional<LocalDate> dividendDate) {}

    /** The issuer's fiscal calendar. */
    public record FiscalCalendar(LocalDate lastFiscalYearEnd, LocalDate nextFiscalYearEnd, LocalDate mostRecentQuarter) {}

    /** A short-interest snapshot as of {@link #date()}. */
    public record ShortInterest(
            long sharesShort,
            BigDecimal shortRatio,
            LocalDate date,
            long sharesShortPriorMonth,
            BigDecimal percentSharesOut,
            Optional<BigDecimal> percentOfFloat) {}

    /** The issuer's most recent stock split. */
    public record LastSplit(LocalDate date, String factor) {}

    /** The issuer's most recent dividend payment. */
    public record LastDividend(BigDecimal value, LocalDate date) {}

    /**
     * Financial health metrics from the {@code financialData} module, and the issuer's revenue and
     * net income for its last fiscal years and quarters from the {@code earnings} module (Python's
     * {@code Ticker.earnings} / {@code quarterly_earnings}). The two lists are empty when Yahoo
     * serves none; {@code revenueEarningsCurrency} is the currency of their amounts, empty when Yahoo
     * does not name it.
     */
    public record FinancialHealth(
            BigDecimal currentPrice,
            BigDecimal totalRevenue,
            BigDecimal revenuePerShare,
            BigDecimal grossProfits,
            Margins margins,
            BigDecimal totalCash,
            BigDecimal totalCashPerShare,
            BigDecimal totalDebt,
            Optional<BigDecimal> revenueGrowth,
            Optional<BigDecimal> debtToEquity,
            Optional<BigDecimal> ebitda,
            Optional<BigDecimal> freeCashflow,
            Optional<BigDecimal> operatingCashflow,
            Optional<BigDecimal> returnOnEquity,
            Optional<BigDecimal> returnOnAssets,
            Optional<Liquidity> liquidity,
            Optional<BigDecimal> earningsGrowth,
            List<RevenueEarningsYear> yearlyRevenueEarnings,
            List<RevenueEarningsQuarter> quarterlyRevenueEarnings,
            Optional<QuoteCurrency> revenueEarningsCurrency) {

        public FinancialHealth {
            yearlyRevenueEarnings = List.copyOf(yearlyRevenueEarnings);
            quarterlyRevenueEarnings = List.copyOf(quarterlyRevenueEarnings);
        }
    }

    /** Profit margins as fractions of revenue. */
    public record Margins(BigDecimal gross, BigDecimal operating, BigDecimal ebitda) {}

    /** Short-term liquidity ratios. */
    public record Liquidity(BigDecimal currentRatio, BigDecimal quickRatio) {}

    /**
     * Analyst coverage: recommendations, price targets, estimates and rating history.
     * {@code epsMethodology} is the accounting basis of the EPS lists ({@code earningsHistory},
     * {@code earningsEstimates}, {@code epsTrend}, {@code epsRevisions}): the one requested, or else
     * the ticker's default as Yahoo names it; empty when Yahoo names none or one this library does
     * not know, or when a basis was requested and none of those lists came back (they are then all
     * empty). Revenue and growth estimates do not depend on it.
     */
    public record AnalystView(
            String recommendationKey,
            Optional<Targets> targets,
            Optional<Rating> rating,
            List<RecommendationPeriod> recommendationTrend,
            List<EarningsHistoryEntry> earningsHistory,
            List<PeriodEstimate> earningsEstimates,
            List<PeriodEstimate> revenueEstimates,
            List<EpsTrendPeriod> epsTrend,
            List<EpsRevisionsPeriod> epsRevisions,
            List<GrowthEstimate> growthEstimates,
            Optional<EpsMethodology> epsMethodology,
            List<UpgradeDowngrade> upgradesDowngrades,
            List<SecFiling> secFilings) {

        public AnalystView {
            recommendationTrend = List.copyOf(recommendationTrend);
            earningsHistory = List.copyOf(earningsHistory);
            earningsEstimates = List.copyOf(earningsEstimates);
            revenueEstimates = List.copyOf(revenueEstimates);
            epsTrend = List.copyOf(epsTrend);
            epsRevisions = List.copyOf(epsRevisions);
            growthEstimates = List.copyOf(growthEstimates);
            upgradesDowngrades = List.copyOf(upgradesDowngrades);
            secFilings = List.copyOf(secFilings);
        }
    }

    /** Consensus analyst price targets, in the currency of the price, not the one the company reports in. */
    public record Targets(BigDecimal low, BigDecimal mean, BigDecimal median, BigDecimal high, int analystCount) {}

    /**
     * Consensus analyst rating (1 strong buy, 5 strong sell). The display string Yahoo pairs with it
     * ({@code "2.2 - Buy"}) is a v7 field and lives on the snapshot: {@code Equity.averageAnalystRating()}.
     */
    public record Rating(BigDecimal mean) {}

    /** Ownership breakdown, institutional/insider holders and net insider activity. */
    public record Ownership(
            Breakdown breakdown,
            List<InstitutionalHolder> institutions,
            List<InstitutionalHolder> funds,
            List<InsiderHolder> insiders,
            List<InsiderTransaction> insiderTransactions,
            NetSharePurchaseActivity netSharePurchaseActivity) {

        public Ownership {
            institutions = List.copyOf(institutions);
            funds = List.copyOf(funds);
            insiders = List.copyOf(insiders);
            insiderTransactions = List.copyOf(insiderTransactions);
        }
    }

    /** Aggregate ownership percentages from the {@code majorHoldersBreakdown} module. */
    public record Breakdown(
            BigDecimal insidersPercentHeld,
            BigDecimal institutionsPercentHeld,
            BigDecimal institutionsFloatPercentHeld,
            int institutionsCount) {}

    /** Aggregated insider buy/sell activity over a trailing period (e.g. {@code 6m}). */
    public record NetSharePurchaseActivity(
            String period,
            Optional<Integer> buyCount,
            Optional<Long> buyShares,
            Optional<Integer> sellCount,
            Optional<Long> sellShares,
            Optional<Integer> netCount,
            Optional<Long> netShares,
            Optional<Long> totalInsiderShares) {}
}
