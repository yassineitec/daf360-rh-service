package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.QuestionAudience;
import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/**
 * [dbo].[intern_question_sets] (V157) — un questionnaire configurable (Administration › Stages) pour un public
 * (encadrant / RH), un type de stage (null = tous) et un département (null = tous). Un seul jeu ACTIF par combinaison
 * (index unique filtré UX_InternQuestionSets_Active).
 */
@Entity
@Table(name = "intern_question_sets")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternQuestionSet {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "audience", nullable = false, length = 12, columnDefinition = "nvarchar(12)")
    private QuestionAudience audience;

    @Column(name = "type_value_id")
    private Long typeValueId;

    @Column(name = "department_id")
    private Long departmentId;

    @Column(name = "label", nullable = false, length = 255, columnDefinition = "nvarchar(255)")
    private String label;

    @Builder.Default
    @Column(name = "active", nullable = false)
    private Boolean active = true;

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
}
