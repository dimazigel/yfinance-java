package io.github.dimazigel.yfinance.calendar;

import io.github.dimazigel.yfinance.enums.EarningsTiming;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/**
 * One company's earnings announcement for one fiscal period: a report that happened
 * ({@code epsActual} present) or a date announced or expected (empty). A past date can stay without
 * an actual where Yahoo has no result for it (1299.HK).
 *
 * @param symbol the listing
 * @param companyName the company's name
 * @param region the listing's region in Yahoo's two-letter code, e.g. {@code us}
 * @param marketCap the market capitalisation <em>today</em>, also on a past event, in the listing's
 *     own currency; meant for filtering a calendar
 * @param time when; how much the time of day means is {@code timing}'s to say. A report becomes
 *     public at this moment only when {@code timing} is {@link EarningsTiming#EXACT}
 * @param timing what the time of day is worth; empty for a kind Yahoo has added since
 * @param isEstimate whether the date is Yahoo's estimate, not yet confirmed by the company
 * @param fiscalYear the company's own fiscal year
 * @param fiscalPeriod the fiscal quarter or half, {@code Q1} to {@code Q4}, {@code H1} or {@code H2}
 * @param epsEstimate the analysts' consensus for earnings per share, adjusted for later splits and
 *     rounded by Yahoo to two decimals (AAPL's for 1999 is 0.01); an estimate of 0 can mean that
 *     there was none
 * @param epsActual the reported earnings per share, adjusted and rounded likewise; empty until reported
 * @param epsSurprise the difference from the estimate as a fraction of it ({@code 0.058} for 5.8 %),
 *     computed by Yahoo from unrounded figures
 */
public record EarningsEvent(
        Symbol symbol,
        Optional<String> companyName,
        Optional<String> region,
        Optional<BigDecimal> marketCap,
        Instant time,
        Optional<EarningsTiming> timing,
        boolean isEstimate,
        Optional<Integer> fiscalYear,
        Optional<String> fiscalPeriod,
        Optional<BigDecimal> epsEstimate,
        Optional<BigDecimal> epsActual,
        Optional<BigDecimal> epsSurprise) {}
