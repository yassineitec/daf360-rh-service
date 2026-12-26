package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Maps [dbo].[contract_type_config] — per-pays configuration for each contract type.
 * Created in Part 1 DB migration (V32). Seeded for pays_id=179 (Tunisie).
 */
@Entity
@Table(name = "contract_type_config")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContractTypeConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    /** CDI | CDD | CIVP | STAGE | FREELANCE | DETACHEMENT — the nature (« catégorie légale »). */
    @Column(name = "contract_type_code", nullable = false, length = 30)
    private String contractTypeCode;

    /**
     * V170: the CONTRACT_TYPE list value this row configures — each contract type has its own
     * rules per entity, edited in Listes configurables › Type de contrat. NULL = the nature's
     * row, kept only as the fallback of a type that has no row yet.
     */
    @Column(name = "contract_type_value_id")
    private Long contractTypeValueId;

    @Column(name = "trial_period_days_standard")
    private Integer trialPeriodDaysStandard;

    @Column(name = "trial_period_days_manager")
    private Integer trialPeriodDaysManager;

    @Column(name = "trial_period_renewable", nullable = false)
    @Builder.Default
    private Boolean trialPeriodRenewable = false;

    /** How many times the trial may be renewed (decision RENEW_TRIAL), when renewable. */
    @Column(name = "trial_max_renewals", nullable = false)
    @Builder.Default
    private Integer trialMaxRenewals = 1;

    /**
     * Decisions offered at the end of the trial — CSV of {@code ContractDecisionAction}
     * (« CONFIRM_TRIAL,RENEW_TRIAL,BREAK_TRIAL »). NULL = the nature's defaults; empty = none.
     */
    @Column(name = "trial_decisions", length = 500)
    private String trialDecisions;

    /** Decisions offered at the planned end of the contract — same format as trialDecisions. */
    @Column(name = "end_decisions", length = 500)
    private String endDecisions;

    // No préavis here. It was briefly modelled as (pays × contract type) — wrong premise:
    // the préavis is negotiated per employee, defaults per GRADE (see Grade.noticePeriodDays)
    // and is frozen on the contract (EmployeeContract.noticePeriodDays). Two people in the
    // same country on the same CDI can owe different préavis, which this key cannot express.

    // ── CDD (V169) — « 1 renouvellement maximum en règle générale », « période d'essai :
    //    1 jour par semaine de contrat, maximum 2 semaines pour les contrats ≤ 6 mois ».
    //    Per country, like every legal parameter of the spec.

    /** How many times a CDD may be renewed. Spec default: 1. */
    @Column(name = "cdd_max_renewals", nullable = false)
    @Builder.Default
    private Integer cddMaxRenewals = 1;

    /** CDD trial: this many days per (full) week of contract. */
    @Column(name = "cdd_trial_days_per_week", nullable = false)
    @Builder.Default
    private Integer cddTrialDaysPerWeek = 1;

    /** A CDD of at most this many months uses {@link #cddTrialCapShortDays}. */
    @Column(name = "cdd_trial_short_months", nullable = false)
    @Builder.Default
    private Integer cddTrialShortMonths = 6;

    /** Trial cap of a short CDD — spec: 2 weeks. */
    @Column(name = "cdd_trial_cap_short_days", nullable = false)
    @Builder.Default
    private Integer cddTrialCapShortDays = 14;

    /** Trial cap of a longer CDD. */
    @Column(name = "cdd_trial_cap_long_days", nullable = false)
    @Builder.Default
    private Integer cddTrialCapLongDays = 30;

    @Column(name = "alert_days_before_expiry", nullable = false)
    @Builder.Default
    private Integer alertDaysBeforeExpiry = 30;

    /** Lead time of the TRIAL_PERIOD_END alert (V118). Same semantics as the expiry one. */
    @Column(name = "alert_days_before_trial_end", nullable = false)
    @Builder.Default
    private Integer alertDaysBeforeTrialEnd = 15;

    @Column(name = "indemnity_rate_pct", precision = 6, scale = 4)
    private BigDecimal indemnityRatePct;

    @Column(name = "indemnity_applicable", nullable = false)
    @Builder.Default
    private Boolean indemnityApplicable = false;

    @Column(name = "civp_max_age")
    private Integer civpMaxAge;

    @Column(name = "civp_max_duration_months")
    private Integer civpMaxDurationMonths;

    @Column(name = "civp_aneti_required", nullable = false)
    @Builder.Default
    private Boolean civpAnetiRequired = false;

    @Column(name = "stage_max_duration_months")
    private Integer stageMaxDurationMonths;

    @Column(name = "stage_min_gratification_months")
    private Integer stageMinGratificationMonths;

    @Column(name = "created_at", nullable = false, updatable = false,
            columnDefinition = "datetimeoffset(6)")
    @Builder.Default
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime updatedAt;

    @Column(name = "updated_by")
    private Long updatedBy;
}
