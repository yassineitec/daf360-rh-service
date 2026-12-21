package com.daf360.rh.dto.internship;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Dossier stagiaire complet. {@code schoolName} = libellé à afficher (valeur de liste sinon saisie libre) ;
 * {@code paysCurrency} = devise de la gratification ; {@code internships} : le plus récent d'abord ; {@code userId} /
 * {@code employeeProfileId} = compte et fiche collaborateur créés par « Créer son profil » (V161), null sans profil.
 */
public record InternDossierDto(Long id, String matricule, Long paysId, String paysName, String paysCurrency,
        String lastName, String firstName, String phone, String email, String idNumber, LocalDate birthDate,
        String address, Long schoolValueId, String schoolLabel, String schoolName, String specialty,
        Long studyLevelId, String studyLevelLabel, String academicYear,
        boolean archived, OffsetDateTime archivedAt, String archivedByName,
        String createdByName, OffsetDateTime createdAt, String updatedByName, OffsetDateTime updatedAt,
        List<InternshipDto> internships, List<InternDocumentDto> documents, List<InternHistoryEntryDto> history,
        Long userId, Long employeeProfileId) {}
