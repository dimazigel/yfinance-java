package io.github.dimazigel.yfinance.enums;

/** What an earnings event's time of day is worth ({@code startdatetimetype} on Yahoo's wire). */
public enum EarningsTiming implements WireEnum {
    /** Before the market opens; the time itself is only a placeholder. */
    BEFORE_OPEN("BMO"),
    /** After the market closes; the time itself is only a placeholder. */
    AFTER_CLOSE("AMC"),
    /** The time is the announcement's own. */
    EXACT("TAS"),
    /** Yahoo knows the day only; the time is a placeholder. */
    UNKNOWN("TNS");

    private final String wireValue;

    EarningsTiming(String wireValue) {
        this.wireValue = wireValue;
    }

    @Override
    public String wireValue() {
        return wireValue;
    }
}
