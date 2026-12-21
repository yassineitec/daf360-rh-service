package com.daf360.rh.dto.internship;

import java.util.List;

/**
 * PV de l'encadrant sur une réunion terminée : synthèse ({@code text}), réponses au questionnaire « PV de réunion »
 * ({@code pvAnswers}, chaque réunion) et, pour la réunion de clôture, au questionnaire encadrant ({@code answers}).
 */
public record FeedbackRequest(String text, List<AnswerRequest> answers, List<AnswerRequest> pvAnswers) {
    public FeedbackRequest(String text, List<AnswerRequest> answers) { this(text, answers, null); }
}
