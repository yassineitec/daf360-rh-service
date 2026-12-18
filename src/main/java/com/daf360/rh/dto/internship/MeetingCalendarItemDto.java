package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.MeetingStatus;

import java.time.OffsetDateTime;

/** Une réunion de suivi pour le calendrier d'accueil ; role = SUPERVISOR (encadrant) ou ORGANIZER (RH qui a planifié). */
public record MeetingCalendarItemDto(Long id, Long internshipId, String internName, String reference, OffsetDateTime startAt,
        OffsetDateTime endAt, boolean isFinal, MeetingStatus status, String joinUrl, String role) {}
