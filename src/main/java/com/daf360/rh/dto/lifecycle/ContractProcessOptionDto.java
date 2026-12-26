package com.daf360.rh.dto.lifecycle;

import lombok.Builder;
import lombok.Data;

/**
 * A process step RH can take now on a contract (ContractProcessAction): start it, sign the
 * convention / the contrat de prestation, start the détachement, return to the origin entity…
 * Shown as buttons on the contract card (profile › Contrats & cycle de vie).
 */
@Data
@Builder
public class ContractProcessOptionDto {
    /** ContractProcessAction code. */
    private String action;
    /** Status the contract enters. */
    private String targetStatus;
    /** A date is asked: the new end of mission, the CDI start in the host entity. */
    private boolean requiresDate;
    /** A reason is asked (résiliation, rupture de l'accord). */
    private boolean requiresComment;
    /** Intégration définitive: the employee's explicit agreement and the signed CDI avenant. */
    private boolean requiresConsent;
    /** The signed contract must be attached (multipart variant of the endpoint, V171). */
    private boolean requiresFile;
}
