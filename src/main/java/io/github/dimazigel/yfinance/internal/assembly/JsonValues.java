package io.github.dimazigel.yfinance.internal.assembly;

import java.math.BigDecimal;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The single place Yahoo's "number or numeric string" convention is decoded: most fields arrive as
 * a JSON number, but some arrive as a string ({@code "1234567"}). A number is read through Jackson's
 * typed accessor; a string is stripped and parsed strictly, so a non-numeric value or (for {@link
 * #toLong}/{@link #toInt}) a fractional string throws rather than silently reading as {@code 0}.
 */
public final class JsonValues {

    /** What Yahoo writes, as a string, where a division by zero left no number (SSNLF's adjusted closes up to 2011). */
    private static final Set<String> NOT_FINITE = Set.of("Infinity", "-Infinity", "NaN");

    private JsonValues() {}

    /** Whether {@code node} is {@code "Infinity"}, {@code "-Infinity"} or {@code "NaN"}: no value, where a number is expected. */
    public static boolean isNotFinite(JsonNode node) {
        return node.isString() && NOT_FINITE.contains(node.asString().strip());
    }

    /** {@code node} as a {@code long}: the typed accessor for a number, else a stripped, strictly-parsed string. */
    public static long toLong(JsonNode node) {
        return node.isNumber() ? node.longValue() : Long.parseLong(node.asString().strip());
    }

    /** {@code node} as an {@code int}: the typed accessor for a number, else a stripped, strictly-parsed string. */
    public static int toInt(JsonNode node) {
        return node.isNumber() ? node.intValue() : Integer.parseInt(node.asString().strip());
    }

    /** {@code node} as a {@link BigDecimal}: the typed accessor for a number, else a stripped, strictly-parsed string. */
    public static BigDecimal toDecimal(JsonNode node) {
        return node.isNumber() ? node.decimalValue() : new BigDecimal(node.asString().strip());
    }
}
