package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.MeetingFrequency;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * [dbo].[internship_meeting_plans] (V157) — une planification des réunions de suivi par le RH (fréquence, première date,
 * durée, dates libres, fin), conservée pour l'historique ; les réunions générées pointent dessus (plan_id).
 */
@Entity
@Table(name = "internship_meeting_plans")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternshipMeetingPlan {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "internship_id", nullable = false)
    private Long internshipId;

    @Enumerated(EnumType.STRING)
    @Column(name = "frequency", nullable = false, length = 10, columnDefinition = "nvarchar(10)")
    private MeetingFrequency frequency;

    @Column(name = "first_start_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime firstStartAt;

    @Column(name = "duration_minutes", nullable = false)
    private Integer durationMinutes;

    /** CUSTOM : JSON des instants ISO-8601 demandés. */
    @Column(name = "custom_starts", columnDefinition = "nvarchar(max)")
    private String customStarts;

    /** Dernier jour possible (fin effective du stage, sinon fin prévue). */
    @Column(name = "until_date", nullable = false)
    private LocalDate untilDate;

    /** Fuseau du pays du stagiaire utilisé pour la récurrence (heure murale). */
    @Column(name = "time_zone", nullable = false, length = 64, columnDefinition = "nvarchar(64)")
    private String timeZone;

    @Column(name = "meetings_created", nullable = false)
    private Integer meetingsCreated;

    /** Réunions futures annulées et remplacées par cette planification (replanification). */
    @Builder.Default
    @Column(name = "meetings_replaced", nullable = false)
    private Integer meetingsReplaced = 0;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @PrePersist
    void prePersist() { if (createdAt == null) createdAt = OffsetDateTime.now(); }
}
