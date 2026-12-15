package com.daf360.rh.dto.interview;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Everything the « compte rendu d'entretien » PDF prints for ONE PV, as read from the
 * interview, its panel, the PV and its answers. Raw values: formatting lives in
 * InterviewReportPdfFormatter.
 *
 * @param reportRank   1-based position of the PV among the interview's PVs, by submission date
 * @param scheduledAt  wall-clock time of the interview in the country's zone (as entered)
 * @param visio        a Teams link exists
 * @param result       PASS / FAIL once RH validated, else null
 * @param validatedOn  date of the RH decision in the country's zone, else null
 */
public record InterviewReportPdfSource(
        Long paysId,
        Long interviewId,
        int reportRank,
        String candidateName,
        String appliedPosition,
        String gradeLabel,
        String interviewTypeName,
        List<String> evaluatorNames,
        LocalDateTime scheduledAt,
        String location,
        boolean visio,
        String authorName,
        String summary,
        String opinion,
        List<InterviewAnswerDto> answers,
        String result,
        LocalDate validatedOn,
        String validationComment
) {}
