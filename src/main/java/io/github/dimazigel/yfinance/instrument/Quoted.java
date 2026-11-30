package io.github.dimazigel.yfinance.instrument;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.Optional;

/** Classes Yahoo quotes with a bid/ask; present for almost all of them, hence Optional (design D5). */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "assetClass")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Equity.class, name = "EQUITY"),
    @JsonSubTypes.Type(value = Etf.class, name = "ETF"),
    @JsonSubTypes.Type(value = Index.class, name = "INDEX"),
    @JsonSubTypes.Type(value = FxPair.class, name = "FX"),
    @JsonSubTypes.Type(value = Future.class, name = "FUTURE")
})
public sealed interface Quoted permits Equity, Etf, Index, FxPair, Future {
    Optional<TopOfBook> book();
}
