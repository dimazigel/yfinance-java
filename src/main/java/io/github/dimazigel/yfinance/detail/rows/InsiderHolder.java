package io.github.dimazigel.yfinance.detail.rows;

import java.time.Instant;
import java.util.Optional;

/**
 * A named insider's current position, from the {@code insiderHolders} module. Yahoo reports a
 * direct and an indirect holding separately; a row may carry either, both or neither.
 *
 * @param name the insider's name
 * @param relation the insider's role at the company, such as {@code Director}
 * @param latestTransactionDescription the kind of the latest transaction, such as {@code Sale}
 * @param latestTransactionDate when the latest transaction happened
 * @param positionDirect shares held directly
 * @param positionDirectDate the date the direct position was reported
 * @param positionIndirect shares held indirectly (through a trust, family member or entity)
 * @param positionIndirectDate the date the indirect position was reported
 */
public record InsiderHolder(
        String name,
        Optional<String> relation,
        Optional<String> latestTransactionDescription,
        Optional<Instant> latestTransactionDate,
        Optional<Long> positionDirect,
        Optional<Instant> positionDirectDate,
        Optional<Long> positionIndirect,
        Optional<Instant> positionIndirectDate) {}
