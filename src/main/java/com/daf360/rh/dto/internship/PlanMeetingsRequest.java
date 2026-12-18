package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.MeetingFrequency;

import java.time.OffsetDateTime;
import java.util.List;

/** Planification des réunions de suivi (V1.1) : fréquence, 1ʳᵉ date (sauf CUSTOM), durée en minutes, dates libres (CUSTOM). */
public record PlanMeetingsRequest(MeetingFrequency frequency, OffsetDateTime firstStartAt, Integer durationMinutes,
                                  List<OffsetDateTime> customStarts) {}
