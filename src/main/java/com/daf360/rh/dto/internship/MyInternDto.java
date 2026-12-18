package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Ce que voit l'encadrant (§2) : jamais l'appréciation RH, ni les coordonnées, ni l'historique. V1.1 :
 * {@code pendingFeedbackCount} = réunions terminées sans retour (+1 si le questionnaire de clôture manque) — badge du shell.
 */
public record MyInternDto(Long internshipId, String reference, Long internId, String internName, String matricule,
        String schoolName, String specialty, String studyLevelLabel, String typeLabel, String subject,
        String departmentLabel, LocalDate startDate, LocalDate endDate, LocalDate actualEndDate,
        InternshipStatus status, String supervisorAppraisal, OffsetDateTime supervisorAppraisalAt,
        boolean archived, boolean appraisalEditable, int pendingFeedbackCount) {}
