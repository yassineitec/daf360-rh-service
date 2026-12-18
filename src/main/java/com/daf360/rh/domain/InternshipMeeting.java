package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.MeetingStatus;
import com.daf360.rh.domain.enums.MeetingSyncStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.Duration;
import java.time.OffsetDateTime;

/**
 * [dbo].[internship_meetings] (V157) — une réunion de suivi encadrant d'un stage = un événement Teams distinct (pas de
 * récurrence Graph, pour pouvoir reporter une occurrence). Figée une fois planifiée : le RH ajoute, annule (pas encore
 * commencée) ou replanifie les futures ; l'encadrant reporte (borne : avant la suivante) et donne son retour.
 */
@Entity
@Table(name = "internship_meetings")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternshipMeeting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "internship_id", nullable = false)
    private Long internshipId;

    /** Planification d'origine ; null pour un ajout ponctuel. */
    @Column(name = "plan_id")
    private Long planId;

    /** 1..n dans le stage, jamais réutilisé (une réunion annulée garde son numéro). */
    @Column(name = "seq", nullable = false)
    private Integer seq;

    @Column(name = "start_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime startAt;

    @Column(name = "end_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime endAt;

    /** Réunion de clôture = la dernière réunion non annulée (MeetingRules.finalId). */
    @Builder.Default
    @Column(name = "is_final", nullable = false)
    private Boolean isFinal = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 12, columnDefinition = "nvarchar(12)")
    private MeetingStatus status;

    /** Le RH qui a planifié : propriétaire de l'événement Teams. */
    @Column(name = "organizer_user_id", nullable = false)
    private Long organizerUserId;

    // ── Colonnes de synchronisation Teams : LECTURE SEULE pour JPA ──────────────────────────────────────────
    // Écrites uniquement par MeetingSync (UPDATE ciblés en JDBC, ligne verrouillée). Une entité chargée avant la
    // réponse de Graph puis sauvée (replanification, réunion de clôture recalculée, annulation, relance) ne doit
    // jamais les écraser avec des valeurs périmées — sinon l'identifiant de l'événement Teams est perdu.
    // À l'insertion, sync_status prend le défaut 'PENDING' de V157.

    @Column(name = "graph_event_id", length = 255, columnDefinition = "nvarchar(255)", insertable = false, updatable = false)
    private String graphEventId;

    @Column(name = "graph_organizer_email", length = 255, columnDefinition = "nvarchar(255)", insertable = false, updatable = false)
    private String graphOrganizerEmail;

    @Column(name = "join_url", length = 1000, columnDefinition = "nvarchar(1000)", insertable = false, updatable = false)
    private String joinUrl;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 10, columnDefinition = "nvarchar(10)", insertable = false, updatable = false)
    private MeetingSyncStatus syncStatus = MeetingSyncStatus.PENDING;

    @Column(name = "sync_error", length = 500, columnDefinition = "nvarchar(500)", insertable = false, updatable = false)
    private String syncError;

    @Column(name = "postponed_from", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime postponedFrom;

    @Column(name = "postpone_reason", length = 1000, columnDefinition = "nvarchar(1000)")
    private String postponeReason;

    @Column(name = "postponed_by")
    private Long postponedBy;

    @Column(name = "postponed_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime postponedAt;

    @Column(name = "cancelled_by")
    private Long cancelledBy;

    @Column(name = "cancelled_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime cancelledAt;

    @Column(name = "cancel_reason", length = 1000, columnDefinition = "nvarchar(1000)")
    private String cancelReason;

    @Column(name = "feedback_text", length = 4000, columnDefinition = "nvarchar(4000)")
    private String feedbackText;

    @Column(name = "feedback_by")
    private Long feedbackBy;

    @Column(name = "feedback_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime feedbackAt;

    @Column(name = "last_reminder_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime lastReminderAt;

    @Builder.Default
    @Column(name = "reminder_count", nullable = false)
    private Integer reminderCount = 0;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime updatedAt;

    @PrePersist
    void prePersist() { if (createdAt == null) createdAt = OffsetDateTime.now(); }

    public long durationMinutes() { return Duration.between(startAt, endAt).toMinutes(); }
}
