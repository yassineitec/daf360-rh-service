package com.daf360.rh.internship;

import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.domain.enums.MeetingStatus;

import java.time.*;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Règles pures des réunions de suivi (design V1.1 §3) : statut lu, borne de report, réunion de clôture, échéance des
 * relances. Aucune dépendance : testées seules, appelées par InternMeetingService et le job.
 */
public final class MeetingRules {

    public static final int MIN_DURATION = 15, MAX_DURATION = 480, REASON_MAX = 1000, FEEDBACK_MAX = 4000;
    static final LocalTime REMINDER_HOUR = LocalTime.of(9, 0);
    static final Duration FIRST_REMINDER_DELAY = Duration.ofHours(1);

    private MeetingRules() {}

    /** DONE dès que la fin est passée (le job l'écrit ensuite) ; une réunion annulée le reste. */
    public static MeetingStatus effectiveStatus(InternshipMeeting m, Instant now) {
        if (m.getStatus() == MeetingStatus.CANCELLED || m.getStatus() == MeetingStatus.DONE) return m.getStatus();
        return m.getEndAt().toInstant().isAfter(now) ? m.getStatus() : MeetingStatus.DONE;
    }

    /** Non annulée et pas encore commencée : reportable par l'encadrant, annulable par le RH. */
    public static boolean upcoming(InternshipMeeting m, Instant now) {
        return (m.getStatus() == MeetingStatus.PLANNED || m.getStatus() == MeetingStatus.POSTPONED)
                && m.getStartAt().toInstant().isAfter(now);
    }

    /**
     * Borne supérieure EXCLUSIVE du nouveau début d'une réunion reportée : début de la réunion suivante non annulée ;
     * pour la dernière, le lendemain de la fin du stage à 00:00 (heure du pays) — « ≤ fin du stage, fin de journée ».
     */
    public static OffsetDateTime postponeLimit(InternshipMeeting m, List<InternshipMeeting> all, LocalDate internshipEnd, ZoneId zone) {
        return all.stream()
                .filter(x -> x.getStatus() != MeetingStatus.CANCELLED && !Objects.equals(x.getId(), m.getId()))
                .map(InternshipMeeting::getStartAt)
                .filter(s -> s.isAfter(m.getStartAt()))
                .min(Comparator.naturalOrder())
                .orElse(internshipEnd.plusDays(1).atStartOfDay(zone).toOffsetDateTime());
    }

    /**
     * Borne inférieure EXCLUSIVE du nouveau début d'une réunion reportée : fin de la réunion précédente non annulée
     * (null s'il n'y en a pas) — un report ne réordonne jamais les réunions.
     */
    public static OffsetDateTime postponeLowerBound(InternshipMeeting m, List<InternshipMeeting> all) {
        return all.stream()
                .filter(x -> x.getStatus() != MeetingStatus.CANCELLED && !Objects.equals(x.getId(), m.getId()))
                .filter(x -> x.getStartAt().isBefore(m.getStartAt()))
                .map(InternshipMeeting::getEndAt)
                .max(Comparator.naturalOrder())
                .orElse(null);
    }

    /** La réunion de clôture : la dernière non annulée (null s'il n'y en a pas). */
    public static Long finalId(List<InternshipMeeting> all) {
        return all.stream().filter(x -> x.getStatus() != MeetingStatus.CANCELLED)
                .max(Comparator.comparing(InternshipMeeting::getStartAt).thenComparing(InternshipMeeting::getId))
                .map(InternshipMeeting::getId).orElse(null);
    }

    /**
     * Relance due ? Jamais après un retour ou une annulation. 1ʳᵉ : dès 1 h après la fin. Suivantes : au plus une par jour
     * calendaire du pays, à partir de 9 h (heure du pays).
     */
    public static boolean reminderDue(InternshipMeeting m, Instant now, ZoneId zone) {
        return reminderDue(m, now, zone, false);
    }

    /**
     * Idem ; {@code questionnaireMissing} : réunion de clôture dont le retour est donné mais pas le questionnaire encadrant
     * (réunion de clôture déplacée après coup) — la relance continue jusqu'au questionnaire.
     */
    public static boolean reminderDue(InternshipMeeting m, Instant now, ZoneId zone, boolean questionnaireMissing) {
        if (m.getStatus() == MeetingStatus.CANCELLED) return false;
        if (m.getFeedbackAt() != null && !questionnaireMissing) return false;
        if (m.getLastReminderAt() == null) return !now.isBefore(m.getEndAt().toInstant().plus(FIRST_REMINDER_DELAY));
        ZonedDateTime local = now.atZone(zone);
        LocalDate last = m.getLastReminderAt().atZoneSameInstant(zone).toLocalDate();
        return local.toLocalDate().isAfter(last) && !local.toLocalTime().isBefore(REMINDER_HOUR);
    }
}
