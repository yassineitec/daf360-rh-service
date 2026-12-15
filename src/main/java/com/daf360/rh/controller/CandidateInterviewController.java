package com.daf360.rh.controller;

import com.daf360.rh.dto.interview.AssignedInterviewDto;
import com.daf360.rh.dto.interview.CandidateInterviewDto;
import com.daf360.rh.dto.interview.InterviewQuestionDto;
import com.daf360.rh.dto.interview.SubmitInterviewReportRequest;
import com.daf360.rh.dto.interview.ValidateInterviewRequest;
import com.daf360.rh.dto.interview.CreateInterviewRequest;
import com.daf360.rh.dto.interview.MyInterviewEventDto;
import com.daf360.rh.dto.interview.UpdateInterviewRequest;
import com.daf360.rh.dto.interview.UserPickerDto;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;
import com.daf360.rh.service.CandidateInterviewService;
import com.daf360.rh.service.pdf.PdfDocumentService;
import com.daf360.rh.service.pdf.PdfGenerationException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class CandidateInterviewController {

    private final CandidateInterviewService service;
    private final PdfDocumentService pdfDocumentService;

    @GetMapping("/api/hr/interviews/users")
    public List<UserPickerDto> interviewUsers(@RequestParam Long paysId) {
        return service.listInterviewUsers(paysId);
    }

    @GetMapping("/api/hr/candidates/{candidateId}/interviews")
    public List<CandidateInterviewDto> list(@PathVariable Long candidateId) {
        return service.listByCandidate(candidateId);
    }

    /**
     * Interviews assigned to the current user (as interviewer) in a date range,
     * as calendar events — feeds the shell home calendar. from/to = ISO dates.
     */
    @GetMapping("/api/hr/interviews/my")
    public List<MyInterviewEventDto> myInterviews(@RequestParam String from,
                                                  @RequestParam String to,
                                                  Authentication auth) {
        return service.listMyInterviews(actorId(auth), from, to);
    }

    /** « Mes entretiens » — every interview the caller sits on, with their PV state (V132). */
    @GetMapping("/api/hr/interviews/assigned")
    public List<AssignedInterviewDto> assigned(Authentication auth) {
        return service.listAssigned(actorId(auth));
    }

    /** A panel member files or rewrites their PV (V132). No permission: the panel is the right. */
    @PutMapping("/api/hr/candidates/{candidateId}/interviews/{interviewId}/report")
    public CandidateInterviewDto submitReport(@PathVariable Long candidateId,
                                              @PathVariable Long interviewId,
                                              @Valid @RequestBody SubmitInterviewReportRequest req,
                                              Authentication auth) {
        return service.submitReport(interviewId, req, actorId(auth));
    }

    /** The questionnaire of this interview's type, answered in the PV (V135). */
    @GetMapping("/api/hr/candidates/{candidateId}/interviews/{interviewId}/questions")
    public List<InterviewQuestionDto> questionnaire(@PathVariable Long candidateId,
                                                    @PathVariable Long interviewId) {
        return service.questionnaireFor(candidateId, interviewId);
    }

    /** « Compte rendu d'entretien » PDF of one PV (Word model 03): its author, or an RH reader. */
    @GetMapping("/api/hr/candidates/{candidateId}/interviews/{interviewId}/reports/{reportId}/pdf")
    public ResponseEntity<?> reportPdf(@PathVariable Long candidateId,
                                       @PathVariable Long interviewId,
                                       @PathVariable Long reportId) {
        InterviewReportPdfSource source = service.reportPdfSource(candidateId, interviewId, reportId);
        try {
            byte[] pdf = pdfDocumentService.generateInterviewReportPdf(source);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_PDF)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"compte-rendu-entretien-"
                            + interviewId + "-" + source.reportRank() + ".pdf\"")
                    .body(pdf);
        } catch (PdfGenerationException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
        }
    }

    /** RH decides PASS / FAIL after reading the PVs (V132, RH_VALIDATE_INTERVIEW). */
    @PostMapping("/api/hr/candidates/{candidateId}/interviews/{interviewId}/validate")
    public CandidateInterviewDto validate(@PathVariable Long candidateId,
                                          @PathVariable Long interviewId,
                                          @Valid @RequestBody ValidateInterviewRequest req,
                                          Authentication auth) {
        return service.validate(interviewId, req, actorId(auth));
    }

    @PostMapping("/api/hr/candidates/{candidateId}/interviews")
    @ResponseStatus(HttpStatus.CREATED)
    public CandidateInterviewDto create(@PathVariable Long candidateId,
                                        @Valid @RequestBody CreateInterviewRequest req,
                                        Authentication auth) {
        return service.create(candidateId, req, actorId(auth));
    }

    @PutMapping("/api/hr/candidates/{candidateId}/interviews/{interviewId}")
    public CandidateInterviewDto update(@PathVariable Long candidateId,
                                        @PathVariable Long interviewId,
                                        @Valid @RequestBody UpdateInterviewRequest req,
                                        Authentication auth) {
        return service.update(interviewId, req, actorId(auth));
    }

    /** JWT sub = String.valueOf(userId). Null-safe: request may arrive without a valid token. */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getName() == null) return null;
        try {
            return Long.valueOf(auth.getName());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
