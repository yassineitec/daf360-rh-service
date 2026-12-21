package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.notification.NotificationEntityType;
import com.daf360.rh.notification.NotificationRoutingService;
import com.daf360.rh.notification.RoutingContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Notifications des réunions de suivi (design V1.1 §3, V157) : INTERN_MEETING_PLANNED et _FEEDBACK_REMINDER à
 * l'encadrant, _POSTPONED et _FEEDBACK_GIVEN au RH organisateur (destinataire SUBJECT des règles V157). Tout part APRÈS
 * le commit (dispatchAfterCommit) : une écriture annulée n'annonce rien. Dates au format français, heure du pays du
 * stagiaire. Une erreur de notification ne fait jamais échouer l'action métier.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MeetingNotifier {

    static final String SELF_SERVICE_LINK = "/home/self-service?internship=";
    static final String DOSSIER_LINK = "/rh/stages/stagiaires/";
    static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm");

    private final NotificationRoutingService routing;
    private final InternLookups lookups;
    private final InternshipClock clock;

    /** « réunion de suivi n° 3 » / « réunion de clôture ». */
    public static String label(InternshipMeeting m) {
        return Boolean.TRUE.equals(m.getIsFinal()) ? "réunion de clôture" : "réunion de suivi n° " + m.getSeq();
    }

    /** Planification ou ajout : à l'encadrant (sujet), la prochaine réunion dans le texte. */
    public void planned(Intern intern, Internship s, List<InternshipMeeting> created, Long actorId) {
        if (created == null || created.isEmpty()) return;
        InternshipMeeting next = created.get(0);
        Map<String, String> vars = base(intern, s, next, actorId);
        vars.put("count", String.valueOf(created.size()));
        send("INTERN_MEETING_PLANNED", intern, s, s.getSupervisorUserId(), actorId, SELF_SERVICE_LINK + s.getId(), vars);
    }

    /** Report par l'encadrant : au RH organisateur, ancienne / nouvelle date et motif. */
    public void postponed(Intern intern, Internship s, InternshipMeeting m, OffsetDateTime oldStart, Long actorId) {
        Map<String, String> vars = base(intern, s, m, actorId);
        ZoneId zone = clock.zone(intern.getPaysId());
        vars.put("oldDate", oldStart == null ? "—" : oldStart.atZoneSameInstant(zone).format(DATE_TIME));
        vars.put("newDate", m.getStartAt().atZoneSameInstant(zone).format(DATE_TIME));
        vars.put("reason", m.getPostponeReason() == null ? "—" : m.getPostponeReason());
        send("INTERN_MEETING_POSTPONED", intern, s, m.getOrganizerUserId(), actorId, DOSSIER_LINK + intern.getId(), vars);
    }

    /**
     * Report fait par le RH : même événement, adressé à l'ENCADRANT. Le modèle dit « {supervisorName} a reporté… » :
     * on y met le nom du RH qui a reporté, pour que le texte reste juste sans nouveau modèle.
     */
    public void postponedByHr(Intern intern, Internship s, InternshipMeeting m, OffsetDateTime oldStart, Long actorId) {
        Map<String, String> vars = base(intern, s, m, actorId);
        ZoneId zone = clock.zone(intern.getPaysId());
        vars.put("oldDate", oldStart == null ? "—" : oldStart.atZoneSameInstant(zone).format(DATE_TIME));
        vars.put("newDate", m.getStartAt().atZoneSameInstant(zone).format(DATE_TIME));
        vars.put("reason", m.getPostponeReason() == null ? "—" : m.getPostponeReason());
        if (actorId != null) vars.put("supervisorName", name(lookups.userNames(Set.of(actorId)), actorId));
        send("INTERN_MEETING_POSTPONED", intern, s, s.getSupervisorUserId(), actorId, SELF_SERVICE_LINK + s.getId(), vars);
    }

    /** Relance (job, pas d'acteur) : à l'encadrant, n° de relance. */
    public void reminder(Intern intern, Internship s, InternshipMeeting m) {
        Map<String, String> vars = base(intern, s, m, null);
        vars.put("reminderNumber", String.valueOf(m.getReminderCount() == null ? 1 : m.getReminderCount()));
        send("INTERN_MEETING_FEEDBACK_REMINDER", intern, s, s.getSupervisorUserId(), null, SELF_SERVICE_LINK + s.getId(), vars);
    }

    /** Retour donné : au RH organisateur. */
    public void feedbackGiven(Intern intern, Internship s, InternshipMeeting m, Long actorId) {
        send("INTERN_MEETING_FEEDBACK_GIVEN", intern, s, m.getOrganizerUserId(), actorId, DOSSIER_LINK + intern.getId(),
                base(intern, s, m, actorId));
    }

    private Map<String, String> base(Intern intern, Internship s, InternshipMeeting m, Long actorId) {
        ZoneId zone = clock.zone(intern.getPaysId());
        Set<Long> ids = new HashSet<>();
        if (s.getSupervisorUserId() != null) ids.add(s.getSupervisorUserId());
        if (m.getOrganizerUserId() != null) ids.add(m.getOrganizerUserId());
        if (actorId != null) ids.add(actorId);
        Map<Long, String> names = ids.isEmpty() ? Map.of() : lookups.userNames(ids);
        Map<String, String> vars = new HashMap<>();
        vars.put("internName", intern.fullName());
        vars.put("reference", s.getReference() == null ? "" : s.getReference());
        vars.put("meetingLabel", label(m));
        vars.put("meetingDate", m.getStartAt().atZoneSameInstant(zone).format(DATE));
        vars.put("meetingTime", m.getStartAt().atZoneSameInstant(zone).format(TIME));
        vars.put("joinUrl", m.getJoinUrl() == null || m.getJoinUrl().isBlank() ? "—" : m.getJoinUrl());
        vars.put("supervisorName", name(names, s.getSupervisorUserId()));
        vars.put("organizerName", name(names, m.getOrganizerUserId()));
        return vars;
    }

    private static String name(Map<Long, String> names, Long id) {
        String n = id == null ? null : names.get(id);
        return n == null || n.isBlank() ? "—" : n;
    }

    private void send(String eventCode, Intern intern, Internship s, Long subjectUserId, Long actorId, String link,
                      Map<String, String> vars) {
        if (subjectUserId == null) return;
        try {
            routing.dispatchAfterCommit(RoutingContext.builder()
                    .eventCode(eventCode)
                    .paysId(intern.getPaysId())
                    .subjectUserId(subjectUserId)
                    .actorUserId(actorId)
                    .entityType(NotificationEntityType.INTERNSHIP)
                    .entityId(s.getId())
                    .link(link)
                    .templateVars(vars)
                    .build());
        } catch (RuntimeException e) {
            log.warn("Stage {} : notification {} non envoyée — {}", s.getId(), eventCode, e.toString());
        }
    }
}
