package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.MeetingStatus;

import java.time.OffsetDateTime;

/**
 * Une réunion de suivi pour le calendrier du planning : la réunion (statut LU, DONE dès la fin passée) et le
 * stagiaire / stage auxquels elle appartient. {@code timeZone} = fuseau du pays du stagiaire.
 */
public record PlanningMeetingDto(Long id, Long internshipId, String reference, Long internId, String internName,
        int seq, OffsetDateTime startAt, OffsetDateTime endAt, boolean isFinal, MeetingStatus status,
        String joinUrl, String timeZone) {}
