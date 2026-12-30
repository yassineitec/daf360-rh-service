package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

/** Maps [dbo].[late_rule_levels] (V173) — one level: it runs up to the next level's start. */
@Entity
@Table(name = "late_rule_levels")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class LateRuleLevel {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rule_id", nullable = false)
    private LateRule rule;

    /** First minute of lateness in this level (1 or more). */
    @Column(name = "from_minutes", nullable = false)
    private Integer fromMinutes;

    @Column(name = "label_fr", nullable = false, length = 60, columnDefinition = "nvarchar(60)")
    private String labelFr;

    @Column(name = "label_en", nullable = false, length = 60, columnDefinition = "nvarchar(60)")
    private String labelEn;

    /** AMBER | ORANGE | RED | PURPLE | BLUE | GREY — the screens own the actual colours. */
    @Column(name = "color", nullable = false, length = 16)
    private String color;

    /** Counted in « Nb retards ». */
    @Column(name = "counts_as_late", nullable = false)
    private Boolean countsAsLate;
}
