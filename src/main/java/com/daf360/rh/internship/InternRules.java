package com.daf360.rh.internship;

import com.daf360.rh.domain.HrDepartment;
import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.dto.internship.InternIdentityRequest;
import com.daf360.rh.dto.internship.InternshipRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.history.HistorySupport;
import com.daf360.rh.lists.ConfigurableListType;
import com.daf360.rh.lists.ConfigurableListTypeRepository;
import com.daf360.rh.lists.ConfigurableListValue;
import com.daf360.rh.lists.ConfigurableListValueRepository;
import com.daf360.rh.repository.HrDepartmentRepository;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Contrôles de saisie du dossier (§4.2) et application aux entités. Les messages sont ceux affichés
 * tels quels par les écrans (ProblemDetail.detail). Les valeurs de liste et le département déjà
 * portés par la ligne restent acceptés même désactivés (on ne bloque pas une correction).
 */
@Component
@RequiredArgsConstructor
public class InternRules {

    static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");
    static final Pattern ACADEMIC_YEAR = Pattern.compile("^(\\d{4})-(\\d{4})$");
    public static final int MAX_TEXT = 4000;
    public static final int MAX_REASON = 900;

    private final ConfigurableListTypeRepository listTypeRepo;
    private final ConfigurableListValueRepository listValueRepo;
    private final HrDepartmentRepository departmentRepo;
    private final JdbcTemplate jdbc;
    private final TenantService tenantService;
    private final InternshipCurrency currency;
    private final InternshipClock clock;

    /** Blocs A + B. Le pays n'est pas modifié ici (fixé à la création). */
    public List<String> applyIdentity(Intern target, InternIdentityRequest r) {
        if (r == null) throw invalid("Informations personnelles et académiques obligatoires");
        List<String> changes = new ArrayList<>();
        set(changes, "Nom", target.getLastName(), required(r.lastName(), "Nom", 100), target::setLastName);
        set(changes, "Prénom", target.getFirstName(), required(r.firstName(), "Prénom", 100), target::setFirstName);
        set(changes, "Téléphone", target.getPhone(), required(r.phone(), "Téléphone", 30), target::setPhone);
        String email = required(r.email(), "Email", 255);
        if (!EMAIL.matcher(email).matches()) throw invalid("Email invalide");
        set(changes, "Email", target.getEmail(), email, target::setEmail);
        set(changes, "CIN / Passeport", target.getIdNumber(), optional(r.idNumber(), "CIN / Passeport", 50), target::setIdNumber);
        if (r.birthDate() != null && !r.birthDate().isBefore(clock.today(target.getPaysId()))) {
            throw invalid("Date de naissance invalide");
        }
        set(changes, "Date de naissance", target.getBirthDate(), r.birthDate(), target::setBirthDate);
        set(changes, "Adresse", target.getAddress(), optional(r.address(), "Adresse", 500), target::setAddress);
        // Établissement : une valeur de la liste SCHOOL, sinon une saisie libre.
        if (r.schoolValueId() != null) {
            listValue("SCHOOL", r.schoolValueId(), target.getSchoolValueId(), "Établissement");
            if (!Objects.equals(target.getSchoolValueId(), r.schoolValueId())) {
                changes.add("Établissement : " + (target.getSchoolValueId() != null ? "#" + target.getSchoolValueId()
                        : display(target.getSchoolLabel())) + " → #" + r.schoolValueId());
                target.setSchoolValueId(r.schoolValueId());
            }
            target.setSchoolLabel(null);
        } else {
            String label = optional(r.schoolLabel(), "Établissement", 255);
            if (label == null) throw invalid("Établissement obligatoire");
            if (!Objects.equals(target.getSchoolLabel(), label)) {
                changes.add("Établissement : " + (target.getSchoolValueId() != null ? "#" + target.getSchoolValueId()
                        : display(target.getSchoolLabel())) + " → " + label);
                target.setSchoolLabel(label);
            }
            target.setSchoolValueId(null);
        }
        set(changes, "Spécialité", target.getSpecialty(), required(r.specialty(), "Spécialité", 255), target::setSpecialty);
        if (r.studyLevelId() == null) throw invalid("Niveau d'études obligatoire");
        listValue("STUDY_LEVEL", r.studyLevelId(), target.getStudyLevelValueId(), "Niveau d'études");
        setRef(changes, "Niveau d'études", target.getStudyLevelValueId(), r.studyLevelId(), target::setStudyLevelValueId);
        set(changes, "Année universitaire", target.getAcademicYear(), academicYear(r.academicYear()), target::setAcademicYear);
        return changes;
    }

