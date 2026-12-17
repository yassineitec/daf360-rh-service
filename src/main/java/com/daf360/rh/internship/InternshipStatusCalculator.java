package com.daf360.rh.internship;

import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;

/**
 * Statut d'un stage (spécification §5, décisions 2 et 3) — la SEULE règle, en Java et en T-SQL :
 * <pre>
 *  statut manuel ANNULÉ   → Annulé
 *  statut manuel SUSPENDU → Suspendu
 *  clôturé, ou aujourd'hui > fin (effective si saisie, sinon prévue) → Terminé
 *  aujourd'hui < début    → En préparation
 *  sinon                  → En cours
 * </pre>
 * « Aujourd'hui » est la date du jour dans le fuseau du pays du stagiaire (InternshipClock).
 * Toute modification se fait ici ET dans {@link #sqlCase} (liste, planning, tableau de bord).
 */
public final class InternshipStatusCalculator {

    private InternshipStatusCalculator() {}

    public static InternshipStatus of(InternshipManualStatus manual, boolean closed, LocalDate start,
                                      LocalDate plannedEnd, LocalDate actualEnd, LocalDate today) {
        if (manual == InternshipManualStatus.CANCELLED) return InternshipStatus.CANCELLED;
        if (manual == InternshipManualStatus.SUSPENDED) return InternshipStatus.SUSPENDED;
        LocalDate end = actualEnd != null ? actualEnd : plannedEnd;
        if (closed || (end != null && today.isAfter(end))) return InternshipStatus.COMPLETED;
        if (start != null && today.isBefore(start)) return InternshipStatus.PREPARATION;
        return InternshipStatus.IN_PROGRESS;
    }

    public static InternshipStatus of(Internship s, LocalDate today) {
        return of(s.getManualStatus(), Boolean.TRUE.equals(s.getClosed()), s.getStartDate(), s.getEndDate(),
                s.getActualEndDate(), today);
    }

    /** Same rule in T-SQL. {@code t} = alias of dbo.internships, {@code today} = a DATE expression. */
    public static String sqlCase(String t, String today) {
        return "CASE WHEN " + t + ".manual_status = 'CANCELLED' THEN 'CANCELLED'"
                + " WHEN " + t + ".manual_status = 'SUSPENDED' THEN 'SUSPENDED'"
                + " WHEN " + t + ".closed = 1 OR " + today + " > COALESCE(" + t + ".actual_end_date, " + t + ".end_date) THEN 'COMPLETED'"
                + " WHEN " + today + " < " + t + ".start_date THEN 'PREPARATION'"
                + " ELSE 'IN_PROGRESS' END";
    }
}
