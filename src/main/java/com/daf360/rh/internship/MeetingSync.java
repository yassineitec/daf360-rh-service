package com.daf360.rh.internship;

import com.daf360.rh.service.HrSettingService;
import com.daf360.rh.service.calendar.GraphCalendarService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Synchronisation Teams / Outlook des réunions de suivi (design V1.1 §3), avec le service des entretiens
 * (GraphCalendarService : jamais d'exception, Optional.empty() / FAILED en cas d'échec).
 *
 * Toujours APRÈS le commit de l'écriture métier, sur le pool asynchrone : aucun appel HTTP dans le fil de la requête ni
 * sous les verrous métier, et une transaction annulée ne crée aucun événement. Le résultat (id d'événement, lien Teams, statut) est écrit dans une transaction REQUIRES_NEW —
 * depuis un afterCommit, une écriture « participant » à la transaction terminée ne serait jamais validée.
 * Un événement par réunion (pas de récurrence Graph) dans l'agenda du RH organisateur ; invité : l'encadrant.
 */
@Slf4j
@Component
public class MeetingSync {

    // Seule la ligne de la réunion est verrouillée (UPDLOCK) ; libellés et adresses lus sans verrou (NOLOCK) : la poussée
    // n'attend jamais un verrou métier sur le stage ou le stagiaire, donc pas d'interblocage avec une écriture RH qui
    // verrouille ensuite la réunion.
    static final String LOAD_SQL = """
            SELECT m.id, m.seq, m.start_at, m.end_at, m.is_final, m.status, m.graph_event_id, m.graph_organizer_email,
                   s.reference, CONCAT(i.first_name, ' ', i.last_name) AS intern_name,
                   COALESCE(o.email, o.username) AS organizer_email, COALESCE(sv.email, sv.username) AS supervisor_email
            FROM dbo.internship_meetings m WITH (UPDLOCK, ROWLOCK)
            JOIN dbo.internships s WITH (NOLOCK) ON s.id = m.internship_id
            JOIN dbo.interns i WITH (NOLOCK) ON i.id = s.intern_id
            JOIN dbo.Users o WITH (NOLOCK) ON o.id = m.organizer_user_id
            JOIN dbo.Users sv WITH (NOLOCK) ON sv.id = s.supervisor_user_id
            WHERE m.id = ?""";
    static final String STATUS_SQL =
            "UPDATE dbo.internship_meetings SET sync_status = ?, sync_error = ?, updated_at = SYSDATETIMEOFFSET() WHERE id = ?";
    static final String EVENT_SQL = "UPDATE dbo.internship_meetings SET graph_event_id = ?, graph_organizer_email = ?, join_url = ?, "
            + "sync_status = 'OK', sync_error = NULL, updated_at = SYSDATETIMEOFFSET() WHERE id = ?";
    static final String CREATE_FAILED = "Échec de la création de l'événement Teams — voir les journaux rh-service";
    static final String UPDATE_FAILED = "Échec de la mise à jour de l'événement Teams — voir les journaux rh-service";
    static final String NO_ORGANIZER_EMAIL = "L'organisateur n'a pas d'adresse e-mail : événement Teams impossible";

    private final GraphCalendarService graph;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate requiresNew;
    /** Réglage Admin › Stages « Réunions Teams » ; null (tests) = activé. */
    private final HrSettingService settings;

    public MeetingSync(GraphCalendarService graph, JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this(graph, jdbc, transactionManager, null);
    }

    @Autowired
    public MeetingSync(GraphCalendarService graph, JdbcTemplate jdbc, PlatformTransactionManager transactionManager,
                       HrSettingService settings) {
        this.settings = settings;
        this.graph = graph;
        this.jdbc = jdbc;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record GraphRef(String organizerEmail, String eventId) {}

    record Row(Long id, int seq, OffsetDateTime startAt, OffsetDateTime endAt, boolean isFinal, String status,
               String eventId, String graphOrganizer, String reference, String internName,
               String organizerEmail, String supervisorEmail) {
        static Row of(ResultSet rs) throws SQLException {
            return new Row(rs.getLong("id"), rs.getInt("seq"), rs.getObject("start_at", OffsetDateTime.class),
                    rs.getObject("end_at", OffsetDateTime.class), rs.getBoolean("is_final"), rs.getString("status"),
                    rs.getString("graph_event_id"), rs.getString("graph_organizer_email"), rs.getString("reference"),
                    rs.getString("intern_name"), rs.getString("organizer_email"), rs.getString("supervisor_email"));
        }
    }

    static String subject(boolean isFinal, int seq, String internName, String reference) {
        return (isFinal ? "Réunion de clôture de stage — " : "Suivi de stage n° " + seq + " — ") + internName + " (" + reference + ")";
    }

    /**
     * Pousse ces réunions vers Graph après le commit (tout de suite s'il n'y a pas de transaction), sur le pool
     * asynchrone : le fil HTTP rend sa réponse sans attendre Graph (statut PENDING jusqu'au résultat).
     */
    public void pushAfterCommit(Collection<Long> meetingIds) {
        List<Long> ids = meetingIds == null ? List.of() : meetingIds.stream().filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) afterCommit(() -> self().pushAsync(ids));
    }

    /** Annule ces événements Teams après le commit, sur le pool asynchrone (les participants sont prévenus par Outlook). */
    public void cancelAfterCommit(List<GraphRef> refs, String comment) {
        List<GraphRef> list = refs == null ? List.of() : List.copyOf(refs);
        if (!list.isEmpty()) afterCommit(() -> self().cancelAsync(list, comment));
    }

    /** Appelé via le proxy (@Async) : jamais dans le fil de la requête HTTP. */
    @Async
    public void pushAsync(List<Long> meetingIds) { meetingIds.forEach(this::push); }

    @Async
    public void cancelAsync(List<GraphRef> refs, String comment) {
        for (GraphRef r : refs) {
            try { graph.cancelEvent(r.organizerEmail(), r.eventId(), comment); }
            catch (RuntimeException e) { log.warn("Annulation Teams de l'événement {} impossible : {}", r.eventId(), e.getMessage()); }
        }
    }

    /**
     * Crée ou met à jour l'événement d'UNE réunion et écrit le résultat, dans UNE transaction REQUIRES_NEW qui verrouille
     * la ligne (UPDLOCK) : deux poussées simultanées de la même réunion se suivent, et la seconde relit l'identifiant
     * d'événement écrit par la première — elle met à jour au lieu de créer un doublon. Ne lance jamais d'exception.
     */
    public void push(Long meetingId) {
        try {
            requiresNew.executeWithoutResult(st -> pushLocked(meetingId));
        } catch (RuntimeException e) {
            log.warn("Synchronisation Teams de la réunion {} impossible : {}", meetingId, e.getMessage());
            try {
                requiresNew.executeWithoutResult(st -> jdbc.update(STATUS_SQL, "FAILED", CREATE_FAILED, meetingId));
            } catch (RuntimeException ignored) { /* journalisé ci-dessus */ }
        }
    }

    private void pushLocked(Long meetingId) {
        List<Row> rows = jdbc.query(LOAD_SQL, (rs, n) -> Row.of(rs), meetingId);
        if (rows.isEmpty() || "CANCELLED".equals(rows.get(0).status())) return;
        Row r = rows.get(0);
        if (!graph.isConfigured() || (settings != null && !settings.teamsEnabled())) { status(meetingId, "DISABLED", null); return; }
        String organizer = notBlank(r.graphOrganizer()) ? r.graphOrganizer() : r.organizerEmail();
        if (!notBlank(organizer)) { status(meetingId, "FAILED", NO_ORGANIZER_EMAIL); return; }
        List<String> attendees = notBlank(r.supervisorEmail()) ? List.of(r.supervisorEmail()) : List.of();
        String subject = subject(r.isFinal(), r.seq(), r.internName(), r.reference());
        if (r.eventId() != null) {
            GraphCalendarService.UpdateOutcome outcome =
                    graph.updateEvent(organizer, r.eventId(), subject, r.startAt(), r.endAt(), attendees, null);
            if (outcome == GraphCalendarService.UpdateOutcome.SUCCESS) { status(meetingId, "OK", null); return; }
            // FAILED est ambigu (réseau, 429, délai) : ne JAMAIS recréer, l'événement d'origine vit peut-être encore.
            if (outcome == GraphCalendarService.UpdateOutcome.FAILED) { status(meetingId, "FAILED", UPDATE_FAILED); return; }
            // EVENT_NOT_FOUND : supprimé dans Outlook — sûr de le recréer.
        }
        Optional<GraphCalendarService.CreatedEvent> created =
                graph.createEvent(organizer, subject, r.startAt(), r.endAt(), attendees, null);
        if (created.isPresent()) {
            jdbc.update(EVENT_SQL, created.get().eventId(), organizer, created.get().joinUrl(), meetingId);
        } else {
            status(meetingId, "FAILED", CREATE_FAILED);
        }
    }

    /** Dans la transaction de pushLocked (ligne déjà verrouillée). */
    private void status(Long id, String status, String error) { jdbc.update(STATUS_SQL, status, error, id); }

    // Self-reference so pushAfterCommit reaches the @Async proxy rather than `this` (same pattern as NotificationRoutingService).
    @Autowired
    @Lazy
    private MeetingSync selfProxy;

    private MeetingSync self() { return selfProxy != null ? selfProxy : this; }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { r.run(); }
            });
        } else {
            r.run();
        }
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
}
