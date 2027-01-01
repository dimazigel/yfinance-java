package io.github.dimazigel.yfinance.internal.assembly;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/** Field values after resolution, with typed, unit-aware access. Built only by {@link Resolver}. */
public final class Resolved {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final Map<String, FieldSpec> specs;
    private final Map<String, JsonNode> values;
    private final Map<String, Unit> units; // effective unit: the winning path's override, else the field's
    private final List<String> missingRequired;
    private final List<String> zeroPlaceholders;

    Resolved(Map<String, FieldSpec> specs, Map<String, JsonNode> values, Map<String, Unit> units, List<String> missingRequired,
            List<String> zeroPlaceholders) {
        this.specs = Map.copyOf(specs);
        this.values = Map.copyOf(values);
        this.units = Map.copyOf(units);
        this.missingRequired = List.copyOf(missingRequired);
        this.zeroPlaceholders = List.copyOf(zeroPlaceholders);
    }

    /** Names of REQUIRED fields no source supplied, in spec order. Empty means the record can be built. */
    public List<String> missingRequired() {
        return missingRequired;
    }

    /**
     * Names of {@link FieldSpec#zeroIsAbsent()} fields that are absent although a source sent
     * {@code 0} for them (Yahoo's placeholder), in spec order — what the caller logs as dropped.
     */
    public List<String> zeroPlaceholders() {
        return zeroPlaceholders;
    }

    public boolean has(String name) {
        return values.containsKey(name);
    }

    /**
     * True when every field declared in {@code cluster} resolved. Throws {@link IllegalArgumentException} for
     * a cluster no spec declares, so a typo cannot pass as "present".
     */
    public boolean clusterPresent(String cluster) {
        List<FieldSpec> members = specs.values().stream()
                .filter(s -> s.cluster().filter(cluster::equals).isPresent())
                .toList();
        if (members.isEmpty()) {
            throw new IllegalArgumentException("no field declares cluster " + cluster);
        }
        return members.stream().allMatch(s -> values.containsKey(s.name()));
    }

    /**
     * {@code build} applied to {@code this} when every member of {@code cluster} resolved, empty
     * otherwise. {@code build} may read the cluster's members with the plain (non-{@code opt})
     * accessors, since {@link #clusterPresent(String)} being true guarantees they are all present.
     * Replaces the repeated {@code clusterPresent(x) ? Optional.of(build(this)) : Optional.empty()}
     * ternary the builders otherwise write by hand for every optional cluster.
     */
    public <T> Optional<T> optCluster(String cluster, Function<Resolved, T> build) {
        return clusterPresent(cluster) ? Optional.of(build.apply(this)) : Optional.empty();
    }

    // ---- required accessors: absent -> IllegalStateException (check missingRequired() first)

    public JsonNode node(String name) {
        JsonNode node = values.get(name);
        if (node == null) {
            throw new IllegalStateException("Field '" + name + "' was not resolved; check missingRequired() before building");
        }
        return node;
    }

    public BigDecimal decimal(String name) {
        return convertDecimal(name, node(name));
    }

    public long longValue(String name) {
        return JsonValues.toLong(node(name));
    }

    public int intValue(String name) {
        return JsonValues.toInt(node(name));
    }

    public String string(String name) {
        return node(name).asString();
    }

    public boolean bool(String name) {
        return node(name).asBoolean();
    }

    public Instant instant(String name) {
        return convertInstant(name, node(name));
    }

    public LocalDate date(String name) {
        return convertDate(name, node(name));
    }

    /** Elements of a LIST field; empty when Yahoo omitted it. */
    public List<JsonNode> list(String name) {
        JsonNode node = values.get(name);
        if (node == null || !node.isArray()) {
            return List.of();
        }
        var out = new ArrayList<JsonNode>();
        node.forEach(out::add);
        return List.copyOf(out);
    }

    // ---- optional accessors

    public Optional<BigDecimal> optDecimal(String name) {
        return opt(name, n -> convertDecimal(name, n));
    }

    public Optional<Long> optLong(String name) {
        return opt(name, JsonValues::toLong);
    }

    public Optional<Integer> optInt(String name) {
        return opt(name, JsonValues::toInt);
    }

    public Optional<String> optString(String name) {
        return opt(name, JsonNode::asString);
    }

    public Optional<Instant> optInstant(String name) {
        return opt(name, n -> convertInstant(name, n));
    }

    public Optional<LocalDate> optDate(String name) {
        return opt(name, n -> convertDate(name, n));
    }

    private <T> Optional<T> opt(String name, Function<JsonNode, T> convert) {
        JsonNode node = values.get(name);
        return node == null ? Optional.empty() : Optional.of(convert.apply(node));
    }

    // ---- unit conversion

    private BigDecimal convertDecimal(String name, JsonNode node) {
        BigDecimal value = JsonValues.toDecimal(node);
        return switch (unit(name)) {
            case PERCENT -> value.divide(HUNDRED, MathContext.DECIMAL64);
            case INVERSE -> BigDecimal.ONE.divide(value, MathContext.DECIMAL64);
            default -> value;
        };
    }

    private Instant convertInstant(String name, JsonNode node) {
        long n = node.longValue();
        return switch (unit(name)) {
            case EPOCH_MILLIS -> Instant.ofEpochMilli(n);
            case EPOCH_SECONDS, EPOCH_DATE, RAW -> Instant.ofEpochSecond(n);
            case ISO_DATE -> LocalDate.parse(node.asString()).atStartOfDay(ZoneOffset.UTC).toInstant();
            case PERCENT, INVERSE -> throw new IllegalStateException("Field '" + name + "' is a number, not a time");
        };
    }

    private LocalDate convertDate(String name, JsonNode node) {
        return switch (unit(name)) {
            case ISO_DATE -> LocalDate.parse(node.asString().strip());
            case EPOCH_DATE, EPOCH_SECONDS -> LocalDate.ofInstant(Instant.ofEpochSecond(node.longValue()), ZoneOffset.UTC);
            case EPOCH_MILLIS -> LocalDate.ofInstant(Instant.ofEpochMilli(node.longValue()), ZoneOffset.UTC);
            case RAW, PERCENT, INVERSE -> throw new IllegalStateException("Field '" + name + "' has no date unit");
        };
    }

    private Unit unit(String name) {
        return units.getOrDefault(name, Unit.RAW);
    }
}
