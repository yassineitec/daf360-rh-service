package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/**
 * Maps [dbo].[mission_changes] in DAF360_HR (V155) — field-by-field trail of a mission
 * (RG02, RG10): who, when, old value, new value. One row per field actually changed; the
 * creation itself is not recorded here (it is in {@link MissionStatusHistory}).
 */
@Entity
@Table(name = "mission_changes")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MissionChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mission_id", nullable = false)
    private Long missionId;

    @Column(name = "field", nullable = false, length = 50, columnDefinition = "nvarchar(50)")
    private String field;

    @Column(name = "old_value", length = 1000, columnDefinition = "nvarchar(1000)")
    private String oldValue;

    @Column(name = "new_value", length = 1000, columnDefinition = "nvarchar(1000)")
    private String newValue;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @PrePersist
    protected void prePersist() {
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }
}
