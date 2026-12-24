package com.daf360.rh.requests;

import com.daf360.rh.domain.Bank;
import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.BankRepository;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.daf360.rh.security.PinProtectedFields;
import com.daf360.rh.security.ProfileAccess;
import com.daf360.rh.service.AuditService;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The profile side of a request: checks the proposed values, writes the accepted ones and logs
 * them in the profile's « Historique ». Touches the listed fields only — unlike
 * EmployeeProfileService.updateProfile, where an absent relation (grade, department…) is cleared.
 */
@Component
@RequiredArgsConstructor
public class RequestFieldService {

    /** Second approver of a request: reads the bank data it decides on. */
    public static final String APPROVE_SENSITIVE = "RH_APPROVE_SENSITIVE_REQUESTS";

    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");
    private static final Pattern PHONE = Pattern.compile("\\+?[0-9][0-9 ().\\-/]{4,}");
    private static final String HIDDEN = "•••";
    /** audit_log values are a non-Unicode column: \\uXXXX keeps an Arabic address readable. */
    private static final ObjectMapper ASCII_JSON = new ObjectMapper()
            .configure(JsonGenerator.Feature.ESCAPE_NON_ASCII, true);

    private final EmployeeProfileRepository profileRepo;
    private final BankRepository            bankRepo;
    private final AuditService              auditService;
    private final ProfileAccess             profileAccess;

    /** A checked value: what is stored, and its id when it comes from a list. */
    public record Value(String text, String ref) {}

    /**
     * Checks the typed values against the fields the request may change. Blank values are left
     * out: a request changes data, it does not erase it.
     */
    public Map<RequestField, Value> check(EmployeeProfile profile, Collection<RequestField> allowed,
                                          Map<String, String> input) {
        Map<RequestField, Value> out = new LinkedHashMap<>();
        if (input == null) return out;
        input.forEach((code, raw) -> {
            RequestField f = RequestField.byCode(code)
                    .filter(x -> x != RequestField.PHOTO && allowed.contains(x))
                    .orElseThrow(() -> refused("Cette demande ne peut pas modifier « " + code + " »."));
            if (raw == null || raw.isBlank()) return;
            String v = raw.trim();
            if (v.length() > f.maxLength()) {
                throw refused("Valeur trop longue (" + f.maxLength() + " caractères maximum) : " + code);
            }
            switch (f) {
                case PERSONAL_EMAIL -> {
                    if (!EMAIL.matcher(v).matches()) throw refused("Adresse e-mail invalide : " + v);
                }
                case PERSONAL_PHONE, EMERGENCY_PHONE -> {
                    if (!PHONE.matcher(v).matches()) throw refused("Numéro de téléphone invalide : " + v);
                }
                default -> { }
            }
            out.put(f, f == RequestField.BANK
                    ? new Value(bank(v, profile).getLabelFr(), v)
                    : new Value(v, null));
        });
        return out;
    }

    /**
     * Writes the accepted values to the profile and logs before → after in its history, in the
     * caller's transaction. Returns the changes with the value the profile really had.
     */
    public List<FieldChange> apply(Long profileId, List<FieldChange> changes, String actorId, String reason) {
        EmployeeProfile profile = profileRepo.findById(profileId).orElseThrow(() ->
                new AppException(ErrorCode.EMPLOYEE_NOT_FOUND));
        List<FieldChange> done = new ArrayList<>();
        Map<String, Object> before = new LinkedHashMap<>();
        Map<String, Object> after  = new LinkedHashMap<>();
        for (FieldChange c : changes) {
            RequestField f = RequestField.byCode(c.field()).orElse(null);
            if (f == null || c.applied() == null) {
                done.add(c);
                continue;
            }
            String old = f.read(profile);
            if (f == RequestField.BANK) profile.setBank(bank(c.appliedRef(), profile));
            else f.write(profile, c.applied());
            if (!Objects.equals(old, c.applied())) {
                before.put(f.code(), old);
                after.put(f.code(), c.applied());
            }
            done.add(new FieldChange(c.field(), c.submittedBefore(), c.requested(), c.requestedRef(),
                    old, c.applied(), c.appliedRef()));
        }
        if (!after.isEmpty()) {
            profile.setUpdatedAt(OffsetDateTime.now());
            profileRepo.save(profile);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("reason", reason);
            entry.put("data", after);
            auditService.logInTransaction(actorId, "UPDATE_PROFILE", "EmployeeProfile", profileId,
                    json(before), json(entry));
        }
        return done;
    }

    /** An active bank of the employee's country — or the one the profile already has. */
    private Bank bank(String ref, EmployeeProfile profile) {
        Long id;
        try {
            id = Long.valueOf(ref);
        } catch (NumberFormatException e) {
            throw refused("Choisissez la banque dans la liste.");
        }
        return bankRepo.findById(id)
                .filter(b -> (Boolean.TRUE.equals(b.getIsActive()) && Objects.equals(b.getPaysId(), profile.getPaysId()))
                        || (profile.getBank() != null && id.equals(profile.getBank().getId())))
                .orElseThrow(() -> refused("Cette banque n'est pas disponible pour le pays du salarié."));
    }

    // ── Bank data: who reads it ──────────────────────────────────────────────

    public enum Visibility { CLEAR, PIN, HIDDEN }

    /**
     * Same rule as the profile: RH_VIEW_PROFILE_SENSITIVE reads bank data, the employee gets
     * their own masked numbers (document PIN). The second approver reads it too: they decide on it.
     */
    public Visibility visibility(EmployeeProfile profile, Authentication auth) {
        if (profileAccess.isPinProtected(profile, auth)) return Visibility.PIN;
        boolean approver = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> APPROVE_SENSITIVE.equals(a.getAuthority()));
        return approver || profileAccess.canReadSensitive(profile, auth) ? Visibility.CLEAR : Visibility.HIDDEN;
    }

    public static String mask(String field, String value, Visibility v) {
        boolean sensitive = RequestField.byCode(field).map(RequestField::sensitive).orElse(false);
        if (value == null || !sensitive || v == Visibility.CLEAR) return value;
        if (v == Visibility.HIDDEN) return HIDDEN;
        if (!PinProtectedFields.FIELDS.contains(field)) return value;
        return RequestField.IBAN.code().equals(field)
                ? PinProtectedFields.maskIban(value) : PinProtectedFields.maskTail(value);
    }

    private static String json(Object o) {
        try {
            return ASCII_JSON.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static AppException refused(String message) {
        return new AppException(ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }
}
