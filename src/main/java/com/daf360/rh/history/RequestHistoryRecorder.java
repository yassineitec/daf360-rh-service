package com.daf360.rh.history;

import com.daf360.rh.domain.Autorisation;
import com.daf360.rh.domain.LeaveRequest;
import com.daf360.rh.domain.Teletravail;
import com.daf360.rh.repository.AbsenceTypeRepository;
import com.daf360.rh.service.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.*;

/**
 * ONE way the three absence circuits — congés, autorisations, télétravail — record their
 * steps, so that the detail of any request can show its chronology (RequestHistoryService).
 *
 * <p>Each step is one {@code audit_log} row: {@code entityType} = the circuit
 * ({@link #LEAVE}, {@link #AUTORISATION}, {@link #TELETRAVAIL}), {@code entityId} = the request,
 * {@code action} = the step (SUBMIT, SETTLE, UPDATE, APPROVE, REJECT, WITHDRAW, ARCHIVE,
 * RESCHEDULE, CHANGE_*). Values are readable labels, never ids — names and type labels are
 * resolved here, at write time — and only the fields the step changed are kept:
 * <pre>
 *   oldValue = {"etat":"EN_ATTENTE"}
 *   newValue = {"comment":"motif…","data":{"etat":"REFUSE"}}
 * </pre>
 *
 * <p>Never throws: a history line that cannot be written must not undo the decision it
 * describes (AuditService already swallows its own failures).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RequestHistoryRecorder {

    public static final String LEAVE        = "LEAVE_REQUEST";
    public static final String AUTORISATION = "AUTORISATION";
    public static final String TELETRAVAIL  = "TELETRAVAIL";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final AuditService          auditService;
    private final HistorySupport        support;
    private final AbsenceTypeRepository absenceTypes;

    /**
     * One step. {@code before} null = a creation (every field of {@code after} is new);
     * otherwise only the keys whose value differs are written.
     */
    public void record(String kind, Long requestId, String action, Long actorId,
                       Map<String, String> before, Map<String, String> after, String comment) {
        try {
            Map<String, String> oldChanged = new LinkedHashMap<>();
            Map<String, String> newChanged = new LinkedHashMap<>();
            Map<String, String> next = after == null ? Map.of() : after;
            if (before == null) {
                next.forEach((k, v) -> { if (v != null) newChanged.put(k, v); });
            } else {
                Set<String> keys = new LinkedHashSet<>(before.keySet());
                keys.addAll(next.keySet());
                for (String k : keys) {
                    if (!Objects.equals(before.get(k), next.get(k))) {
                        oldChanged.put(k, before.get(k));
                        newChanged.put(k, next.get(k));
                    }
                }
            }
            Map<String, Object> envelope = new LinkedHashMap<>();
            if (comment != null && !comment.isBlank()) envelope.put("comment", comment.trim());
            envelope.put("data", newChanged);
            auditService.log(actorId == null ? "SYSTEM" : actorId.toString(), action, kind, requestId,
                    oldChanged.isEmpty() ? null : JSON.writeValueAsString(oldChanged),
                    JSON.writeValueAsString(envelope));
        } catch (Exception e) {
            log.warn("History line not written ({} {} #{}): {}", action, kind, requestId, e.getMessage());
        }
    }

    /** Only the status moves (decision, withdrawal, archive). */
    public void recordStatus(String kind, Long requestId, String action, Long actorId,
                             Enum<?> from, Enum<?> to, String comment) {
        record(kind, requestId, action, actorId,
                mapOf("etat", from == null ? null : from.name()),
                mapOf("etat", to == null ? null : to.name()), comment);
    }

    // ── Snapshots: what each circuit's history shows ─────────────────────────

    public Map<String, String> snapshot(LeaveRequest r) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("etat",       r.getEtatDemande() == null ? null : r.getEtatDemande().name());
        m.put("type",       r.getType() == null ? null : absenceTypes.findByCode(r.getType())
                .map(t -> t.getLabelFr() != null ? t.getLabelFr() : t.getCode()).orElse(r.getType()));
        m.put("category",   r.getCategory() == null ? null : r.getCategory().name());
        m.put("dateDebut",  str(r.getDateDebut()));
        m.put("dateFin",    str(r.getDateFin()));
        m.put("totalJours", num(r.getTotalJours()));
        m.put("justificatif", r.getJustificatif() == null ? null : r.getJustificatif().toString());
        m.put("reason",     blank(r.getReason()));
        putApprovers(m, r.getResponsableId(), r.getResponsableAdjointId());
        return m;
    }

    public Map<String, String> snapshot(Autorisation a) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("etat",         a.getEtatDemande() == null ? null : a.getEtatDemande().name());
        m.put("date",         str(a.getDateAutorisation()));
        m.put("startTime",    a.getStartTime() == null ? null : a.getStartTime().toString());
        m.put("endTime",      a.getEndTime() == null ? null : a.getEndTime().toString());
        m.put("dureeMinutes", a.getDureeMinutes() == null ? null : a.getDureeMinutes().toString());
        m.put("reason",       blank(a.getReason()));
        putApprovers(m, a.getResponsableId(), a.getResponsableAdjointId());
        return m;
    }

    public Map<String, String> snapshot(Teletravail t) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("etat",     t.getEtatDemande() == null ? null : t.getEtatDemande().name());
        m.put("date",     str(t.getDateTeletravail()));
        m.put("category", t.getCategory() == null ? null : t.getCategory().name());
        m.put("jours",    num(t.getJours()));
        m.put("reason",   blank(t.getReason()));
        putApprovers(m, t.getResponsableId(), t.getResponsableAdjointId());
        return m;
    }

    private void putApprovers(Map<String, String> m, Long responsable, Long adjoint) {
        List<Long> ids = new ArrayList<>();
        if (responsable != null) ids.add(responsable);
        if (adjoint != null) ids.add(adjoint);
        Map<Long, String> names = ids.isEmpty() ? Map.of() : support.userNames(ids);
        m.put("responsable",        responsable == null ? null : names.getOrDefault(responsable, "#" + responsable));
        m.put("responsableAdjoint", adjoint == null ? null : names.getOrDefault(adjoint, "#" + adjoint));
    }

    public static Map<String, String> mapOf(String k, String v) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(k, v);
        return m;
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static String num(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
