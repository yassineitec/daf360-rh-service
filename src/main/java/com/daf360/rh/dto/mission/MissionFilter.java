package com.daf360.rh.dto.mission;

import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;

import java.time.LocalDate;
import java.util.List;

/**
 * Filters of « Gestion des missions » / « Historique » / calendar. Every field is optional.
 * {@code from}/{@code to} keep the missions that OVERLAP the window.
 */
public record MissionFilter(
        List<Long> paysId,
        Long employeeId,
        MissionScope scope,
        LocalDate from,
        LocalDate to,
        List<MissionStatus> status
) {}
