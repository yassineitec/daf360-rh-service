package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * [dbo].[interns] (V156) — le stagiaire : référentiel séparé des collaborateurs (pas de compte, pas de
 * dossier salarié, aucun lien paie). Un stagiaire a un ou plusieurs stages (RG1, {@link Internship}).
 * Le pays est fixé à la création (les départements sont par pays) ; archivé = lecture seule (RG5).
 */
@Entity
@Table(name = "interns")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class Intern {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    /** STG-{CC}-AAAA-NNN, attribué à la création (InternSequenceService). */
    @Column(name = "matricule", nullable = false, length = 30, columnDefinition = "nvarchar(30)")
    private String matricule;

    @Column(name = "last_name", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String lastName;

    @Column(name = "first_name", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String firstName;

    @Column(name = "phone", nullable = false, length = 30, columnDefinition = "nvarchar(30)")
    private String phone;

    @Column(name = "email", nullable = false, length = 255, columnDefinition = "nvarchar(255)")
    private String email;

    @Column(name = "id_number", length = 50, columnDefinition = "nvarchar(50)")
    private String idNumber;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    @Column(name = "address", length = 500, columnDefinition = "nvarchar(500)")
    private String address;

    /** Valeur de la liste SCHOOL, ou null quand l'établissement est saisi librement ({@link #schoolLabel}). */
    @Column(name = "school_value_id")
    private Long schoolValueId;

    @Column(name = "school_label", length = 255, columnDefinition = "nvarchar(255)")
    private String schoolLabel;

    @Column(name = "specialty", nullable = false, length = 255, columnDefinition = "nvarchar(255)")
    private String specialty;

    @Column(name = "study_level_value_id", nullable = false)
    private Long studyLevelValueId;

    /** « 2026-2027 ». */
    @Column(name = "academic_year", nullable = false, length = 9, columnDefinition = "nvarchar(9)")
    private String academicYear;

    @Builder.Default
    @Column(name = "archived", nullable = false)
    private Boolean archived = false;

    @Column(name = "archived_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime archivedAt;

    @Column(name = "archived_by")
    private Long archivedBy;

    /** Compte (dbo.Users) du profil collaborateur créé pour ce stagiaire (V161) ; null = pas de profil. */
    @Column(name = "user_id")
    private Long userId;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime updatedAt;

    @PrePersist
    void prePersist() { if (createdAt == null) createdAt = OffsetDateTime.now(); }

    /** « Prénom Nom ». */
    public String fullName() {
        return ((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName)).trim();
    }
}
