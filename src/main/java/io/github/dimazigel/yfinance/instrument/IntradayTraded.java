package io.github.dimazigel.yfinance.instrument;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/** Classes with a regular intraday session (open/high/low/volume): all but mutual funds. */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "assetClass")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Equity.class, name = "EQUITY"),
    @JsonSubTypes.Type(value = Etf.class, name = "ETF"),
    @JsonSubTypes.Type(value = Index.class, name = "INDEX"),
    @JsonSubTypes.Type(value = Crypto.class, name = "CRYPTO"),
    @JsonSubTypes.Type(value = FxPair.class, name = "FX"),
    @JsonSubTypes.Type(value = Future.class, name = "FUTURE")
})
public sealed interface IntradayTraded permits Equity, Etf, Index, Crypto, FxPair, Future {
    Session session();
}
