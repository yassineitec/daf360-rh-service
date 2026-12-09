package com.daf360.rh.history;

import com.daf360.rh.domain.Autorisation;
import com.daf360.rh.domain.LeaveModificationRequest;
import com.daf360.rh.domain.LeaveRequest;
import com.daf360.rh.domain.Teletravail;
import com.daf360.rh.domain.enums.DemandeEtat;
import com.daf360.rh.domain.enums.ModificationState;
import com.daf360.rh.domain.enums.ModificationType;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.AutorisationRepository;
import com.daf360.rh.repository.LeaveModificationRequestRepository;
import com.daf360.rh.repository.LeaveRequestRepository;
import com.daf360.rh.repository.TeletravailRepository;
import com.daf360.rh.security.TenantService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The chronology of ONE request — congé, autorisation or télétravail — shown in its detail:
 * filed (or recorded by HR), edited, approved / refused, withdrawn, archived, and for a congé
 * its change and cancellation proposals with both decisions.
 *
 * <p>Read from the steps RequestHistoryRecorder writes in {@code audit_log}. Requests older
 * than that recorder have none, so their main steps are rebuilt from the request's own
 * columns (created by / at, decided by / on, archive motive) — marked by an id prefixed
 * {@code R-} — whenever the log has no step of that kind.
 *
 * <p>Who may read it: the employee, either approver, whoever filed or decided it, and the
 * roles that see every request (régularisation, global view, removal, HR stage of a change).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RequestHistoryService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Set<String> WIDE_AUTHORITIES = Set.of(
            "SETTLE_LEAVES", "GET_GLOBAL_LEAVES", "DELETE_LEAVE", "RESPOND_MODIFICATION_HR");

    private static final String SQL = """
            SELECT id, action,
                   COALESCE(CAST(user_id   AS NVARCHAR(50)),  CAST(userId   AS NVARCHAR(50)))  AS actor,
                   COALESCE(CAST(old_value AS NVARCHAR(MAX)), CAST(oldValue AS NVARCHAR(MAX))) AS old_v,
                   COALESCE(CAST(new_value AS NVARCHAR(MAX)), CAST(newValue AS NVARCHAR(MAX))) AS new_v,
                   timestamp
              FROM audit_log
             WHERE COALESCE(CAST(entity_type AS NVARCHAR(100)), CAST(entityType AS NVARCHAR(100))) = ?
               AND COALESCE(CAST(entity_id AS NVARCHAR(100)), CAST(entityId AS NVARCHAR(100))) = ?
             ORDER BY timestamp, id
            """;

    private final JdbcTemplate                       jdbc;
    private final HistorySupport                     support;
    private final TenantService                      tenantService;
    private final LeaveRequestRepository             leaves;
    private final AutorisationRepository             autorisations;
    private final TeletravailRepository              teletravails;
    private final LeaveModificationRequestRepository modifications;
    private final com.daf360.rh.service.LeaveApproverService approvers;

    public record Change(String field, String before, String after) {}

    public record Entry(String id, String category, String eventType, OffsetDateTime performedAt,
                        Long userId, String userName, String reference, String comment,
                        List<Change> changes) {}

    /** The fields every circuit shares, so one reader serves the three. */
    private record Subject(Long id, Long collaborateurId, Long responsableId, Long adjointId,
                           Long createdBy, Long decidedBy, DemandeEtat etat, LocalDate dateValidation,
                           String motifRefus, String motifAnnulation,
                           OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    // ── The three entry points ──────────────────────────────────────────────

    public List<Entry> leave(Long id, Authentication auth) {
        LeaveRequest r = leaves.findById(id).orElseThrow(() -> new AppException(ErrorCode.ABSENCE_NOT_FOUND));
        Subject s = new Subject(r.getId(), r.getCollaborateurId(), r.getResponsableId(), r.getResponsableAdjointId(),
                r.getCreatedBy(), r.getDecidedBy(), r.getEtatDemande(), r.getDateValidation(),
                r.getMotifRefus(), r.getMotifAnnulation(), r.getCreatedAt(), r.getUpdatedAt());
        assertMayRead(s, auth);
        List<Entry> out = read(RequestHistoryRecorder.LEAVE, s);
        if (out.stream().noneMatch(e -> e.eventType().startsWith("CHANGE_") || e.eventType().startsWith("CANCEL_"))) {
            out.addAll(legacyProposals(r.getId()));
        }
        return finish(out);
    }

    public List<Entry> autorisation(Long id, Authentication auth) {
        Autorisation a = autorisations.findById(id).orElseThrow(() -> new AppException(ErrorCode.AUTORISATION_NOT_FOUND));
        Subject s = new Subject(a.getId(), a.getCollaborateurId(), a.getResponsableId(), a.getResponsableAdjointId(),
                a.getCreatedBy(), a.getDecidedBy(), a.getEtatDemande(), a.getDateValidation(),
                a.getMotifRefus(), a.getMotifAnnulation(), a.getCreatedAt(), a.getUpdatedAt());
        assertMayRead(s, auth);
        return finish(read(RequestHistoryRecorder.AUTORISATION, s));
    }

    public List<Entry> teletravail(Long id, Authentication auth) {
        Teletravail t = teletravails.findById(id).orElseThrow(() -> new AppException(ErrorCode.TELETRAVAIL_NOT_FOUND));
        Subject s = new Subject(t.getId(), t.getCollaborateurId(), t.getResponsableId(), t.getResponsableAdjointId(),
                t.getCreatedBy(), t.getDecidedBy(), t.getEtatDemande(), t.getDateValidation(),
                t.getMotifRefus(), t.getMotifAnnulation(), t.getCreatedAt(), t.getUpdatedAt());
        assertMayReadTeletravail(s, t.getPaysId(), auth);
        return finish(read(RequestHistoryRecorder.TELETRAVAIL, s));
    }

    // ── Access ──────────────────────────────────────────────────────────────

    private void assertMayRead(Subject s, Authentication auth) {
        if (auth == null) throw new AppException(ErrorCode.FORBIDDEN);
        if (tenantService.isAdmin()) return;
        if (auth.getAuthorities().stream().anyMatch(a -> WIDE_AUTHORITIES.contains(a.getAuthority()))) return;
        Long me = parseUser(auth.getName());
        if (me != null && (me.equals(s.collaborateurId()) || me.equals(s.responsableId())
                || me.equals(s.adjointId()) || me.equals(s.createdBy()) || me.equals(s.decidedBy()))) {
            return;
        }
        throw new AppException(ErrorCode.FORBIDDEN, "Vous n'avez pas accès à l'historique de cette demande.");
    }

    /**
     * Télétravail only (permissions review RH-045 / RH-046) — the congé and autorisation
     * circuits keep {@link #assertMayRead}. Same readers, plus the HIERARCHY manager: a
     * GET_EMPLOYEES_LEAVES holder reads the history of a subordinate's request, the one he
     * sees in « Mon équipe » (same rule as GET /api/hr/teletravail/team).
     * The wide codes read only inside the caller's entities (RH-046, country scope by id), and
     * the isAdmin() shortcut is gone: access comes from the codes.
     */
    private void assertMayReadTeletravail(Subject s, Long paysId, Authentication auth) {
        if (auth == null) throw new AppException(ErrorCode.FORBIDDEN);
        if (auth.getAuthorities().stream().anyMatch(a -> WIDE_AUTHORITIES.contains(a.getAuthority()))
                && inPaysScope(paysId)) {
            return;
        }
        Long me = parseUser(auth.getName());
        if (me != null && (me.equals(s.collaborateurId()) || me.equals(s.responsableId())
                || me.equals(s.adjointId()) || me.equals(s.createdBy()) || me.equals(s.decidedBy()))) {
            return;
        }
        if (me != null && hasAuthority(auth, "GET_EMPLOYEES_LEAVES")
                && approvers.subordinateUserIds(me).contains(s.collaborateurId())) {
            return;
        }
        throw new AppException(ErrorCode.FORBIDDEN, "Vous n'avez pas accès à l'historique de cette demande.");
    }

    private boolean inPaysScope(Long paysId) {
        var scope = tenantService.getPaysScope();
        return scope.unfiltered() || (paysId != null && scope.paysIds().contains(paysId));
    }

    private static boolean hasAuthority(Authentication auth, String code) {
        return auth.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    // ── Steps from the log, then rebuilt from the request when missing ──────

    private List<Entry> read(String kind, Subject s) {
        List<Entry> out = new ArrayList<>(jdbc.query(SQL, (rs, i) -> toEntry(
                rs.getLong("id"), rs.getString("action"), rs.getString("actor"),
                rs.getString("old_v"), rs.getString("new_v"),
                rs.getObject("timestamp", OffsetDateTime.class)), kind, String.valueOf(s.id())));

        Set<String> logged = out.stream().map(Entry::eventType).collect(Collectors.toSet());

        boolean settled = s.createdBy() != null && !s.createdBy().equals(s.collaborateurId());
        if (!logged.contains("SUBMIT") && !logged.contains("SETTLE") && s.createdAt() != null) {
            out.add(new Entry("R-C" + s.id(), null, settled ? "SETTLE" : "SUBMIT", s.createdAt(),
                    s.createdBy() != null ? s.createdBy() : s.collaborateurId(), null, null, null, List.of()));
        }
        boolean decided = s.etat() == DemandeEtat.VALIDE || s.etat() == DemandeEtat.REFUSE;
        if (decided && !logged.contains("APPROVE") && !logged.contains("REJECT")
                && !(settled && s.etat() == DemandeEtat.VALIDE && s.decidedBy() != null && s.decidedBy().equals(s.createdBy()))) {
            OffsetDateTime at = s.dateValidation() != null
                    ? s.dateValidation().atTime(12, 0).atOffset(ZoneOffset.UTC) : s.updatedAt();
            out.add(new Entry("R-D" + s.id(), null, s.etat() == DemandeEtat.VALIDE ? "APPROVE" : "REJECT", at,
                    s.decidedBy(), null, null, s.etat() == DemandeEtat.REFUSE ? s.motifRefus() : null,
                    List.of(new Change("etat", DemandeEtat.EN_ATTENTE.name(), s.etat().name()))));
        }
        if (s.etat() == DemandeEtat.ARCHIVE && !logged.contains("WITHDRAW") && !logged.contains("ARCHIVE")) {
            boolean byEmployee = s.decidedBy() != null && s.decidedBy().equals(s.collaborateurId());
            out.add(new Entry("R-X" + s.id(), null, byEmployee ? "WITHDRAW" : "ARCHIVE", s.updatedAt(),
                    s.decidedBy(), null, null, s.motifAnnulation(),
                    List.of(new Change("etat", null, DemandeEtat.ARCHIVE.name()))));
        }
        return out;
    }

    /** A congé's change / cancellation proposals filed before the recorder existed. */
    private List<Entry> legacyProposals(Long leaveId) {
        List<Entry> out = new ArrayList<>();
        for (LeaveModificationRequest m : modifications.findByAbsenceIdOrderByCreatedAtDesc(leaveId)) {
            String p = m.getType() == ModificationType.MODIFICATION ? "CHANGE" : "CANCEL";
            List<Change> proposal = new ArrayList<>();
            if (m.getNouvelleDateDebut() != null) proposal.add(new Change("nouvelleDateDebut", null, m.getNouvelleDateDebut().toString()));
            if (m.getNouvelleDateFin() != null)   proposal.add(new Change("nouvelleDateFin", null, m.getNouvelleDateFin().toString()));
            out.add(new Entry("R-M" + m.getId(), null, p + "_REQUESTED", m.getCreatedAt(), m.getCollaborateurId(),
                    null, null, m.getMotif(), proposal));
            boolean rejected = m.getEtat() == ModificationState.REJECTED;
            if (m.getDecidedByManager() != null) {
                boolean managerRejected = rejected && m.getDecidedByHr() == null;
                out.add(new Entry("R-MM" + m.getId(), null, p + (managerRejected ? "_MANAGER_REJECTED" : "_MANAGER_APPROVED"),
                        m.getDecidedByHr() == null ? m.getUpdatedAt() : m.getCreatedAt(), m.getDecidedByManager(),
                        null, null, managerRejected ? m.getMotifRefus() : null, List.of()));
            }
            if (m.getDecidedByHr() != null) {
                OffsetDateTime at = m.getDateValidation() != null
                        ? m.getDateValidation().atTime(12, 0).atOffset(ZoneOffset.UTC) : m.getUpdatedAt();
                out.add(new Entry("R-MH" + m.getId(), null, p + (rejected ? "_HR_REJECTED" : "_HR_APPROVED"), at,
                        m.getDecidedByHr(), null, null, rejected ? m.getMotifRefus() : null, List.of()));
            }
        }
        return out;
    }

    private Entry toEntry(long id, String action, String actor, String oldV, String newV, OffsetDateTime at) {
        Map<String, Object> before = parse(oldV);
        Map<String, Object> envelope = parse(newV);
        String comment = text(envelope.get("comment"));
        Object data = envelope.get("data");
        Map<String, Object> after = data instanceof Map<?, ?> d ? cast(d) : Map.of();
        Set<String> keys = new LinkedHashSet<>(before.keySet());
        keys.addAll(after.keySet());
        List<Change> changes = new ArrayList<>();
        for (String k : keys) {
            String b = text(before.get(k));
            String a = text(after.get(k));
            if (!Objects.equals(b, a)) changes.add(new Change(k, b, a));
        }
        return new Entry("A-" + id, null, action, at, parseUser(actor), null, null, comment, changes);
    }

    /** Names in one query; oldest step first — it is a chronology, read top to bottom. */
    private List<Entry> finish(List<Entry> rows) {
        Set<Long> ids = rows.stream().map(Entry::userId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> names = ids.isEmpty() ? Map.of() : support.userNames(ids);
        return rows.stream()
                .map(e -> new Entry(e.id(), e.category(), e.eventType(), e.performedAt(), e.userId(),
                        e.userId() == null ? null : names.get(e.userId()), e.reference(), e.comment(), e.changes()))
                .sorted(Comparator.comparing(Entry::performedAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
    }

    // ── Values ──────────────────────────────────────────────────────────────

    private static Map<String, Object> parse(String json) {
        if (json == null || !json.trim().startsWith("{")) return Map.of();
        try {
            return JSON.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> m) {
        return (Map<String, Object>) m;
    }

    private static String text(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v);
        return s.isBlank() || "null".equals(s) ? null : s;
    }

    private static Long parseUser(String actor) {
        if (actor == null) return null;
        try {
            long id = Long.parseLong(actor.trim());
            return id == 0 ? null : id;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
