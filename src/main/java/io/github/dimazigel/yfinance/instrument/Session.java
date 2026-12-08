package io.github.dimazigel.yfinance.instrument;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The regular-session intraday tier; every class except mutual funds (NAV once a day).
 *
 * <p>{@code volume} is optional: Yahoo withholds it for some indices by client region (on
 * 2026-12-08 a US client got ^BSESN without it, a client in the UAE got 0).
 */
public record Session(BigDecimal open, BigDecimal dayLow, BigDecimal dayHigh, Optional<Long> volume) {}
