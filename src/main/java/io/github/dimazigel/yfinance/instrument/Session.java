package io.github.dimazigel.yfinance.instrument;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * The regular-session intraday tier; every class except mutual funds (NAV once a day).
 *
 * <p>{@code volume} is optional: Yahoo withholds it for some indices by client region (on
 * 2026-12-08 a US client got ^BSESN without it, a client in the UAE got 0). Unlike a share count, a
 * {@code 0} volume is kept as sent: it can be genuine (a listing that did not trade), and Yahoo
 * also serves 0 where it has no volume at all — every FX pair and most indices (^FTSE, ^N225,
 * ^VIX, ^BSESN from the UAE). When the quote row lacks the volume altogether, the snapshot asks
 * quoteSummary for it.
 */
public record Session(BigDecimal open, BigDecimal dayLow, BigDecimal dayHigh, Optional<Long> volume) {}
