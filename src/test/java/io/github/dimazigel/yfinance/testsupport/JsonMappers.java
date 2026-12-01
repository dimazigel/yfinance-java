package io.github.dimazigel.yfinance.testsupport;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The two consumer mappers the JSON guarantee is tested on (design D17): Jackson 3's defaults, and the same
 * with {@code FAIL_ON_UNKNOWN_PROPERTIES} enabled. One place, so every JSON test runs on identical mappers.
 */
public final class JsonMappers {

    /** {@code JsonMapper.builder().build()}: what a consumer gets without configuring anything. */
    public static final JsonMapper DEFAULT = JsonMapper.builder().build();

    /** {@link #DEFAULT} with {@code FAIL_ON_UNKNOWN_PROPERTIES}: a written property the reader ignores fails. */
    public static final JsonMapper STRICT =
            JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private JsonMappers() {}
}
