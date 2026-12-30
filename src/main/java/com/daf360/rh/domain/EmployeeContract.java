package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Maps [dbo].[employee_contracts] — one row per contract per employee.
 * Created in Part 1 DB migration (V32).
 *
 * Self-referential FKs (cddContratParent, avenantParent) are nullable — no bootstrap issue.
 * NEVER hard-delete rows — set is_active=false + dossier_locked=true for terminal states.
 */
@Entity
@Table(name = "employee_contracts")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmployeeContract {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "employee_profile_id", nullable = false)
    private EmployeeProfile employeeProfile;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    /**
     * Id (as text) of the CONTRACT_TYPE row of configurable_list_values — like
     * employee_profiles.contract_type. Not a code: the lifecycle rules follow the value's
     * nature, read through {@link com.daf360.rh.lists.ContractTypeRefs#natureOf}.
     */
    @Column(name = "contract_type_code", nullable = false, length = 30)
    private String contractTypeId;

    /** RECRUTEMENT | PERIODE_ESSAI | ACTIF | SUSPENDU | FIN_CONTRAT | … (from configurable_list_values) */
    @Column(name = "current_status_code", nullable = false, length = 50)
    private String currentStatusCode;

    @Column(name = "date_debut", nullable = false)
    private LocalDate dateDebut;

    @Column(name = "date_fin_prevue")
    private LocalDate dateFinPrevue;

    @Column(name = "date_fin_reelle")
    private LocalDate dateFinReelle;

    @Column(name = "date_fin_periode_essai")
    private LocalDate dateFinPeriodeEssai;

    @Column(name = "periode_essai_renouvelee", nullable = false)
    @Builder.Default
    private Boolean periodeEssaiRenouvelee = false;

    @Column(name = "date_fin_pe_renouvellement")
    private LocalDate dateFinPeRenouvellement;

    /**
     * Préavis in calendar days, FROZEN when the contract is created (V69) — the source of
     * truth for what this employee owes, and the only thing offboarding reads.
     *
     * Not recomputed on read: the grade default and the offer both move afterwards (an admin
     * retunes the grade; job_offers is mutated in place on renegotiation), and resolving
     * live would silently rewrite what someone is owed months after they signed. Same shape
     * as {@code dateFinPeriodeEssai}, computed once in doCreateContract.
     *
     * Null = unknown (a contract that predates V69). Never coerce to 0.
     */
    @Column(name = "notice_period_days")
    private Integer noticePeriodDays;

    /** GRADE_DEFAULT | NEGOTIATED | MANUAL — lets the UI explain the figure, not just show it. */
    @Column(name = "notice_period_source", length = 20)
    private String noticePeriodSource;

    @Column(name = "end_reason_code", length = 50)
    private String endReasonCode;

    @Column(name = "end_notes", length = 1000, columnDefinition = "nvarchar(1000)")
    private String endNotes;

    @Column(name = "reference_contrat", length = 100, columnDefinition = "nvarchar(100)")
    private String referenceContrat;

    // ── CIVP ─────────────────────────────────────────────────────────────────
    @Column(name = "civp_aneti_reference", length = 100, columnDefinition = "nvarchar(100)")
    private String civpAnetiReference;

    @Column(name = "civp_convention_date")
    private LocalDate civpConventionDate;

    // ── STAGE ────────────────────────────────────────────────────────────────
    @Column(name = "stage_ecole", length = 255, columnDefinition = "nvarchar(255)")
    private String stageEcole;

    /** Raw FK to Users.id — no User entity in rh-service */
    @Column(name = "stage_tuteur_id")
    private Long stageTuteurId;

    @Column(name = "stage_convention_signee", nullable = false)
    @Builder.Default
    private Boolean stageConventionSignee = false;

    // ── FREELANCE ────────────────────────────────────────────────────────────
    @Column(name = "freelance_tjm", precision = 18, scale = 3)
    private BigDecimal freelanceTjm;

    @Column(name = "freelance_devise", length = 10)
    @Builder.Default
    private String freelanceDevise = "EUR";

    @Column(name = "freelance_societe", length = 255, columnDefinition = "nvarchar(255)")
    private String freelanceSociete;

    // ── DETACHEMENT ───────────────────────────────────────────────────────────
    @Column(name = "detachement_entite_origine_id")
    private Long detachementEntiteOrigineId;

    @Column(name = "detachement_entite_accueil_id")
    private Long detachementEntiteAccueilId;

    @Column(name = "detachement_retour_prevu")
    private LocalDate detachementRetourPrevu;

    /**
     * The contract this détachement is attached to (V169). The spec keeps the original
     * contract (« maintien du contrat d'origine »): the détachement is a second, complementary
     * contract, and an « intégration définitive » closes this one.
     */
    @Column(name = "detachement_origine_contract_id")
    private Long detachementOrigineContractId;

    // ── CDD renewal ───────────────────────────────────────────────────────────
    @Column(name = "cdd_renouvellement_count", nullable = false)
    @Builder.Default
    private Integer cddRenouvellementCount = 0;

    /** Previous CDD this one renews — nullable self-referential FK */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cdd_contrat_parent_id")
    private EmployeeContract cddContratParent;

    /** Parent contract this is an avenant of — nullable self-referential FK */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "avenant_parent_id")
    private EmployeeContract avenantParent;

    /**
     * The CONTRACT_SIGNED document of this contract (V171). A CDI / CDD / CIVP does not start
     * without it: {@code EmployeeLifecycleService.awaitsSignature}.
     */
    @Column(name = "signed_document_id")
    private Long signedDocumentId;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "is_archived", nullable = false)
    @Builder.Default
    private Boolean isArchived = false;

    /** True for terminal states (INACTIF). Prevents further transitions. */
    @Column(name = "dossier_locked", nullable = false)
    @Builder.Default
    private Boolean dossierLocked = false;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false, updatable = false,
            columnDefinition = "datetimeoffset(6)")
    @Builder.Default
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime updatedAt;
}
