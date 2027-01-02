package io.github.dimazigel.yfinance.instrument;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;

/**
 * The currency Yahoo quotes an instrument in. Usually an ISO code ({@code USD}), but London quotes
 * in pence ({@code GBp}) and South Africa in cents ({@code ZAc}), which are not ISO currencies: the
 * raw code is always kept, and {@link #iso()} is present only when it is one.
 */
public record QuoteCurrency(String code, Optional<Currency> iso) {

    public QuoteCurrency {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(iso, "iso");
    }

    public static QuoteCurrency of(String code) {
        try {
            return new QuoteCurrency(code, Optional.of(Currency.getInstance(code)));
        } catch (IllegalArgumentException notIso) {
            return new QuoteCurrency(code, Optional.empty());
        }
    }

    /**
     * Whether prices are in a minor unit: {@code GBp}, {@code ZAc}, {@code ILA}, {@code USX}, {@code KWF}. Written to JSON as
     * {@code "pence"} for readers and ignored on read, where it is derived from {@link #code()} again.
     */
    @JsonProperty(access = JsonProperty.Access.READ_ONLY)
    public boolean isPence() {
        return unitsPerMajor() > 1;
    }

    /**
     * How many of this unit make one of the currency people count in: 100 for pence, South African and US
     * cents and agorot, 1,000 for Kuwaiti fils, 1 for any other code.
     */
    public int unitsPerMajor() {
        return switch (code) {
            case "GBp", "ZAc", "ILA", "USX" -> 100;
            case "KWF" -> 1000;
            default -> 1;
        };
    }

    /**
     * The currency this is a unit of: {@code GBP} for {@code GBp}, {@code KWD} for {@code KWF}, itself when it is not
     * a minor unit. Compare these, not the codes, to learn whether two amounts are in one currency: a London share is
     * priced in {@code GBp} and its company reports in {@code GBP}.
     */
    public QuoteCurrency major() {
        return switch (code) {
            case "GBp" -> of("GBP");
            case "ZAc" -> of("ZAR");
            case "ILA" -> of("ILS");
            case "USX" -> of("USD");
            case "KWF" -> of("KWD");
            default -> this;
        };
    }
}
