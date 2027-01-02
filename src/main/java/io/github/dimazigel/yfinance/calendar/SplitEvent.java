package io.github.dimazigel.yfinance.calendar;

import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A stock split, reverse split or stock dividend, past or announced.
 *
 * @param symbol the listing
 * @param companyName the company's name
 * @param date the day it takes effect
 * @param ratio the ratio; empty where Yahoo's whole numbers have lost it (1 to 0, or 1 to 1 for a small
 *     stock dividend)
 */
public record SplitEvent(Symbol symbol, Optional<String> companyName, LocalDate date, Optional<Ratio> ratio) {

    /**
     * {@code numerator} new shares for {@code denominator} old ones: 4 and 1 for a 4-for-1 split, 1 and
     * 20 for a 1-for-20 reverse split. Yahoo states both as whole numbers, so an uneven ratio is
     * rounded; the split in a price history is the exact one.
     */
    public record Ratio(BigDecimal numerator, BigDecimal denominator) {}
}
