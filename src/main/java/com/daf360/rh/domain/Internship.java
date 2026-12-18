package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.InternshipManualStatus;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * [dbo].[internships] (V156) — un stage d'un stagiaire (RG1 : plusieurs par stagiaire).
 * Le statut n'est PAS stocké : il est calculé (InternshipStatusCalculator) à partir du statut
 * manuel, de la clôture et des dates.
 */
@Entity
@Table(name = "internships")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class Internship {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "intern_id", nullable = false)
    private Long internId;

    /** ST-{CC}-AAAA-NNN, attribué à la création (InternSequenceService). */
    @Column(name = "reference", nullable = false, length = 30, columnDefinition = "nvarchar(30)")
    private String reference;

    @Column(name = "type_value_id", nullable = false)
    private Long typeValueId;

    @Column(name = "subject", nullable = false, length = 500, columnDefinition = "nvarchar(500)")
    private String subject;

    @Column(name = "department_id", nullable = false)
    private Long departmentId;

    @Column(name = "supervisor_user_id", nullable = false)
    private Long supervisorUserId;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    /** Date de fin prévue. */
    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    /** Date de fin effective (§4.5) — remplace la date prévue quand elle est saisie. */
    @Column(name = "actual_end_date")
    private LocalDate actualEndDate;

    @Column(name = "stipend_amount", precision = 18, scale = 3)
    private BigDecimal stipendAmount;

    @Column(name = "stipend_currency", length = 3, columnDefinition = "nvarchar(3)")
    private String stipendCurrency;

    @Column(name = "comment", length = 2000, columnDefinition = "nvarchar(2000)")
    private String comment;

    @Enumerated(EnumType.STRING)
    @Column(name = "manual_status", length = 30, columnDefinition = "nvarchar(30)")
    private InternshipManualStatus manualStatus;

    @Column(name = "manual_status_reason", length = 1000, columnDefinition = "nvarchar(1000)")
    private String manualStatusReason;

    @Column(name = "manual_status_by")
    private Long manualStatusBy;

    @Column(name = "manual_status_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime manualStatusAt;

    @Builder.Default
    @Column(name = "closed", nullable = false)
    private Boolean closed = false;

    @Column(name = "closed_by")
    private Long closedBy;

    @Column(name = "closed_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime closedAt;

    @Column(name = "hr_appraisal", length = 4000, columnDefinition = "nvarchar(4000)")
    private String hrAppraisal;

    @Column(name = "hr_appraisal_by")
    private Long hrAppraisalBy;

    @Column(name = "hr_appraisal_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime hrAppraisalAt;

    @Column(name = "supervisor_appraisal", length = 4000, columnDefinition = "nvarchar(4000)")
    private String supervisorAppraisal;

    @Column(name = "supervisor_appraisal_by")
    private Long supervisorAppraisalBy;

    @Column(name = "supervisor_appraisal_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime supervisorAppraisalAt;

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

    /** Date de fin qui compte pour le statut et les indicateurs (§4.5) : effective si saisie, sinon prévue. */
    public LocalDate effectiveEndDate() { return actualEndDate != null ? actualEndDate : endDate; }

    /**
     * Fin qui compte pour le chevauchement (décision 7) : date effective si saisie ; sinon, pour un stage
     * clôturé, le jour de la clôture (un stage terminé plus tôt ne bloque pas le reste de sa période
     * prévue) ; sinon la fin prévue. Même règle que InternshipRepository.findOverlapping.
     */
    public LocalDate blockingEndDate() {
        if (actualEndDate != null) return actualEndDate;
        if (Boolean.TRUE.equals(closed) && closedAt != null) return closedAt.toLocalDate();
        return endDate;
    }
}
