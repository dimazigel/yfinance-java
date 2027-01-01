package io.github.dimazigel.yfinance.internal.assembly.build;

import io.github.dimazigel.yfinance.internal.assembly.JsonValues;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Helpers over JsonNode, unwrapping {raw, fmt} like Payload.present. The lenient helpers ({@link
 * #uri}, {@link #isoDate}) log what they drop at DEBUG; the numeric ones parse strictly, like
 * {@code Resolved}, so a non-numeric string fails instead of reading as 0.
 */
final class Nodes {

    private static final Logger LOG = LoggerFactory.getLogger(Nodes.class);

    private Nodes() {}

    static Optional<JsonNode> get(JsonNode node, String key) {
        JsonNode v = node.path(key);
        if (v.isObject() && v.has("raw")) v = v.get("raw");
        if (v.isMissingNode() || v.isNull() || (v.isString() && v.asString().isBlank()) || ((v.isObject() || v.isArray()) && v.isEmpty())) return Optional.empty();
        return Optional.of(v);
    }

    /** As {@link #get}, and empty for {@code "Infinity"} or {@code "NaN"}. */
    private static Optional<JsonNode> number(JsonNode node, String key) {
        return get(node, key).filter(v -> !JsonValues.isNotFinite(v));
    }

    static BigDecimal decimal(JsonNode node, String key) {
        return number(node, key).map(JsonValues::toDecimal).orElseThrow(() -> new IllegalStateException("missing " + key));
    }

    static Optional<BigDecimal> optDecimal(JsonNode node, String key) {
        return number(node, key).map(JsonValues::toDecimal);
    }

    static Optional<Long> optLong(JsonNode node, String key) {
        return number(node, key).map(JsonValues::toLong);
    }

    static Optional<Integer> optInt(JsonNode node, String key) {
        return number(node, key).map(JsonValues::toInt);
    }

    static String string(JsonNode node, String key) {
        return get(node, key).map(JsonNode::asString).orElseThrow(() -> new IllegalStateException("missing " + key));
    }

    static Optional<String> optString(JsonNode node, String key) {
        return get(node, key).map(JsonNode::asString);
    }

    static Optional<Instant> optInstantSeconds(JsonNode node, String key) {
        return number(node, key).map(v -> Instant.ofEpochSecond(JsonValues.toLong(v)));
    }

    static Optional<LocalDate> optDateSeconds(JsonNode node, String key) {
        return optInstantSeconds(node, key).map(i -> LocalDate.ofInstant(i, ZoneOffset.UTC));
    }

    /** An ISO date such as {@code 2026-09-30}; empty if absent or unparseable. */
    static Optional<LocalDate> optIsoDate(JsonNode node, String key) {
        return optString(node, key).flatMap(Nodes::isoDate);
    }

    private static Optional<LocalDate> isoDate(String value) {
        try {
            return Optional.of(LocalDate.parse(value.strip()));
        } catch (DateTimeParseException e) {
            LOG.atDebug().addKeyValue("value", value).addKeyValue("reason", e.getMessage())
                    .log("Dropped unparseable ISO date '{}'", value);
            return Optional.empty();
        }
    }

    static Optional<URI> optUri(JsonNode node, String key) {
        return optString(node, key).flatMap(Nodes::uri);
    }

    /** A URI, or empty (logged at DEBUG) when Yahoo's text is not one; callers of optional URL fields use this. */
    static Optional<URI> uri(String s) {
        try {
            return Optional.of(new URI(s));
        } catch (URISyntaxException e) {
            LOG.atDebug().addKeyValue("value", s).addKeyValue("reason", e.getReason())
                    .log("Dropped malformed URI '{}': {}", s, e.getReason());
            return Optional.empty();
        }
    }

    /** Yahoo's "[{key: value}, ...]" lists: one map entry per element. */
    static List<Map.Entry<String, BigDecimal>> singleKeyList(List<JsonNode> nodes) {
        var out = new ArrayList<Map.Entry<String, BigDecimal>>();
        for (JsonNode n : nodes) {
            var it = n.properties().iterator();
            if (it.hasNext()) {
                var e = it.next();
                number(n, e.getKey()).ifPresent(v -> out.add(Map.entry(e.getKey(), JsonValues.toDecimal(v))));
            }
        }
        return List.copyOf(out);
    }
}
