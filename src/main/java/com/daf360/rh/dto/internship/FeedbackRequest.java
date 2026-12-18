package com.daf360.rh.dto.internship;

import java.util.List;

/** Retour de l'encadrant sur une réunion terminée ; réponses au questionnaire encadrant pour la réunion de clôture. */
public record FeedbackRequest(String text, List<AnswerRequest> answers) {}
