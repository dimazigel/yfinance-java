package io.github.dimazigel.yfinance.internal.assembly.build;

import io.github.dimazigel.yfinance.instrument.Future;
import io.github.dimazigel.yfinance.internal.assembly.Resolved;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;

/** {@link Resolved} → {@link Future}. Callers must have checked {@code missingRequired()} first. */
public final class FutureBuilder {

    private FutureBuilder() {}

    public static Future build(Resolved r, Instant fetchedAt) {
        return new Future(
                CoreBuilder.build(r),
                r.optCluster("session", TierBuilders::session),
                TierBuilders.book(r),
                new Future.Contract(
                        r.bool("contract.contractSymbol"),
                        r.date("contract.expireDate"),
                        r.optLong("contract.openInterest"),
                        Symbol.of(r.string("contract.underlyingSymbol")),
                        r.string("contract.underlyingExchangeSymbol"),
                        Symbol.of(r.string("contract.headSymbol"))),
                fetchedAt);
    }
}
