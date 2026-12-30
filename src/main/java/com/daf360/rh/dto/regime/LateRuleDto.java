package com.daf360.rh.dto.regime;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.util.List;

/**
 * How a working-time regime names late arrivals over a period.
 *
 * @param applyAlsoTo on save only: other regimes of the same country that get the same dates and
 *                    levels. Their rule starting the same day is replaced. Never sent back.
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record LateRuleDto(Long id, Long regimeId, LocalDate effectiveFrom, LocalDate effectiveTo,
                          List<LateLevelDto> levels,
                          @JsonInclude(JsonInclude.Include.NON_NULL) List<Long> applyAlsoTo) {

    /** A level runs from {@code fromMinutes} up to the minute before the next level. */
    public record LateLevelDto(Integer fromMinutes, String labelFr, String labelEn,
                               String color, Boolean countsAsLate) {}
}
