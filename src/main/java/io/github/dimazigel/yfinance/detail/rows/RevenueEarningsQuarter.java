package io.github.dimazigel.yfinance.detail.rows;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Revenue and net income for one quarter, from the {@code earnings} module's
 * {@code financialsChart.quarterly} (Python's {@code Ticker.quarterly_earnings}).
 *
 * @param quarter the calendar quarter as Yahoo labels it, such as {@code 4Q2025}
 * @param fiscalQuarter the issuer's fiscal quarter as Yahoo labels it ({@code 1Q2026} for Apple's
 *     calendar {@code 4Q2025}); the same label as {@code quarter} when the fiscal year is the calendar year
 * @param revenue total revenue, in the currency of {@code FinancialHealth.revenueEarningsCurrency}
 * @param earnings net income, in the same currency; negative for a loss
 * @param profitMargin {@code earnings / revenue}, as a fraction
 */
public record RevenueEarningsQuarter(
        String quarter,
        Optional<String> fiscalQuarter,
        Optional<BigDecimal> revenue,
        Optional<BigDecimal> earnings,
        Optional<BigDecimal> profitMargin) {}
