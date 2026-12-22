package io.github.dimazigel.yfinance.instrument;

import io.github.dimazigel.yfinance.enums.CorporateActionType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * A corporate action Yahoo shows as announced, such as a declared dividend or an upcoming split
 * ({@code Ticker.corporate_actions} in Python yfinance).
 *
 * @param type        dividend or split
 * @param date        the action's day — the ex-date for a dividend. Yahoo sends midnight in the
 *                    exchange's time zone; the day is read by adding 13 hours to that instant and
 *                    flooring to the UTC day, which is right for every zone from UTC−10 to UTC+13
 *                    (yfinance#3125)
 * @param amount      the cash amount per share, in the quote currency (dividends)
 * @param splitRatio  the ratio as Yahoo writes it, e.g. {@code 1:20} (splits)
 * @param header      Yahoo's short title, e.g. {@code Dividend}
 * @param description Yahoo's sentence describing the action
 */
public record CorporateAction(
        CorporateActionType type,
        LocalDate date,
        Optional<BigDecimal> amount,
        Optional<String> splitRatio,
        Optional<String> header,
        Optional<String> description) {}