    /** Bloc C, pour un stagiaire du pays {@code paysId}. Renvoie les changements lisibles (stage existant). */
    public List<String> applyInternship(Internship target, InternshipRequest r, Long paysId) {
        if (r == null) throw invalid("Informations du stage obligatoires");
        List<String> changes = new ArrayList<>();
        if (r.typeId() == null) throw invalid("Type de stage obligatoire");
        listValue("INTERNSHIP_TYPE", r.typeId(), target.getTypeValueId(), "Type de stage");
        setRef(changes, "Type de stage", target.getTypeValueId(), r.typeId(), target::setTypeValueId);
        set(changes, "Sujet", target.getSubject(), required(r.subject(), "Sujet du stage", 500), target::setSubject);
        if (r.departmentId() == null) throw invalid("Département obligatoire");   // RG3
        if (!Objects.equals(r.departmentId(), target.getDepartmentId())) {
            HrDepartment d = departmentRepo.findById(r.departmentId())
                    .filter(x -> Objects.equals(x.getPaysId(), paysId) && Boolean.TRUE.equals(x.getIsActive()))
                    .orElseThrow(() -> invalid("Département inconnu pour ce pays"));
            setRef(changes, "Département", target.getDepartmentId(), d.getId(), target::setDepartmentId);
        }
        if (r.supervisorUserId() == null) throw invalid("Encadrant obligatoire");     // RG4
        if (!Objects.equals(r.supervisorUserId(), target.getSupervisorUserId())) {
            assertActiveEmployee(r.supervisorUserId(), paysId);
            setRef(changes, "Encadrant", target.getSupervisorUserId(), r.supervisorUserId(), target::setSupervisorUserId);
        }
        if (r.startDate() == null || r.endDate() == null) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "La période du stage est obligatoire");
        }
        if (!r.endDate().isAfter(r.startDate())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "La date de fin doit être postérieure à la date de début");
        }
        if (target.getActualEndDate() != null && target.getActualEndDate().isBefore(r.startDate())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD,
                    "La date effective de fin saisie est antérieure au nouveau début : effacez-la d'abord");
        }
        set(changes, "Date de début", target.getStartDate(), r.startDate(), target::setStartDate);
        set(changes, "Date de fin prévue", target.getEndDate(), r.endDate(), target::setEndDate);
        BigDecimal amount = r.stipendAmount();
        if (amount != null && amount.signum() < 0) throw invalid("La gratification ne peut pas être négative");
        String cur = null;
        if (amount != null) {
            cur = currency.of(paysId);
            if (cur == null) {
                throw new AppException(ErrorCode.INTERNSHIP_CURRENCY_MISSING,
                        "Devise du pays non paramétrée : renseignez le paramètre DEVISE (Administration › Paramètres) avant de saisir une gratification");
            }
            amount = amount.setScale(3, RoundingMode.HALF_UP);
            if (amount.precision() - amount.scale() > 15) throw invalid("Gratification trop élevée");
        }
        BigDecimal before = target.getStipendAmount() == null ? null : target.getStipendAmount().setScale(3, RoundingMode.HALF_UP);
        set(changes, "Gratification", before, amount, target::setStipendAmount);
        target.setStipendAmount(amount);
        target.setStipendCurrency(cur);
        set(changes, "Commentaire", target.getComment(), optional(r.comment(), "Commentaire", 2000), target::setComment);
        return target.getId() == null ? List.of() : changes;
    }

    /** Texte d'appréciation : null si vide, 4000 caractères maximum. */
    public static String appraisal(String text) {
        String t = text == null || text.isBlank() ? null : text.trim();
        if (t != null && t.length() > MAX_TEXT) throw invalid("Appréciation trop longue (" + MAX_TEXT + " caractères maximum)");
        return t;
    }

    /** Motif d'un statut manuel : obligatoire, 900 caractères maximum (tient dans la note d'historique). */
    public static String reason(String text) {
        if (text == null || text.isBlank()) throw invalid("Motif obligatoire");
        String t = text.trim();
        if (t.length() > MAX_REASON) throw invalid("Motif trop long (" + MAX_REASON + " caractères maximum)");
        return t;
    }

    /**
     * Collaborateur actif DU PAYS DU STAGIAIRE (départements et encadrement sont par pays) et dans le
     * périmètre de l'appelant — même socle que MissionService.eligibleEmployees.
     */
    void assertActiveEmployee(Long userId, Long paysId) {
        Integer n = paysId == null ? Integer.valueOf(0) : jdbc.queryForObject(
                "SELECT COUNT(*) FROM Users u WHERE u.id = ? AND u.isActive = 1 AND u.is_employee = 1 AND u.pays_id = ?"
                + HistorySupport.paysFilter(tenantService.getPaysScope(), "u.pays_id"), Integer.class, userId, paysId);
        if (n == null || n == 0) {
            throw new AppException(ErrorCode.INTERN_SUPERVISOR_INVALID,
                    "L'encadrant doit être un collaborateur actif du pays du stagiaire");
        }
    }

    private void listValue(String typeCode, Long valueId, Long current, String label) {
        Long typeId = listTypeRepo.findByCode(typeCode).map(ConfigurableListType::getId)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR, "Liste " + typeCode + " absente (V156 non appliquée)"));
        ConfigurableListValue v = listValueRepo.findById(valueId)
                .filter(x -> typeId.equals(x.getListTypeId()))
                .orElseThrow(() -> invalid(label + " inconnu"));
        if (!Boolean.TRUE.equals(v.getIsActive()) && !Objects.equals(valueId, current)) throw invalid(label + " désactivé");
    }

    static String academicYear(String value) {
        String v = value == null ? "" : value.trim();
        Matcher m = ACADEMIC_YEAR.matcher(v);
        if (!m.matches() || Integer.parseInt(m.group(2)) != Integer.parseInt(m.group(1)) + 1) {
            throw invalid("Année universitaire au format AAAA-AAAA (ex. 2026-2027)");
        }
        return v;
    }

    private static String required(String v, String label, int max) {
        String t = optional(v, label, max);
        if (t == null) throw invalid(label + " obligatoire");
        return t;
    }

    private static String optional(String v, String label, int max) {
        if (v == null || v.isBlank()) return null;
        String t = v.trim();
        if (t.length() > max) throw invalid(label + " : " + max + " caractères maximum");
        return t;
    }

    private static <T> void set(List<String> changes, String label, T before, T after, Consumer<T> setter) {
        if (Objects.equals(before, after)) return;
        changes.add(label + " : " + display(before) + " → " + display(after));
        setter.accept(after);
    }

    /** Identifiant référencé (encadrant, département, valeur de liste) : « #id », nommé ensuite par le service. */
    private static void setRef(List<String> changes, String label, Long before, Long after, Consumer<Long> setter) {
        if (Objects.equals(before, after)) return;
        changes.add(label + " : " + (before == null ? "—" : "#" + before) + " → " + (after == null ? "—" : "#" + after));
        setter.accept(after);
    }

    private static String display(Object v) { return v == null ? "—" : String.valueOf(v); }

    static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_INVALID, message); }
}
