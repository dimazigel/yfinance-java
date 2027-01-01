package io.github.dimazigel.yfinance.instrument;

import java.math.BigDecimal;

/**
 * Dividends paid over the trailing twelve months.
 *
 * @param rate  the amount per share in the major unit of the currency the company declares it in: pounds for
 *              LLOY.L, whose price is in pence, and euros for ULVR.L, whose price is too
 * @param yield a fraction of the price. Yahoo does not convert between currencies, so where the dividend is
 *              declared in another currency than the price (ULVR.L, RIO.L) it is off by their exchange rate;
 *              {@link Equity#currentDividend()} is not
 */
public record TrailingDividend(BigDecimal rate, BigDecimal yield) {}
