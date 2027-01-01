package io.github.dimazigel.yfinance.internal.service;

import io.github.dimazigel.yfinance.enums.Frequency;
import io.github.dimazigel.yfinance.enums.LineItem;
import io.github.dimazigel.yfinance.enums.StatementType;
import io.github.dimazigel.yfinance.internal.mapper.CodedSeries;
import io.github.dimazigel.yfinance.internal.mapper.GapCodes;
import java.util.List;
import java.util.stream.Stream;

/**
 * Resolves the fundamental line-item keys requested per statement. Backed by the public
 * {@link LineItem} enum so the typed and string APIs share one source of truth. These are the
 * un-prefixed keys; the {@link io.github.dimazigel.yfinance.enums.Frequency} prefix is applied per request.
 */
final class FundamentalKeys {

    private FundamentalKeys() {}

    static List<String> forStatement(StatementType type) {
        return LineItem.forStatement(type).stream().map(LineItem::key).toList();
    }

    /**
     * The wire keys requested for {@code type} at {@code frequency}: one per line item in
     * declaration order, the frequency prefix and the key, or the coded key ({@link CodedSeries})
     * in its place for a line item Yahoo serves only that way; then the keys that fill the periods a
     * named series lacks ({@link GapCodes}).
     */
    static List<String> wireKeys(StatementType type, Frequency frequency) {
        return Stream.concat(
                        forStatement(type).stream()
                                .map(key -> CodedSeries.wireKey(key, frequency).orElse(frequency.wireValue() + key)),
                        GapCodes.wireKeys(type, frequency).stream())
                .toList();
    }
}
