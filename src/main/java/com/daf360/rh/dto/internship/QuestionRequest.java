package com.daf360.rh.dto.internship;

import com.daf360.rh.domain.enums.QuestionKind;

import java.util.List;

public record QuestionRequest(String label, QuestionKind kind, List<String> choices, Boolean required) {}
