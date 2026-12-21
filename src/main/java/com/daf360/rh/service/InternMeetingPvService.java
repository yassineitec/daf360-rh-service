package com.daf360.rh.service;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.InternQuestionAnswer;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.domain.enums.MeetingStatus;
import com.daf360.rh.dto.interview.InterviewAnswerDto;
import com.daf360.rh.dto.interview.InterviewReportPdfSource;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.InternAccess;
import com.daf360.rh.internship.InternLookups;
import com.daf360.rh.internship.InternshipClock;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipMeetingRepository;
import com.daf360.rh.repository.InternshipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * « Compte rendu (PDF) » du PV d'une réunion de suivi de stage (V160) : même maquette que le PV d'entretien d'un candidat
 * (modèle Word ARX 03, maquette ENTRETIEN du pays, sinon le modèle intégré de pdf-service). Le PV = la synthèse de
 * l'encadrant, ses réponses au questionnaire « PV de réunion » puis, pour la réunion de clôture, au questionnaire encadrant.
 * Lecture seule : aucune validation RH (l'avis « Retenir / En attente / Non retenu » reste vide).
 */
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class InternMeetingPvService {

    private final InternshipMeetingRepository meetingRepo;
    private final InternshipRepository internshipRepo;
    private final InternRepository internRepo;
    private final InternAccess access;
    private final InternshipClock clock;
    private final InternLookups lookups;
    private final InternQuestionnaireService questionnaires;

    /** RH : lecture du module Stages + périmètre pays (hors périmètre = « n'existe pas »). */
    public InterviewReportPdfSource forHr(Long meetingId) {
        Ctx c = load(meetingId);
        if (!access.canRead()) throw InternAccess.forbidden();
        if (!access.inScope(c.intern().getPaysId())) throw InternMeetingService.meetingNotFound(meetingId);
        return source(c);
    }

    /** Encadrant : son stage seulement (sinon « n'existe pas »), aucune permission. */
    public InterviewReportPdfSource forSupervisor(Long meetingId, Long callerId) {
        Ctx c = load(meetingId);
        if (!Objects.equals(c.s().getSupervisorUserId(), callerId)) throw InternMeetingService.meetingNotFound(meetingId);
        return source(c);
    }

    record Ctx(InternshipMeeting m, Internship s, Intern intern) {}

    private Ctx load(Long meetingId) {
        InternshipMeeting m = meetingRepo.findById(meetingId).orElseThrow(() -> InternMeetingService.meetingNotFound(meetingId));
        Internship s = internshipRepo.findById(m.getInternshipId()).orElseThrow(() -> InternMeetingService.meetingNotFound(meetingId));
        Intern intern = internRepo.findById(s.getInternId()).orElseThrow(() -> InternMeetingService.meetingNotFound(meetingId));
        return new Ctx(m, s, intern);
    }

    private InterviewReportPdfSource source(Ctx c) {
        InternshipMeeting m = c.m();
        if (m.getStatus() == MeetingStatus.CANCELLED || m.getFeedbackAt() == null) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "PV pas encore rédigé pour cette réunion");
        }
        Internship s = c.s();
        Map<Long, String> users = lookups.userNames(new HashSet<>(Arrays.asList(s.getSupervisorUserId(), m.getFeedbackBy()))
                .stream().filter(Objects::nonNull).toList());
        String type = s.getTypeValueId() == null ? null : lookups.listLabels(List.of(s.getTypeValueId())).get(s.getTypeValueId());
        String dept = s.getDepartmentId() == null ? null : lookups.departmentLabels(List.of(s.getDepartmentId())).get(s.getDepartmentId());
        String position = "Stage" + (type == null || type.isBlank() ? "" : " " + type.trim())
                + (dept == null || dept.isBlank() ? "" : " — " + dept.trim());
        String supervisor = s.getSupervisorUserId() == null ? null : users.get(s.getSupervisorUserId());
        String name = (Objects.toString(c.intern().getFirstName(), "") + " " + Objects.toString(c.intern().getLastName(), "")).trim();
        return new InterviewReportPdfSource(
                c.intern().getPaysId(),
                m.getId(),
                m.getSeq() == null ? 1 : m.getSeq(),
                name,
                position,
                null,
                "Réunion de suivi n° " + m.getSeq() + (Boolean.TRUE.equals(m.getIsFinal()) ? " (clôture)" : "")
                        + (s.getReference() == null ? "" : " — " + s.getReference()),
                supervisor == null ? List.of() : List.of(supervisor),
                m.getStartAt().atZoneSameInstant(clock.zone(c.intern().getPaysId())).toLocalDateTime(),
                null,
                m.getJoinUrl() != null && !m.getJoinUrl().isBlank(),
                m.getFeedbackBy() == null ? null : users.get(m.getFeedbackBy()),
                m.getFeedbackText(),
                null,
                questionnaires.answersOfMeeting(m.getId()).stream().map(InternMeetingPvService::answer).toList(),
                null, null, null);
    }

    /** Une réponse de stage → la ligne du compte rendu : note sur 5, texte, ou choix (Oui / Non compris). */
    static InterviewAnswerDto answer(InternQuestionAnswer a) {
        String kind = a.getKind() == null ? "TEXT" : a.getKind().name();
        return switch (kind) {
            case "RATING_1_5" -> new InterviewAnswerDto(a.getQuestionId(), a.getQuestionLabel(), null, "RATING", 1, 5,
                    a.getSortOrder(), null, a.getAnswerNumber() == null ? null : BigDecimal.valueOf(a.getAnswerNumber()), null);
            case "YES_NO" -> new InterviewAnswerDto(a.getQuestionId(), a.getQuestionLabel(), null, "CHOICE", null, null,
                    a.getSortOrder(), null, null,
                    a.getAnswerNumber() == null ? List.of() : List.of(a.getAnswerNumber() == 1 ? "Oui" : "Non"));
            case "CHOICE" -> new InterviewAnswerDto(a.getQuestionId(), a.getQuestionLabel(), null, "CHOICE", null, null,
                    a.getSortOrder(), null, null,
                    a.getAnswerText() == null || a.getAnswerText().isBlank() ? List.of() : List.of(a.getAnswerText().trim()));
            default -> new InterviewAnswerDto(a.getQuestionId(), a.getQuestionLabel(), null, "TEXT", null, null,
                    a.getSortOrder(), a.getAnswerText(), null, null);
        };
    }
}
