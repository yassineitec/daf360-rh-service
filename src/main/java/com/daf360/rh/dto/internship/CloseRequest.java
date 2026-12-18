package com.daf360.rh.dto.internship;

import java.util.List;

/** Clôture d'un stage (V1.1) : réponses au questionnaire RH applicable (vide s'il n'y en a pas). */
public record CloseRequest(List<AnswerRequest> answers) {}
