package io.github.dimazigel.yfinance.batch;

/** Why a symbol produced no value although nothing went wrong on the wire. Not worth retrying. */
public enum SkipReason {
    /**
     * Yahoo does not know the symbol: absent from the quote response, or quoteSummary's own
     * {@code Not Found} answer (any other quoteSummary 404 is an error, not a skip).
     */
    UNKNOWN_SYMBOL,
    /**
     * Yahoo quotes the symbol but leaves out a field every instrument has, such as a money market fund's
     * previous close (SWVXX); the detail names the fields.
     */
    INCOMPLETE,
    /** The caller asked for one asset class and the symbol is another. */
    WRONG_ASSET_CLASS,
    /** A guaranteed field was missing after all sources; see {@code Unclassified.missing()}. */
    DOWNGRADED,
    /** The requested data set does not exist for this asset class (e.g. statements for an index). */
    NOT_AVAILABLE_FOR_CLASS,
    /** A quoteSummary module the class guarantees was absent for this symbol. */
    MODULE_ABSENT,
    /**
     * Yahoo answered that it has no data for this symbol on this endpoint: unknown, delisted, or
     * never traded. Not worth retrying.
     */
    NO_DATA
}
