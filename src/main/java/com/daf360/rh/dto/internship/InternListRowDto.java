package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;

/** Une ligne par stagiaire, avec son stage le plus récent (design décision 11). */
public record InternListRowDto(Long internId, String matricule, String lastName, String firstName, Long paysId,
        String paysName, String schoolName, boolean archived, int internshipCount,
        Long internshipId, String reference, Long typeId, String typeLabel, Long departmentId, String departmentLabel,
        Long supervisorUserId, String supervisorName, LocalDate startDate, LocalDate endDate,
        LocalDate actualEndDate, InternshipStatus status) {}
