package io.github.dimazigel.yfinance.fundamentals;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One line item's value together with the reporting period it belongs to; see
 * {@link FinancialStatement#latestReported}.
 *
 * @param period the reporting period's end date
 * @param value  the value Yahoo reported for that period
 */
public record ReportedValue(LocalDate period, BigDecimal value) {}
