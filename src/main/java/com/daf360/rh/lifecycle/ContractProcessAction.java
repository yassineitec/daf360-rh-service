package com.daf360.rh.lifecycle;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * The process steps of a contract that are not deadline decisions (« Décider » covers the end
 * of the trial and the end of the contract). Aligned on the spec « Cycle de vie fonctionnel
 * d'un employé » (2026-11-30). Shown as buttons on the contract card; carried out by
 * {@link ContractProcessService}.
 *
 * <pre>
 *  CDI / CDD / CIVP  SIGN_CONTRACT      attaches the signed contract ahead of the start date
 *                                       (stays in Recrutement, then starts on that date)
 *                    START_CONTRACT     Recrutement → Période d'essai (or Actif without trial);
 *                                       the signed contract is required
 *                    CANCEL_CONTRACT    Recrutement → Annulé: never signed, never started
 *  STAGE             SIGN_CONVENTION    Candidature → Convention signée
 *                    START_STAGE        Convention signée → Stage actif
 *  FREELANCE         SIGN_PRESTATION    Sourcing → Contrat de prestation
 *                    START_MISSION      Contrat de prestation → Mission active
 *                    TERMINATE_MISSION  → Résiliation (non-conformité, rupture anticipée)
 *                    NEW_MISSION        Fin de mission → Mission active (nouveau BC)
 *  DETACHEMENT       SIGN_DETACHMENT_AGREEMENT  (rows created before V169) → Accord
 *                    START_DETACHMENT   Accord → Détachement actif (accueil entité B)
 *                    RETURN_TO_ORIGIN   → Retour entité A
 *                    INTEGRATE          → Intégration définitive (CDI entité B)
 *                    BREAK_AGREEMENT    → Rupture de l'accord
 * </pre>
 * Starts also happen by themselves on the contract's start date (ContractStartJob), once the
 * signature is recorded: a CDI / CDD / CIVP without its signed contract waits (V171). The
 * signatures are RH's to record.
 */
public enum ContractProcessAction {

    /** Same status before and after: only the signed contract is recorded. */
    SIGN_CONTRACT("RECRUTEMENT", false, false, false),
    START_CONTRACT(null, false, false, false),
    /** The hire never signed: the contract is closed without having run. */
    CANCEL_CONTRACT("ANNULE", false, true, false),
    SIGN_CONVENTION("CONVENTION_SIGNEE", false, false, false),
    START_STAGE("STAGE_ACTIF", false, false, false),
    SIGN_PRESTATION("CONTRAT_PRESTATION", false, false, false),
    START_MISSION("MISSION_ACTIVE", false, false, false),
    TERMINATE_MISSION("RESILIATION", false, true, false),
    NEW_MISSION("MISSION_ACTIVE", true, false, false),
    SIGN_DETACHMENT_AGREEMENT("ACCORD_DETACHEMENT", false, false, false),
    START_DETACHMENT("DETACHEMENT_ACTIF", false, false, false),
    RETURN_TO_ORIGIN("RETOUR_ENTITE_A", false, false, false),
    INTEGRATE("INTEGRATION_DEFINITIVE", true, false, true),
    BREAK_AGREEMENT("RUPTURE_ACCORD", false, true, false);

    /** Fixed target; null = depends on the contract (START_CONTRACT: trial or not). */
    private final String  target;
    private final boolean requiresDate;
    private final boolean requiresComment;
    private final boolean requiresConsent;

    ContractProcessAction(String target, boolean requiresDate, boolean requiresComment, boolean requiresConsent) {
        this.target = target;
        this.requiresDate = requiresDate;
        this.requiresComment = requiresComment;
        this.requiresConsent = requiresConsent;
    }

    public boolean requiresDate()    { return requiresDate; }
    public boolean requiresComment() { return requiresComment; }
    public boolean requiresConsent() { return requiresConsent; }

    /** The status entered; {@code startTarget} is the contract's own start target (START_CONTRACT). */
    public String targetStatus(String startTarget) {
        return target != null ? target : startTarget;
    }

    /**
     * What the process allows on a contract of this nature in this status. SIGN_CONTRACT and
     * CANCEL_CONTRACT are narrowed further by {@code EmployeeLifecycleService.availableActions}.
     */
    public static List<ContractProcessAction> available(String nature, String status) {
        if (nature == null || status == null) return List.of();
        return switch (nature) {
            case "CDI", "CDD", "CIVP" -> "RECRUTEMENT".equals(status) ? List.of(SIGN_CONTRACT, START_CONTRACT, CANCEL_CONTRACT) : List.of();
            case "STAGE" -> switch (status) {
                case "RECRUTEMENT"       -> List.of(SIGN_CONVENTION);
                case "CONVENTION_SIGNEE" -> List.of(START_STAGE);
                default                  -> List.of();
            };
            case "FREELANCE" -> switch (status) {
                case "SOURCING_PRESTATAIRE" -> List.of(SIGN_PRESTATION);
                case "CONTRAT_PRESTATION"   -> List.of(START_MISSION, TERMINATE_MISSION);
                case "MISSION_ACTIVE"       -> List.of(TERMINATE_MISSION);
                case "FIN_MISSION"          -> List.of(NEW_MISSION);
                default                     -> List.of();
            };
            case "DETACHEMENT" -> switch (status) {
                case "RECRUTEMENT", "ACTIF" -> List.of(SIGN_DETACHMENT_AGREEMENT);
                case "ACCORD_DETACHEMENT"   -> List.of(START_DETACHMENT, BREAK_AGREEMENT);
                case "DETACHEMENT_ACTIF"    -> List.of(RETURN_TO_ORIGIN, INTEGRATE, BREAK_AGREEMENT);
                default                     -> List.of();
            };
            default -> List.of();
        };
    }

    public static Optional<ContractProcessAction> parse(String s) {
        if (s == null || s.isBlank()) return Optional.empty();
        String code = s.trim().toUpperCase();
        return Arrays.stream(values()).filter(a -> a.name().equals(code)).findFirst();
    }
}
