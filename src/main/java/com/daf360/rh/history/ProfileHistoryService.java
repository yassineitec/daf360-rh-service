package com.daf360.rh.history;

import com.daf360.rh.domain.EmployeeProfile;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.export.XlsxExport;
import com.daf360.rh.lists.ContractTypeRefs;
import com.daf360.rh.repository.EmployeeProfileRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * « Historique » tab of an employee profile: every change to the profile itself — creation,
 * field edits (before / after, with the reason typed by the editor), name, photo, onboarding
 * completed, lifecycle moves — read from {@code audit_log}.
 *
 * <p>Three generations of UPDATE_PROFILE rows coexist and are all read:
 * <ul>
 *   <li>a full JSON of the entity on both sides (oldest rows) — diffed here, relations
 *       reduced to their label;</li>
 *   <li>{@code {}} on both sides (the entity stopped serialising) — the reason survives,
 *       the fields are lost;</li>
 *   <li>only the changed fields, already as labels (current writer, EmployeeProfileService
 *       #historySnapshot).</li>
 * </ul>
 *
 * <p>Confidential fields (bank, identity numbers, salaries) are shown as changed but masked
 * for a caller without the profile's sensitive authorities — same rule as the profile itself.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProfileHistoryService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MASK = "•••";

    /** Same set as EmployeeProfileService.SENSITIVE_PERMISSIONS, plus the platform admin. */
    private static final Set<String> SENSITIVE_PERMISSIONS = Set.of(
            "HR_UPDATE_PROFILE", "HR_CREATE_PROFILE", "HR_ARCHIVE_PROFILE", "HR_ADMIN_ROLES", "VIEW_CANDIDATES");

    private static final Set<String> SENSITIVE_FIELDS = Set.of(
            "bank", "iban", "bankAccountNumber", "rib", "nationalId", "passportNumber",
            "socialSecurityNumber", "taxId", "cnssNumber", "cnssAffiliationDate",
            "salaireNetCandidat", "salaireNetRh");

    /** Not shown: ids, bookkeeping, and what has its own tab (photo, contracts, documents). */
    private static final Set<String> TECHNICAL_FIELDS = Set.of(
            "id", "userId", "paysId", "createdAt", "updatedAt", "deleted", "deletedAt", "photoUrl",
            "candidateId", "currentContractId", "lifecycleStatusCode", "onboardingCompleted",
            "onboardingCompletedAt", "regimeTemplateId", "isOnProbation", "version", "lifecycleStatus");

    /** Field → section of the profile form, for the « Domaine » column and filter. */
    private static final Map<String, String> SECTION = new HashMap<>();
    static {
        for (String f : List.of("hireDate", "contractType", "contractEndDate", "probationEndDate",
                "payrollMatricule", "department", "grade", "discipline", "nogLevel", "regimeStartDate",
                "regimeEndDate", "regimeReason", "salaireNetCandidat", "salaireNetRh")) SECTION.put(f, "EMPLOI");
        for (String f : List.of("fullName", "dateOfBirth", "gender", "nationality", "maritalStatus",
                "numberOfChildren", "nationalId", "passportNumber", "socialSecurityNumber", "taxId",
                "cnssNumber", "cnssAffiliationDate")) SECTION.put(f, "IDENTITE");
        for (String f : List.of("personalEmail", "phone", "personalPhone", "personalAddress",
                "emergencyContactName", "emergencyContactRelation", "emergencyContactPhone")) SECTION.put(f, "CONTACT");
        for (String f : List.of("bank", "iban", "bankAccountNumber", "rib")) SECTION.put(f, "BANCAIRE");
    }

    private static final String SQL = """
            SELECT id, action,
                   COALESCE(CAST(user_id   AS NVARCHAR(50)),  CAST(userId   AS NVARCHAR(50)))  AS actor,
                   COALESCE(CAST(old_value AS NVARCHAR(MAX)), CAST(oldValue AS NVARCHAR(MAX))) AS old_v,
                   COALESCE(CAST(new_value AS NVARCHAR(MAX)), CAST(newValue AS NVARCHAR(MAX))) AS new_v,
                   timestamp
              FROM audit_log
             WHERE COALESCE(CAST(entity_type AS NVARCHAR(100)), CAST(entityType AS NVARCHAR(100)))
                       IN ('EmployeeProfile', 'EMPLOYEE_PROFILE')
               AND COALESCE(CAST(entity_id AS NVARCHAR(100)), CAST(entityId AS NVARCHAR(100))) = ?
             ORDER BY timestamp DESC, id DESC
            """;

    private final JdbcTemplate              jdbc;
    private final HistorySupport            support;
    private final EmployeeProfileRepository profileRepository;
    private final ContractTypeRefs          contractTypeRefs;

    public record Change(String field, String before, String after) {}

    public record Entry(String id, String category, String eventType, OffsetDateTime performedAt,
                        Long userId, String userName, String reference, String comment,
                        List<Change> changes) {}

    private record Raw(long id, String action, String actor, String oldV, String newV, OffsetDateTime at) {}

    public List<Entry> getHistory(Long profileId, Authentication auth) {
        EmployeeProfile profile = profileRepository.findById(profileId).orElseThrow(() ->
                new AppException(ErrorCode.EMPLOYEE_NOT_FOUND, "Profil introuvable: id=" + profileId));
        // The employee reading their own Activité (shell « Mon profil ») sees their own values,
        // exactly as the profile itself shows them.
        boolean owner = auth != null && auth.getPrincipal() != null && profile.getUserId() != null
                && profile.getUserId().toString().equals(auth.getPrincipal().toString());
        boolean privileged = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> SENSITIVE_PERMISSIONS.contains(a.getAuthority()));
        // The employee's own bank / social numbers stay behind the document PIN (2026-12-11):
        // in Activité they show as changed, masked like for any other reader.
        boolean sensitive = owner || privileged;
        boolean pinMasked = owner && !privileged;

        List<Raw> raws = jdbc.query(SQL, (rs, i) -> new Raw(
                rs.getLong("id"), rs.getString("action"), rs.getString("actor"),
                rs.getString("old_v"), rs.getString("new_v"),
                rs.getObject("timestamp", OffsetDateTime.class)), String.valueOf(profileId));

        List<Entry> out = new ArrayList<>();
        for (Raw r : raws) out.add(toEntry(r, profile));

        // A profile created before CREATE_PROFILE was logged still has its creation date.
        if (raws.stream().noneMatch(r -> "CREATE_PROFILE".equals(r.action())) && profile.getCreatedAt() != null) {
            out.add(new Entry("C-" + profileId, "CYCLE", "CREATE_PROFILE", profile.getCreatedAt(),
                    null, null, null, null, List.of()));
        }

        Set<Long> userIds = out.stream().map(Entry::userId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = userIds.isEmpty() ? Map.of() : support.userNames(userIds);

        return out.stream()
                .map(e -> new Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(),
                        !sensitive ? masked(e.changes())
                                : pinMasked ? masked(e.changes(), com.daf360.rh.security.PinProtectedFields.FIELDS)
                                : e.changes()))
                .sorted(Comparator.comparing(Entry::performedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private Entry toEntry(Raw r, EmployeeProfile profile) {
        String action = r.action() == null ? "" : r.action();
        String id = "A-" + r.id();
        Long user = parseUser(r.actor());
        List<Change> changes = new ArrayList<>();
        String comment = null;
        String category;

        switch (action) {
            case "UPDATE_PROFILE" -> {
                Map<String, Object> before = parse(r.oldV());
                Map<String, Object> after = parse(r.newV());
                if (after.containsKey("data") || after.containsKey("reason")) {
                    comment = text(after.get("reason"));
                    Object data = after.get("data");
                    after = data instanceof Map<?, ?> d ? castMap(d) : Map.of();
                }
                changes = diff(readable(before, profile), readable(after, profile));
                Set<String> sections = changes.stream().map(c -> SECTION.getOrDefault(c.field(), "PROFIL"))
                        .collect(Collectors.toCollection(LinkedHashSet::new));
                category = sections.size() == 1 ? sections.iterator().next() : "PROFIL";
            }
            case "UPDATE_FULL_NAME" -> {
                String[] parts = splitPipe(r.newV());
                changes.add(new Change("fullName", blankToNull(r.oldV()), parts[0]));
                comment = parts[1];
                category = "IDENTITE";
            }
            case "UPLOAD_PHOTO" -> category = "PROFIL";
            case "CREATE_PROFILE", "COMPLETE_ONBOARDING_PROFILE" -> category = "CYCLE";
            default -> {
                if (action.startsWith("LIFECYCLE_")) {
                    String[] parts = splitPipe(r.newV());
                    changes.add(new Change("lifecycleStatus", blankToNull(r.oldV()), parts[0]));
                    comment = parts[1];
                    category = "CYCLE";
                } else {
                    Map<String, Object> before = parse(r.oldV());
                    Map<String, Object> after = parse(r.newV());
                    if (!before.isEmpty() || !after.isEmpty()) {
                        changes = diff(readable(before, profile), readable(after, profile));
                    } else if (r.newV() != null && !r.newV().isBlank()) {
                        comment = r.newV();
                    }
                    category = "PROFIL";
                }
            }
        }
        return new Entry(id, category, action, r.at(), user, null, null, comment, changes);
    }

    // ── Values ──────────────────────────────────────────────────────────────

    /** JSON of the profile (any generation) → field code → readable text, technical keys out. */
    private Map<String, String> readable(Map<String, Object> raw, EmployeeProfile profile) {
        Map<String, String> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (TECHNICAL_FIELDS.contains(k)) return;
            if ("contractTypeId".equals(k)) {
                String stored = text(v);
                out.put("contractType", stored == null ? null : contractTypeRefs.find(stored, profile.getPaysId())
                        .map(c -> c.getLabelFr() != null ? c.getLabelFr() : c.getValueCode()).orElse(stored));
                return;
            }
            out.put(k, text(v));
        });
        return out;
    }

    private static List<Change> diff(Map<String, String> before, Map<String, String> after) {
        Set<String> keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        List<Change> out = new ArrayList<>();
        for (String k : keys) {
            String b = blankToNull(before.get(k));
            String a = blankToNull(after.get(k));
            if (!Objects.equals(b, a)) out.add(new Change(k, b, a));
        }
        return out;
    }

    private static List<Change> masked(List<Change> changes) {
        return masked(changes, SENSITIVE_FIELDS);
    }

    private static List<Change> masked(List<Change> changes, Set<String> fields) {
        return changes.stream()
                .map(c -> fields.contains(c.field())
                        ? new Change(c.field(), c.before() == null ? null : MASK, c.after() == null ? null : MASK)
                        : c)
                .toList();
    }

    /** A relation serialised as an object → its label; numbers and booleans as text. */
    private static String text(Object v) {
        if (v == null) return null;
        if (v instanceof Map<?, ?> m) {
            for (String key : List.of("labelFr", "label", "name", "valueCode", "code")) {
                Object x = m.get(key);
                if (x != null && !String.valueOf(x).isBlank()) return String.valueOf(x);
            }
            return null;
        }
        if (v instanceof List<?> l) return String.valueOf(l.size());
        return String.valueOf(v);
    }

    private static Map<String, Object> parse(String json) {
        if (json == null || !json.trim().startsWith("{")) return Map.of();
        try {
            return JSON.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    /** « valeur | commentaire » (UPDATE_FULL_NAME, LIFECYCLE_*) → [valeur, commentaire]. */
    private static String[] splitPipe(String v) {
        if (v == null) return new String[]{null, null};
        int i = v.indexOf(" | ");
        if (i < 0) return new String[]{blankToNull(v.trim()), null};
        return new String[]{blankToNull(v.substring(0, i).trim()), blankToNull(v.substring(i + 3).trim())};
    }

    private static Long parseUser(String actor) {
        if (actor == null) return null;
        try {
            long id = Long.parseLong(actor.trim());
            return id == 0 ? null : id;
        } catch (NumberFormatException e) {
            return null;   // "SYSTEM"
        }
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() || "null".equals(v) ? null : v;
    }

    // ── Excel export ────────────────────────────────────────────────────────

    /** One line as the tab shows it — labels already translated by the screen. */
    public record ExportRow(String id, String date, String category, String event,
                            String user, String details) {}

    /**
     * The tab's rows, in screen order (search, filters and sort applied). The server keeps only
     * the rows that really belong to THIS profile's history — an unknown id is dropped — so the
     * file cannot carry lines the caller could not read.
     */
    public ResponseEntity<byte[]> export(Long profileId, List<ExportRow> rows, String lang, Authentication auth) {
        List<ExportRow> requested = rows == null ? List.of() : rows;
        if (requested.size() > XlsxExport.MAX_ROWS) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Trop de lignes à exporter (" + requested.size() + ").");
        }
        Set<String> known = getHistory(profileId, auth).stream().map(Entry::id).collect(Collectors.toSet());
        boolean en = "en".equalsIgnoreCase(lang);
        List<List<Object>> sheet = requested.stream()
                .filter(r -> r != null && r.id() != null && known.contains(r.id()))
                .map(r -> Arrays.<Object>asList(cell(r.date()), cell(r.category()), cell(r.event()),
                        cell(r.user()), cell(r.details())))
                .toList();
        return XlsxExport.response(
                (en ? "History_profile_" : "Historique_profil_") + profileId + ".xlsx",
                en ? "History" : "Historique",
                en ? List.of("Date", "Area", "Event", "By", "Details")
                   : List.of("Date", "Domaine", "Événement", "Par", "Détail"),
                sheet);
    }

    private static String cell(String v) {
        if (v == null || v.isBlank()) return "—";
        return v.length() > 32_000 ? v.substring(0, 32_000) : v;
    }
}
