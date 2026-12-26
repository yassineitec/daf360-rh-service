package com.daf360.rh.dto.lifecycle;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDate;
import java.time.OffsetDateTime;

@Data
@Builder
public class ContractListDto {

    private Long id;
    private Long employeeProfileId;
    /** Lifecycle nature (CDI, CDD, CIVP, STAGE, FREELANCE, DETACHEMENT) — what the rules key on. */
    private String contractTypeCode;
    /** configurable_list_values.id of the CONTRACT_TYPE value — what employee_contracts stores. */
    private Long contractTypeId;
    /** The CONTRACT_TYPE value's label (« contrat », « CDI — Durée indéterminée »…). */
    private String contractTypeLabel;
    private String currentStatusCode;
    private LocalDate dateDebut;
    private LocalDate dateFinPrevue;
    private LocalDate dateFinPeriodeEssai;
    /** Trial renewed (decision RENEW_TRIAL) — the trial then ends on dateFinPeRenouvellement. */
    private Boolean periodeEssaiRenouvelee;
    private LocalDate dateFinPeRenouvellement;
    /** Times the trial was renewed. */
    private Long trialRenewalCount;
    /** The contract's resolved « Décider » rules (type, else nature — ContractRules). */
    private Boolean trialRenewable;
    private Integer trialMaxRenewals;
    /**
     * When no préavis was frozen on the contract: the employee's grade default, as a hint.
     * Null when the contract has its own figure or the grade has none.
     */
    private Integer defaultNoticeDays;
    private LocalDate dateFinReelle;
    /** Préavis frozen on this contract (V69); null before it existed. */
    private Integer noticePeriodDays;
    /** GRADE_DEFAULT | NEGOTIATED | MANUAL */
    private String noticePeriodSource;
    private Boolean isActive;
    private Boolean dossierLocked;
    private String referenceContrat;
    private OffsetDateTime createdAt;

    // ── Process (2026-11-30, spec « Cycle de vie ») ──────────────────────────
    private Long paysId;
    /** The process steps RH can take now on this contract (start, sign, return…). */
    private java.util.List<ContractProcessOptionDto> processActions;
    /** CDI / CDD / CIVP not started yet and without its signed contract: nothing starts it (V171). */
    private boolean awaitingSignature;
    /** CDD: renewals done / allowed (country setting, spec default 1). */
    private Integer cddRenouvellementCount;
    private Integer cddMaxRenewals;
    /** Détachement: origin and host entities (pays ids), and the contract it is attached to. */
    private Long detachementEntiteOrigineId;
    private Long detachementEntiteAccueilId;
    private Long detachementOrigineContractId;
    private String endReasonCode;
}
