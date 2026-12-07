package io.github.dimazigel.yfinance.detail.rows;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Revenue and net income for one fiscal year, from the {@code earnings} module's
 * {@code financialsChart.yearly} (Python's {@code Ticker.earnings}).
 *
 * @param fiscalYear the issuer's fiscal year, as Yahoo numbers it
 * @param revenue total revenue, in the currency of {@code FinancialHealth.revenueEarningsCurrency}
 * @param earnings net income, in the same currency; negative for a loss
 * @param profitMargin {@code earnings / revenue}, as a fraction
 */
public record RevenueEarningsYear(
        int fiscalYear,
        Optional<BigDecimal> revenue,
        Optional<BigDecimal> earnings,
        Optional<BigDecimal> profitMargin) {}
