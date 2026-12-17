package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.InternshipEvent;
import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/**
 * [dbo].[internship_history] (V156) — trace des actions sur un dossier stagiaire (RG6). Les événements
 * de dossier (archivage, modification de l'identité, document sans stage) n'ont pas de stage.
 */
@Entity
@Table(name = "internship_history")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternshipHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "intern_id", nullable = false)
    private Long internId;

    @Column(name = "internship_id")
    private Long internshipId;

    @Enumerated(EnumType.STRING)
    @Column(name = "event", nullable = false, length = 40, columnDefinition = "nvarchar(40)")
    private InternshipEvent event;

    @Column(name = "details", length = 2000, columnDefinition = "nvarchar(2000)")
    private String details;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @PrePersist
    void prePersist() { if (createdAt == null) createdAt = OffsetDateTime.now(); }
}
