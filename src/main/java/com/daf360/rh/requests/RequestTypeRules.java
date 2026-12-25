package com.daf360.rh.requests;

import com.daf360.rh.domain.RequestTypeCatalog;
import com.daf360.rh.domain.enums.RequestAction;
import com.daf360.rh.domain.enums.RequestCategory;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads and checks the settings of a request type: what accepting does, on which profile fields,
 * with how many approvals. A type with no setting (created before V167) gets the default of its
 * code / category — the same defaults V167 writes: keep them in step.
 */
public final class RequestTypeRules {

    public static final String PHOTO_TYPE = "CHANGEMENT_PHOTO";

    private RequestTypeRules() {}

    public static RequestAction actionOf(RequestTypeCatalog t) {
        if (t.getAcceptanceAction() != null) return t.getAcceptanceAction();
        if (!defaultFields(t).isEmpty()) return RequestAction.UPDATE_PROFILE;
        return t.getCategory() == RequestCategory.DOCUMENT ? RequestAction.PROVIDE_DOCUMENT : RequestAction.REPLY;
    }

    /** The profile fields the type changes; empty unless its action is UPDATE_PROFILE. */
    public static List<RequestField> fieldsOf(RequestTypeCatalog t) {
        if (actionOf(t) != RequestAction.UPDATE_PROFILE) return List.of();
        if (t.getTargetFields() == null || t.getTargetFields().isBlank()) return defaultFields(t);
        return Arrays.stream(t.getTargetFields().split(","))
                .map(String::trim)
                .flatMap(c -> RequestField.byCode(c).stream())
                .distinct().toList();
    }

    /** Two approvals: the type says so, or it changes bank data. */
    public static boolean needsSecondApproval(RequestTypeCatalog t) {
        return "L2".equals(t.getApprovalLevel()) || fieldsOf(t).stream().anyMatch(RequestField::sensitive);
    }

    private static List<RequestField> defaultFields(RequestTypeCatalog t) {
        List<RequestField> byCode = switch (t.getTypeCode() == null ? "" : t.getTypeCode()) {
            case "CHANGEMENT_ADRESSE"   -> List.of(RequestField.PERSONAL_ADDRESS);
            case "CHANGEMENT_EMAIL"     -> List.of(RequestField.PERSONAL_EMAIL);
            case "CHANGEMENT_TELEPHONE" -> List.of(RequestField.PERSONAL_PHONE);
            case "CHANGEMENT_URGENCE"   -> List.of(RequestField.EMERGENCY_NAME,
                    RequestField.EMERGENCY_RELATION, RequestField.EMERGENCY_PHONE);
            case PHOTO_TYPE             -> List.of(RequestField.PHOTO);
            default                     -> List.of();
        };
        if (!byCode.isEmpty()) return byCode;
        return t.getCategory() == RequestCategory.BANK_DETAILS
                ? List.of(RequestField.BANK, RequestField.IBAN, RequestField.RIB, RequestField.BANK_ACCOUNT)
                : List.of();
    }

    /**
     * Writes the settings on the type and refuses a combination that could not work.
     * {@code action} / {@code fields} null = keep what the type has (or its default).
     */
    public static void configure(RequestTypeCatalog t, RequestAction action, Collection<String> fields) {
        RequestAction target = action != null ? action : actionOf(t);
        List<RequestField> chosen = target != RequestAction.UPDATE_PROFILE ? List.of()
                : fields != null ? parse(fields)
                : t.getAcceptanceAction() == target || t.getAcceptanceAction() == null ? fieldsOf(t) : defaultFields(t);

        if (target == RequestAction.UPDATE_PROFILE) {
            if (chosen.isEmpty()) {
                throw refused("Choisissez au moins une information du dossier à mettre à jour.");
            }
            if (chosen.contains(RequestField.PHOTO) && (chosen.size() > 1 || !PHOTO_TYPE.equals(t.getTypeCode()))) {
                throw refused("La photo se change uniquement par le type « " + PHOTO_TYPE + " », sans autre information.");
            }
            if (chosen.stream().anyMatch(RequestField::sensitive) && !"L2".equals(t.getApprovalLevel())) {
                throw refused("Les coordonnées bancaires demandent deux validations (niveau L2).");
            }
        }
        t.setAcceptanceAction(target);
        t.setTargetFields(chosen.isEmpty() ? null
                : chosen.stream().map(RequestField::code).collect(Collectors.joining(",")));
    }

    private static List<RequestField> parse(Collection<String> codes) {
        Set<RequestField> out = new LinkedHashSet<>();
        for (String c : codes) {
            out.add(RequestField.byCode(c == null ? "" : c.trim()).orElseThrow(() ->
                    refused("Information du dossier non modifiable par une demande : " + c)));
        }
        return new ArrayList<>(out);
    }

    private static AppException refused(String message) {
        return new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }
}
