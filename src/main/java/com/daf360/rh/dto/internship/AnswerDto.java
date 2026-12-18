package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.QuestionKind;

import java.time.OffsetDateTime;

public record AnswerDto(Long questionId, String questionLabel, QuestionKind kind, int order, String text, Integer number,
                        Long meetingId, String answeredByName, OffsetDateTime answeredAt) {}
