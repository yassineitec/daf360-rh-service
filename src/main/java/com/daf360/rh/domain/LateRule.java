package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps [dbo].[late_rules] (V173, V174) — how one working-time regime names late
 * arrivals over one period. The regime carries the country.
 *
 * Two rules of a regime never cover the same day (LateRuleService checks it). A day no rule
 * covers uses {@link com.daf360.rh.service.LateRuleService#DEFAULT_LEVELS}.
 */
@Entity
@Table(name = "late_rules")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class LateRule {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "regime_id", nullable = false)
    private Long regimeId;

    @Column(name = "effective_from", nullable = false)
    private LocalDate effectiveFrom;

    /** Last day of the rule; null = no end. */
    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @OneToMany(mappedBy = "rule", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("fromMinutes ASC")
    @Builder.Default
    private List<LateRuleLevel> levels = new ArrayList<>();

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false, columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime createdAt;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", columnDefinition = "datetimeoffset(6)")
    private OffsetDateTime updatedAt;

    public boolean covers(LocalDate day) {
        return !day.isBefore(effectiveFrom) && (effectiveTo == null || !day.isAfter(effectiveTo));
    }
}
