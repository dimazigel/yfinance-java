package io.github.dimazigel.yfinance.enums;

/** The kind of an announced corporate action ({@code meta.eventType} on Yahoo's wire). */
public enum CorporateActionType implements WireEnum {
    /** A declared cash dividend; the action's date is its ex-date. */
    DIVIDEND("DIVIDEND"),
    /** A stock split, forward or reverse. */
    SPLIT("SPLIT");

    private final String wireValue;

    CorporateActionType(String wireValue) {
        this.wireValue = wireValue;
    }

    @Override
    public String wireValue() {
        return wireValue;
    }
}
