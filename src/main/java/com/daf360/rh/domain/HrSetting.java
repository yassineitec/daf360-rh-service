package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/** [dbo].[hr_settings] (V156) — paramètres RH globaux, clé / valeur. */
@Entity
@Table(name = "hr_settings")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class HrSetting {
    public static final String INTERNSHIP_UPCOMING_DAYS = "INTERNSHIP_UPCOMING_DAYS";
    /** « true » / « false » : création des réunions Teams pour les réunions de suivi des stages (défaut true). */
    public static final String INTERNSHIP_TEAMS_ENABLED = "INTERNSHIP_TEAMS_ENABLED";

    @Id
    @Column(name = "setting_key", length = 100, columnDefinition = "nvarchar(100)")
    private String key;

    @Column(name = "setting_value", nullable = false, length = 500, columnDefinition = "nvarchar(500)")
    private String value;

    @Column(name = "description", length = 500, columnDefinition = "nvarchar(500)")
    private String description;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() { updatedAt = OffsetDateTime.now(); }
}
