package io.github.dimazigel.yfinance.enums;

/**
 * The accounting basis of Yahoo's earnings-per-share estimates, trend, revisions and history. Yahoo
 * serves each ticker's EPS on a default basis, named by the {@code defaultMethodology} it sends
 * beside the lists, and serves either basis on request.
 */
public enum EpsMethodology implements WireEnum {
    /** As reported under GAAP. */
    GAAP("gaap"),
    /** Normalized (non-GAAP): adjusted for one-off items; Yahoo's wire value is {@code nongaap}. */
    NORMALIZED("nongaap");

    private final String wireValue;

    EpsMethodology(String wireValue) {
        this.wireValue = wireValue;
    }

    @Override
    public String wireValue() {
        return wireValue;
    }
}
