package io.github.dimazigel.yfinance.internal.dto.calendar;

import java.util.List;
import java.util.Map;

/**
 * The body of {@code POST /v1/finance/visualization}: one page of one calendar.
 *
 * @param query an {@code {operator, operands}} tree. Yahoo refuses an {@code AND} inside an
 *     {@code AND}, and ignores a condition on a field it does not know
 */
public record CalendarRequest(
        String sortType,
        String entityIdType,
        String sortField,
        List<String> includeFields,
        int size,
        int offset,
        Map<String, Object> query) {}
