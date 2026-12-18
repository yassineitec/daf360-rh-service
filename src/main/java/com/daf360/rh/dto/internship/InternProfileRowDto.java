package com.daf360.rh.dto.internship;

import java.time.LocalDate;

/** Un stagiaire au stage En cours, pour la page « Profils des employés » (badge Stagiaire, clic → dossier). */
public record InternProfileRowDto(Long internId, String matricule, String firstName, String lastName, Long paysId,
        String paysLabel, String departmentLabel, String supervisorName, Long internshipId, String reference,
        LocalDate startDate, LocalDate endDate, LocalDate effectiveEndDate) {}
