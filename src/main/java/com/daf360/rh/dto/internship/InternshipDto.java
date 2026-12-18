package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.domain.enums.InternshipStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/** Un stage du dossier ; {@code timeZone} = fuseau du pays du stagiaire (ex. « Africa/Tunis ») pour afficher les réunions. */
public record InternshipDto(Long id, Long internId, String reference, Long typeId, String typeLabel, String subject,
        Long departmentId, String departmentLabel, Long supervisorUserId, String supervisorName,
        LocalDate startDate, LocalDate endDate, LocalDate actualEndDate, LocalDate effectiveEndDate,
        BigDecimal stipendAmount, String stipendCurrency, String comment,
        InternshipStatus status, InternshipManualStatus manualStatus, String manualStatusReason,
        String manualStatusByName, OffsetDateTime manualStatusAt,
        boolean closed, String closedByName, OffsetDateTime closedAt,
        String hrAppraisal, String hrAppraisalByName, OffsetDateTime hrAppraisalAt,
        String supervisorAppraisal, String supervisorAppraisalByName, OffsetDateTime supervisorAppraisalAt,
        String createdByName, OffsetDateTime createdAt, String timeZone) {}
