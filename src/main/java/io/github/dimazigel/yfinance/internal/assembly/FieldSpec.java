package io.github.dimazigel.yfinance.internal.assembly;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One row of Appendix A: a model field, its kind, its wire paths in precedence order, its unit.
 * {@code zeroIsAbsent} marks a field whose {@code 0} is Yahoo's placeholder for "no value" rather
 * than a real value (a share count or a market cap): the {@link Resolver} treats a numeric zero at
 * any of its paths as absent there and tries the next path.
 */
public record FieldSpec(String name, Kind kind, Optional<String> cluster, List<WirePath> paths, Unit unit, boolean zeroIsAbsent) {

    public FieldSpec {
        Objects.requireNonNull(name, "name");
        paths = List.copyOf(paths);
        if (paths.isEmpty()) {
            throw new IllegalArgumentException("Field " + name + " needs at least one wire path");
        }
    }

    /** This spec with {@code zeroIsAbsent} set: a {@code 0} at any of its paths counts as absent there. */
    public FieldSpec zeroAsAbsent() {
        return new FieldSpec(name, kind, cluster, paths, unit, true);
    }

    public static FieldSpec required(String name, Unit unit, String... paths) {
        return new FieldSpec(name, Kind.REQUIRED, Optional.empty(), parse(paths), unit, false);
    }

    public static FieldSpec optional(String name, Unit unit, String... paths) {
        return new FieldSpec(name, Kind.OPTIONAL, Optional.empty(), parse(paths), unit, false);
    }

    /** An optional field that is only present when every member of {@code cluster} is. */
    public static FieldSpec clustered(String cluster, String name, Unit unit, String... paths) {
        return new FieldSpec(name, Kind.OPTIONAL, Optional.of(cluster), parse(paths), unit, false);
    }

    /**
     * A required field that also belongs to a named group, for documentation symmetry with the
     * appendix ({@code C:name(R)}). Required clusters are never checked with {@link
     * Resolved#clusterPresent}: every member is REQUIRED, so an absent member already shows up in
     * {@link Resolved#missingRequired()} and the record is not built at all.
     */
    public static FieldSpec requiredCluster(String cluster, String name, Unit unit, String... paths) {
        return new FieldSpec(name, Kind.REQUIRED, Optional.of(cluster), parse(paths), unit, false);
    }

    public static FieldSpec list(String name, String... paths) {
        return new FieldSpec(name, Kind.LIST, Optional.empty(), parse(paths), Unit.RAW, false);
    }

    private static List<WirePath> parse(String[] paths) {
        return Arrays.stream(paths).map(WirePath::parse).toList();
    }
}
