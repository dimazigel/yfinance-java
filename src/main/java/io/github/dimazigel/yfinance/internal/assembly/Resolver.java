package io.github.dimazigel.yfinance.internal.assembly;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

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
        deriveDailyChange(values, units, missing);
        return new Resolved(byName, values, units, missing, zeros);
    }

    /**
     * Fills {@code change} and {@code changePercent} (as a fraction) from the price and the previous close, which
     * define them, where no source has them: Yahoo has left both out for CME Group futures since 2027-01-02.
     */
    private static void deriveDailyChange(Map<String, JsonNode> values, Map<String, Unit> units, List<String> missing) {
        JsonNode price = values.get("price");
        JsonNode close = values.get("previousClose");
        if (price == null || close == null || !(missing.contains("change") || missing.contains("changePercent"))) {
            return;
        }
        BigDecimal previous;
        BigDecimal change;
        try {
            previous = JsonValues.toDecimal(close);
            change = JsonValues.toDecimal(price).subtract(previous);
        } catch (NumberFormatException e) {
            return; // the two stay missing; the malformed number is the typed accessor's to reject
        }
        if (missing.remove("change")) {
            values.put("change", JsonNodeFactory.instance.numberNode(change));
            units.put("change", Unit.RAW);
        }
        if (previous.signum() != 0 && missing.remove("changePercent")) {
            values.put("changePercent", JsonNodeFactory.instance.numberNode(change.divide(previous, MathContext.DECIMAL64)));
            units.put("changePercent", Unit.RAW);
        }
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
