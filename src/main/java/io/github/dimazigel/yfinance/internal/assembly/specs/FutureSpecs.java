package io.github.dimazigel.yfinance.internal.assembly.specs;

import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.clustered;
import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.optional;
import static io.github.dimazigel.yfinance.internal.assembly.FieldSpec.required;
import static io.github.dimazigel.yfinance.internal.assembly.Unit.EPOCH_DATE;
import static io.github.dimazigel.yfinance.internal.assembly.Unit.RAW;

import io.github.dimazigel.yfinance.internal.assembly.FieldSpec;
import java.util.List;

/** Future snapshot: core, session, book, and contract-specific fields. */
public final class FutureSpecs {

    private FutureSpecs() {}

    /** The paths of {@link SessionSpecs}; optional here, because Yahoo leaves the session out for CME contracts. */
    private static final List<FieldSpec> SESSION = List.of(
            clustered("session", "open", RAW, "v7:regularMarketOpen", "qs:price.regularMarketOpen", "qs:summaryDetail.open"),
            clustered("session", "dayLow", RAW, "v7:regularMarketDayLow", "qs:price.regularMarketDayLow", "qs:summaryDetail.dayLow"),
            clustered("session", "dayHigh", RAW, "v7:regularMarketDayHigh", "qs:price.regularMarketDayHigh", "qs:summaryDetail.dayHigh"),
            optional("volume", RAW, "v7:regularMarketVolume", "qs:price.regularMarketVolume", "qs:summaryDetail.volume"));

    private static final List<FieldSpec> OWN = List.of(
            required("contract.contractSymbol", RAW, "v7:contractSymbol"),
            required("contract.expireDate", EPOCH_DATE, "v7:expireDate"),
            optional("contract.openInterest", RAW, "v7:openInterest"),
            required("contract.underlyingSymbol", RAW, "v7:underlyingSymbol"),
            required("contract.underlyingExchangeSymbol", RAW, "v7:underlyingExchangeSymbol"),
            required("contract.headSymbol", RAW, "v7:headSymbolAsString"));

    public static final List<FieldSpec> SNAPSHOT = Specs.concat(CoreSpecs.CORE, SESSION, BookSpecs.BOOK, OWN);
}
