package io.github.dimazigel.yfinance.fundamentals;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * One analyst firm's current rating of a symbol, with Yahoo's scores of the firm's record on it.
 *
 * @param firm             the analyst firm
 * @param overallScore     Yahoo's overall accuracy score of the firm on this symbol, 0 to 100
 * @param directionScore   its score for the direction of the calls, 0 to 100
 * @param priceTargetScore its score for the price targets, 0 to 100
 * @param rating           the rating as the firm words it, such as {@code Outperform}
 * @param priceTarget      the current price target, adjusted for later stock splits
 * @param date             the day the rating was announced
 */
public record AnalystRating(
        String firm,
        Optional<BigDecimal> overallScore,
        Optional<BigDecimal> directionScore,
        Optional<BigDecimal> priceTargetScore,
        Optional<String> rating,
        Optional<BigDecimal> priceTarget,
        Optional<LocalDate> date) {}
