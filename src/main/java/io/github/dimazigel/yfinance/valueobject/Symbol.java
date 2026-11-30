package io.github.dimazigel.yfinance.valueobject;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;
import java.util.Objects;

/**
 * A Yahoo Finance ticker symbol (e.g. {@code AAPL}, {@code ^GSPC}, {@code BRK-B}, {@code ES=F}).
 *
 * <p>Symbols are trimmed and upper-cased, but Yahoo's special characters
 * ({@code ^ - = . }) are preserved.
 */
public record Symbol(String value) {

    public Symbol {
        Objects.requireNonNull(value, "value");
        var normalized = value.strip().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Symbol must not be blank");
        }
        value = normalized;
    }

    /**
     * The symbol for {@code value}, trimmed and upper-cased. Also how Jackson reads one from a JSON string, so JSON
     * is validated like any other input.
     *
     * @throws IllegalArgumentException if {@code value} is blank
     */
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static Symbol of(String value) {
        return new Symbol(value);
    }

    /** The normalized symbol; in JSON a symbol is this plain string. */
    @JsonValue
    @Override
    public String value() {
        return value;
    }

    @Override
    public String toString() {
        return value;
    }
}
