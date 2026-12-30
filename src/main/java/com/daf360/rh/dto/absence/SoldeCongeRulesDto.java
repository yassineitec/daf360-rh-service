package com.daf360.rh.dto.absence;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * « Solde congé » of one entity (V166) — what an employee acquires EACH MONTH.
 * A null value means « not configured » for that entity.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SoldeCongeRulesDto {

    private Long paysId;
    private String frenchLabel;
    private String englishLabel;
    private String isoCode;
    /** Active people the rules apply to. */
    /** Long, pas long : absent du corps d'un PUT, et Jackson 3 refuse null dans un primitif (400 MALFORMED_REQUEST). */
    private Long employees;

    /** Paid-leave days acquired per month (e.g. 2.5). */
    private BigDecimal congeJoursParMois;
    /** Sick-leave days acquired per month. */
    private BigDecimal maladieJoursParMois;
    /** Télétravail days acquired per month (V168, replaces the autorisation minutes of V166). */
    private BigDecimal teletravailJoursParMois;
}
