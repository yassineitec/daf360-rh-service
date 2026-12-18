package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.QuestionKind;
import jakarta.persistence.*;
import lombok.*;

/** [dbo].[intern_questions] (V157) — une question ordonnée d'un questionnaire ; CHOICE : choix en JSON ["…","…"]. */
@Entity
@Table(name = "intern_questions")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternQuestion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "set_id", nullable = false)
    private Long setId;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;

    @Column(name = "label", nullable = false, length = 500, columnDefinition = "nvarchar(500)")
    private String label;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 12, columnDefinition = "nvarchar(12)")
    private QuestionKind kind;

    @Column(name = "choices", length = 2000, columnDefinition = "nvarchar(2000)")
    private String choices;

    @Builder.Default
    @Column(name = "required", nullable = false)
    private Boolean required = true;
}
