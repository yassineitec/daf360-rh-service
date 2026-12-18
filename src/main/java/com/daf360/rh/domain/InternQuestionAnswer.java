package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.QuestionAudience;
import com.daf360.rh.domain.enums.QuestionKind;
import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/**
 * [dbo].[intern_question_answers] (V157) — une réponse à un questionnaire de stage. Libellé, type et ordre de la question
 * sont COPIÉS : supprimer la question (question_id mis à NULL par la clé étrangère) garde la réponse lisible.
 * TEXT / CHOICE → answer_text ; RATING_1_5 → answer_number 1..5 ; YES_NO → answer_number 1 / 0.
 */
@Entity
@Table(name = "intern_question_answers")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternQuestionAnswer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "internship_id", nullable = false)
    private Long internshipId;

    @Enumerated(EnumType.STRING)
    @Column(name = "audience", nullable = false, length = 12, columnDefinition = "nvarchar(12)")
    private QuestionAudience audience;

    /** Réunion de clôture (questionnaire encadrant) ; null pour le questionnaire RH. */
    @Column(name = "meeting_id")
    private Long meetingId;

    @Column(name = "question_id")
    private Long questionId;

    @Column(name = "question_label", nullable = false, length = 500, columnDefinition = "nvarchar(500)")
    private String questionLabel;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 12, columnDefinition = "nvarchar(12)")
    private QuestionKind kind;

    @Column(name = "sort_order", nullable = false)
    private Integer sortOrder;

    @Column(name = "answer_text", length = 2000, columnDefinition = "nvarchar(2000)")
    private String answerText;

    @Column(name = "answer_number")
    private Integer answerNumber;

    @Column(name = "answered_by", nullable = false)
    private Long answeredBy;

    @Column(name = "answered_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime answeredAt;

    @PrePersist
    void prePersist() { if (answeredAt == null) answeredAt = OffsetDateTime.now(); }
}
