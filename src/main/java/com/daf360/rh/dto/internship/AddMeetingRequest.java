package com.daf360.rh.dto.internship;

import java.time.OffsetDateTime;

/** Ajout ponctuel d'une réunion de suivi (V1.1). */
public record AddMeetingRequest(OffsetDateTime startAt, Integer durationMinutes) {}
