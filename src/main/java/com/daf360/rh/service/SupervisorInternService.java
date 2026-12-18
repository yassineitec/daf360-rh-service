package com.daf360.rh.service;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.dto.internship.MyInternDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.InternHistoryWriter;
import com.daf360.rh.internship.InternMapper;
import com.daf360.rh.internship.InternRules;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;

/**
 * Self-Service › « Mes stagiaires » (design décision 2) : l'encadrant voit ses stages en lecture seule et
 * saisit l'appréciation encadrant. Aucune permission : l'affectation comme encadrant suffit, et un stage
 * encadré par quelqu'un d'autre « n'existe pas » (404). Dossier archivé : appréciation non modifiable.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class SupervisorInternService {

    private final InternshipRepository internshipRepo;
    private final InternRepository internRepo;
    private final InternHistoryWriter history;
    private final InternMapper mapper;
    private final InternMeetingService meetings;

    @Transactional(readOnly = true)
    public List<MyInternDto> list(Long callerId) {
        List<Internship> mine = internshipRepo.findBySupervisorUserIdOrderByStartDateDescIdDesc(callerId);
        return mapper.myInterns(mine, meetings.pendingFeedbackCounts(mine));
    }

    @Transactional(readOnly = true)
    public MyInternDto detail(Long internshipId, Long callerId) {
        Internship s = internshipRepo.findById(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> notFound(internshipId));
        return first(mapper.myInterns(List.of(s), meetings.pendingFeedbackCounts(List.of(s))), internshipId);
    }

    public MyInternDto saveAppraisal(Long internshipId, String text, Long callerId) {
        // Même ordre que les écritures RH : stagiaire verrouillé, puis stage verrouillé (chargé ici pour la
        // première fois : instance fraîche). Archivage et annulation sont relus sous verrou.
        Long internId = internshipRepo.findInternIdById(internshipId).orElseThrow(() -> notFound(internshipId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> notFound(internshipId));
        Internship s = internshipRepo.findByIdForUpdate(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> notFound(internshipId));
        if (Boolean.TRUE.equals(intern.getArchived())) {
            throw new AppException(ErrorCode.INTERN_ARCHIVED, "Dossier archivé : l'appréciation n'est plus modifiable");
        }
        if (s.getManualStatus() == InternshipManualStatus.CANCELLED) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Stage annulé : l'appréciation n'est plus modifiable");
        }
        String t = InternRules.appraisal(text);
        s.setSupervisorAppraisal(t);
        s.setSupervisorAppraisalBy(t == null ? null : callerId);
        s.setSupervisorAppraisalAt(t == null ? null : OffsetDateTime.now());
        s.setUpdatedBy(callerId);
        s.setUpdatedAt(OffsetDateTime.now());
        internshipRepo.save(s);
        history.write(intern.getId(), s.getId(), InternshipEvent.SUPERVISOR_APPRAISAL,
                t == null ? "Appréciation encadrant effacée" : "Appréciation encadrant saisie", callerId);
        return first(mapper.myInterns(List.of(s), meetings.pendingFeedbackCounts(List.of(s))), internshipId);
    }

    private static MyInternDto first(List<MyInternDto> list, Long internshipId) {
        if (list.isEmpty()) throw notFound(internshipId);
        return list.get(0);
    }

    private static AppException notFound(Long id) {
        return new AppException(ErrorCode.INTERNSHIP_NOT_FOUND, "Stage introuvable : id=" + id);
    }
}
