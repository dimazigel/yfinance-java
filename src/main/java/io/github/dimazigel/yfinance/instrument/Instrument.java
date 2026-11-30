package io.github.dimazigel.yfinance.instrument;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.dimazigel.yfinance.valueobject.Symbol;
import java.time.Instant;

/**
 * An instrument as Yahoo describes it, typed by asset class. Sealed: a {@code switch} over it is
 * exhaustive. Every class carries the universal {@link Core}; class records add what their class
 * guarantees (non-null) or sometimes has ({@code Optional}); see the design's Appendix A.
 *
 * <p>In JSON an instrument carries its {@link #assetClass()} as {@code "assetClass"}, which Jackson reads back as
 * the type id: {@code readValue(json, Instrument.class)} returns the right record. Written for readers, the property
 * is not read as data, and JSON without it fails instead of guessing a class.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "assetClass")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Equity.class, name = "EQUITY"),
    @JsonSubTypes.Type(value = Etf.class, name = "ETF"),
    @JsonSubTypes.Type(value = MutualFund.class, name = "MUTUAL_FUND"),
    @JsonSubTypes.Type(value = Index.class, name = "INDEX"),
    @JsonSubTypes.Type(value = Crypto.class, name = "CRYPTO"),
    @JsonSubTypes.Type(value = FxPair.class, name = "FX"),
    @JsonSubTypes.Type(value = Future.class, name = "FUTURE"),
    @JsonSubTypes.Type(value = Unclassified.class, name = "UNCLASSIFIED")
})
public sealed interface Instrument permits Equity, Etf, MutualFund, Index, Crypto, FxPair, Future, Unclassified {

    Core core();

    /**
     * The asset class, one constant per record ({@link AssetClass#UNCLASSIFIED} for an {@link Unclassified}, which
     * keeps the class it attempted in {@code attempted()}); the JSON type id.
     */
    @JsonProperty(value = "assetClass", access = JsonProperty.Access.READ_ONLY)
    AssetClass assetClass();

    /** When this snapshot was fetched (wall clock); the as-of for storage. */
    Instant fetchedAt();

    default Symbol symbol() {
        return core().symbol();
    }
}
