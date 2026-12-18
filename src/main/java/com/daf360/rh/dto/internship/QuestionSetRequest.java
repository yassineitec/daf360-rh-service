package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.QuestionAudience;

import java.util.List;

/** Jeu de questions (administration) : public, type de stage (null = tous), département (null = tous). */
public record QuestionSetRequest(QuestionAudience audience, Long typeId, Long departmentId, String label, Boolean active,
                                 List<QuestionRequest> questions) {}
