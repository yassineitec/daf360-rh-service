package com.daf360.rh.internship;

import com.daf360.rh.service.InternMeetingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Réunions de suivi (design V1.1 §3) : toutes les 15 min, les réunions dont la fin est passée deviennent DONE, puis
 * l'encadrant est relancé (in-app + e-mail) tant qu'il n'a pas donné son retour : 1 h après la fin, puis chaque jour à
 * partir de 9 h (heure du pays). Cron surchargeable : {@code app.internships.reminder-cron} (env
 * APP_INTERNSHIPS_REMINDER_CRON — le test de bout en bout le passe à chaque minute). Une relance en échec n'arrête pas
 * les autres.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternMeetingReminderJob {

    private final InternMeetingService meetings;

    @Scheduled(cron = "${app.internships.reminder-cron:0 */15 * * * *}")
    public void run() {
        try {
            int done = meetings.markDone();
            int sent = 0;
            for (InternMeetingService.ReminderCandidate c : meetings.reminderCandidates()) {
                try {
                    if (meetings.remind(c)) sent++;
                } catch (RuntimeException e) {
                    log.warn("Relance de la réunion de suivi {} impossible : {}", c.meetingId(), e.getMessage());
                }
            }
            if (done > 0 || sent > 0) log.info("Réunions de suivi : {} terminée(s), {} relance(s) envoyée(s)", done, sent);
        } catch (RuntimeException e) {
            log.error("InternMeetingReminderJob failed: {}", e.getMessage(), e);
        }
    }
}
