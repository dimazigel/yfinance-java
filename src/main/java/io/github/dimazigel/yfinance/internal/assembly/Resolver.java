package io.github.dimazigel.yfinance.internal.assembly;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * Executes a field table against a payload: first source that has the value wins. For a spec marked
 * {@link FieldSpec#zeroIsAbsent()}, a numeric {@code 0} does not count as having the value: the next
 * source is tried, and the field is reported in {@link Resolved#zeroPlaceholders()}.
 */
public final class Resolver {

    private Resolver() {}

    public static Resolved resolve(Payload payload, List<FieldSpec> specs) {
        var byName = new LinkedHashMap<String, FieldSpec>();
        var values = new LinkedHashMap<String, JsonNode>();
        var units = new LinkedHashMap<String, Unit>();
        var missing = new ArrayList<String>();
        var zeros = new ArrayList<String>();
        for (FieldSpec spec : specs) {
            byName.put(spec.name(), spec);
            boolean resolved = false;
            boolean zeroSeen = false;
            for (WirePath path : spec.paths()) {
                Optional<JsonNode> found = payload.find(path);
                if (found.isPresent() && spec.zeroIsAbsent() && isZero(found.get())) {
                    zeroSeen = true;
                    continue;
                }
                if (found.isPresent()) {
                    values.put(spec.name(), found.get());
                    units.put(spec.name(), path.unit().orElse(spec.unit()));
                    resolved = true;
                    break;
                }
            }
            if (zeroSeen && !resolved) {
                zeros.add(spec.name());
            }
            if (!resolved && spec.kind() == Kind.REQUIRED) {
                missing.add(spec.name());
            }
        }
        return new Resolved(byName, values, units, missing, zeros);
    }

    /** A number, or a numeric string, equal to zero; anything else (including a malformed string) is not. */
    private static boolean isZero(JsonNode node) {
        if (!node.isNumber() && !node.isString()) {
            return false;
        }
        try {
            return JsonValues.toDecimal(node).signum() == 0;
        } catch (NumberFormatException e) {
            return false; // left for the typed accessor to reject as malformed
        }
    }
}
