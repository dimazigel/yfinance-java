package io.github.dimazigel.yfinance.internal.api;

import feign.Headers;
import feign.RequestLine;
import io.github.dimazigel.yfinance.internal.dto.calendar.CalendarRequest;
import tools.jackson.databind.JsonNode;

/**
 * Feign binding for Yahoo's calendars. The answer is a table, {@code columns[]} and {@code rows[][]} under
 * {@code finance.result[0].documents[0]}, whose shape the request decides, so it stays a {@code JsonNode}.
 */
public interface CalendarApi {

    @RequestLine("POST /v1/finance/visualization?lang=en-US&region=US")
    @Headers("Content-Type: application/json")
    JsonNode events(CalendarRequest body);
}
