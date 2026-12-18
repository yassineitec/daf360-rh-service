package com.daf360.rh.internship;

import com.daf360.rh.domain.enums.MeetingFrequency;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * Dates des réunions d'une planification (design V1.1 §3) — calcul pur, en heure murale du pays du stagiaire :
 * WEEKLY +7 j, BIWEEKLY +14 j, MONTHLY même jour du mois que la 1ʳᵉ (dernier jour si absent ; toujours calculé
 * depuis la 1ʳᵉ date : 31/01 → 28/02 → 31/03), CUSTOM = les instants donnés, triés, sans doublon. S'arrête au jour
 * {@code until} inclus (fin effective du stage). Au plus {@value #MAX_MEETINGS} réunions.
 */
public final class MeetingSchedule {

    public static final int MAX_MEETINGS = 60;

    private MeetingSchedule() {}

    public static List<ZonedDateTime> generate(MeetingFrequency frequency, ZonedDateTime first, LocalDate until,
                                               List<ZonedDateTime> custom) {
        List<ZonedDateTime> out = new ArrayList<>();
        switch (frequency) {
            case WEEKLY, BIWEEKLY -> {
                int weeks = frequency == MeetingFrequency.WEEKLY ? 1 : 2;
                for (int k = 0; ; k++) {
                    ZonedDateTime z = first.plusWeeks((long) k * weeks);
                    if (z.toLocalDate().isAfter(until)) break;
                    out.add(z);
                    tooMany(out);
                }
            }
            case MONTHLY -> {
                for (int k = 0; ; k++) {
                    ZonedDateTime z = first.plusMonths(k);
                    if (z.toLocalDate().isAfter(until)) break;
                    out.add(z);
                    tooMany(out);
                }
            }
            case CUSTOM -> {
                TreeMap<java.time.Instant, ZonedDateTime> byInstant = new TreeMap<>();
                for (ZonedDateTime z : custom == null ? List.<ZonedDateTime>of() : custom) {
                    if (z != null) byInstant.putIfAbsent(z.toInstant(), z);
                }
                out.addAll(byInstant.values());
                tooMany(out);
            }
        }
        return out;
    }

    private static void tooMany(List<ZonedDateTime> out) {
        if (out.size() > MAX_MEETINGS) {
            throw new AppException(ErrorCode.INTERN_MEETING_INVALID,
                    "Plus de " + MAX_MEETINGS + " réunions : choisissez une fréquence plus espacée");
        }
    }
}
