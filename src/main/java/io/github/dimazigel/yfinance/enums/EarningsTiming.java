package io.github.dimazigel.yfinance.enums;

/** What an earnings event's time of day is worth ({@code startdatetimetype} on Yahoo's wire). */
public enum EarningsTiming implements WireEnum {
    /** Before the market opens; the time itself is only a placeholder. */
    BEFORE_OPEN("BMO"),
    /** After the market closes; the time itself is only a placeholder. */
    AFTER_CLOSE("AMC"),
    /** The time is the announcement's own, as Yahoo's news source stamped it. */
    EXACT("TAS"),
    /**
     * Only the day is known; the time is a placeholder. Also for two kinds Yahoo calls exact: the time of a
     * date it only estimates, and midnight in UTC or New York, a date without a time (one report in
     * twelve), where the day itself can be one off (TSLA's of 23 July 2024 is stamped the 24th, 00:00 UTC).
     */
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
