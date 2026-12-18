package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.MeetingStatus;
import com.daf360.rh.domain.enums.MeetingSyncStatus;

import java.time.OffsetDateTime;

/**
 * Une réunion de suivi, pour le RH comme pour l'encadrant. {@code status} = statut LU (DONE dès la fin passée) ;
 * {@code postponeLimit} = borne EXCLUSIVE du report (renseignée seulement si {@code upcoming}) ; {@code feedbackDue} =
 * terminée, non annulée, sans retour ; {@code timeZone} = fuseau du pays du stagiaire.
 */
public record MeetingDto(Long id, Long internshipId, int seq, OffsetDateTime startAt, OffsetDateTime endAt, long durationMinutes,
        boolean isFinal, MeetingStatus status, Long organizerUserId, String organizerName, String joinUrl,
        MeetingSyncStatus syncStatus, String syncError,
        OffsetDateTime postponedFrom, String postponeReason, String postponedByName, OffsetDateTime postponedAt,
        String cancelReason, String cancelledByName, OffsetDateTime cancelledAt,
        String feedbackText, String feedbackByName, OffsetDateTime feedbackAt,
        int reminderCount, OffsetDateTime lastReminderAt,
        boolean upcoming, boolean feedbackDue, OffsetDateTime postponeLimit, String timeZone) {}
