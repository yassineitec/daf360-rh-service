package com.daf360.rh.dto.lifecycle;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;

@Data
@Builder
public class ContractTypeConfigDto {

    private Long id;
    private Long paysId;
    /** The nature (« catégorie légale »): CDI, CDD… */
    private String contractTypeCode;
    /** V170: the contract type (CONTRACT_TYPE list value) these rules belong to; null = a nature row. */
    private Long contractTypeValueId;
    /** True when the type has no row of its own yet and shows what it follows (its nature's). */
    private boolean inherited;
    private Integer trialPeriodDaysStandard;
    private Integer trialPeriodDaysManager;
    private Boolean trialPeriodRenewable;
    private Integer trialMaxRenewals;
    /** Effective decisions (the nature's defaults when the row says nothing) — action codes. */
    private java.util.List<String> trialDecisions;
    private java.util.List<String> endDecisions;
    private Integer alertDaysBeforeExpiry;
    private Integer alertDaysBeforeTrialEnd;
    private BigDecimal indemnityRatePct;
    private Boolean indemnityApplicable;
    private Integer civpMaxAge;
    private Integer civpMaxDurationMonths;
    private Boolean civpAnetiRequired;
    private Integer stageMaxDurationMonths;
    private Integer stageMinGratificationMonths;
    private Integer cddMaxRenewals;
    private Integer cddTrialDaysPerWeek;
    private Integer cddTrialShortMonths;
    private Integer cddTrialCapShortDays;
    private Integer cddTrialCapLongDays;
}
