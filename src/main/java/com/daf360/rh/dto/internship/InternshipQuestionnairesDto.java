package com.daf360.rh.dto.internship;

import java.util.List;

/** Réponses aux questionnaires d'un stage : encadrant (réunion de clôture) puis RH (clôture). */
public record InternshipQuestionnairesDto(List<AnswerDto> supervisor, List<AnswerDto> hr) {}
