package com.daf360.rh.dto.lifecycle;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

import java.math.BigDecimal;

@Data
public class UpdateContractTypeConfigRequest {

    @Min(value = 0,   message = "La durée d'essai ne peut pas être négative.")
    @Max(value = 365, message = "La durée d'essai ne peut pas dépasser 365 jours.")
    private Integer trialPeriodDaysStandard;
    @Min(value = 0,   message = "La durée d'essai ne peut pas être négative.")
    @Max(value = 365, message = "La durée d'essai ne peut pas dépasser 365 jours.")
    private Integer trialPeriodDaysManager;
    private Boolean trialPeriodRenewable;
    @Min(value = 0,  message = "Le nombre de renouvellements ne peut pas être négatif.")
    @Max(value = 10, message = "Le nombre de renouvellements ne peut pas dépasser 10.")
    private Integer trialMaxRenewals;
    /** Action codes (ContractDecisionAction) offered at the end of the trial; null = no change. */
    private java.util.List<String> trialDecisions;
    /** Action codes offered at the planned end of the contract; null = no change. */
    private java.util.List<String> endDecisions;
    @Min(value = 0,   message = "Le délai d'alerte ne peut pas être négatif.")
    @Max(value = 365, message = "Le délai d'alerte ne peut pas dépasser 365 jours.")
    private Integer alertDaysBeforeExpiry;
    @Min(value = 0,   message = "Le délai d'alerte ne peut pas être négatif.")
    @Max(value = 365, message = "Le délai d'alerte ne peut pas dépasser 365 jours.")
    private Integer alertDaysBeforeTrialEnd;
    @jakarta.validation.constraints.DecimalMin(value = "0",   message = "Le taux d'indemnité ne peut pas être négatif.")
    @jakarta.validation.constraints.DecimalMax(value = "100", message = "Le taux d'indemnité ne peut pas dépasser 100 %.")
    private BigDecimal indemnityRatePct;
    private Boolean indemnityApplicable;
    @Min(value = 16, message = "L'âge maximum CIVP doit être d'au moins 16 ans.")
    @Max(value = 40, message = "L'âge maximum CIVP ne peut pas dépasser 40 ans.")
    private Integer civpMaxAge;
    @Min(value = 1,  message = "La durée maximale CIVP est d'au moins 1 mois.")
    @Max(value = 36, message = "La durée maximale CIVP ne peut pas dépasser 36 mois.")
    private Integer civpMaxDurationMonths;
    private Boolean civpAnetiRequired;
    @Min(value = 1,  message = "La durée maximale de stage est d'au moins 1 mois.")
    @Max(value = 24, message = "La durée maximale de stage ne peut pas dépasser 24 mois.")
    private Integer stageMaxDurationMonths;
    @Min(value = 0,  message = "Le seuil de gratification ne peut pas être négatif.")
    @Max(value = 24, message = "Le seuil de gratification ne peut pas dépasser 24 mois.")
    private Integer stageMinGratificationMonths;

    // ── CDD (V169) ───────────────────────────────────────────────────────────
    @Min(value = 0,  message = "Le nombre de renouvellements ne peut pas être négatif.")
    @Max(value = 10, message = "Le nombre de renouvellements ne peut pas dépasser 10.")
    private Integer cddMaxRenewals;
    @Min(value = 0, message = "Le nombre de jours par semaine ne peut pas être négatif.")
    @Max(value = 7, message = "Au plus 7 jours par semaine.")
    private Integer cddTrialDaysPerWeek;
    @Min(value = 1,  message = "La durée d'un CDD court est d'au moins 1 mois.")
    @Max(value = 36, message = "La durée d'un CDD court ne peut pas dépasser 36 mois.")
    private Integer cddTrialShortMonths;
    @Min(value = 0,   message = "Le plafond ne peut pas être négatif.")
    @Max(value = 365, message = "Le plafond ne peut pas dépasser 365 jours.")
    private Integer cddTrialCapShortDays;
    @Min(value = 0,   message = "Le plafond ne peut pas être négatif.")
    @Max(value = 365, message = "Le plafond ne peut pas dépasser 365 jours.")
    private Integer cddTrialCapLongDays;
}
