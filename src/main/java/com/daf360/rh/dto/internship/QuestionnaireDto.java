package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.QuestionAudience;

import java.util.List;

/** Questionnaire applicable ; {@code setId} null = aucun (rien à remplir). */
public record QuestionnaireDto(Long setId, String label, QuestionAudience audience, List<QuestionDto> questions) {
    public static QuestionnaireDto none(QuestionAudience a) { return new QuestionnaireDto(null, null, a, List.of()); }
}
