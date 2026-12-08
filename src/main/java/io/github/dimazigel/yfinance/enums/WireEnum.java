package io.github.dimazigel.yfinance.enums;

import java.util.Optional;

/**
 * An enum whose constants map to a stable string used on the Yahoo Finance wire.
 */
public interface WireEnum {

    /** The exact string Yahoo Finance expects/returns for this constant. */
    String wireValue();

    /**
     * Resolves the constant whose {@link #wireValue()} equals {@code wire}, for a value that must be
     * known — a caller's argument.
     *
     * @param values the enum's constants, {@code values()}
     * @param wire the wire string to resolve
     * @param label what the value is, for the exception message
     * @param <E> the enum type
     * @return the matching constant
     * @throws IllegalArgumentException if no constant matches
     */
    static <E extends Enum<E> & WireEnum> E fromWire(E[] values, String wire, String label) {
        return find(values, wire).orElseThrow(() -> new IllegalArgumentException("Unknown " + label + ": " + wire));
    }

    /**
     * Resolves the constant whose {@link #wireValue()} equals {@code wire}, or empty when none does —
     * for a value Yahoo sends, where one it adds later must be dropped rather than fail the call.
     *
     * @param values the enum's constants, {@code values()}
     * @param wire the wire string to resolve
     * @param <E> the enum type
     * @return the matching constant, or empty if no constant matches
     */
    static <E extends Enum<E> & WireEnum> Optional<E> find(E[] values, String wire) {
        for (E value : values) {
            if (value.wireValue().equals(wire)) {
                return Optional.of(value);
            }
        }
        return Optional.empty();
    }
}
