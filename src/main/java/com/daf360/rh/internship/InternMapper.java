package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.InternDocument;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipHistory;
import com.daf360.rh.dto.internship.InternDocumentDto;
import com.daf360.rh.dto.internship.InternDossierDto;
import com.daf360.rh.dto.internship.InternHistoryEntryDto;
import com.daf360.rh.dto.internship.InternshipDto;
import com.daf360.rh.repository.InternDocumentRepository;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipHistoryRepository;
import com.daf360.rh.repository.InternshipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Entités → DTO des écrans stages. Les libellés (utilisateurs, valeurs de liste, départements, pays)
 * sont résolus en UN appel par type de libellé (InternLookups), jamais une requête par ligne.
 */
@Component
@RequiredArgsConstructor
public class InternMapper {

    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternDocumentRepository documentRepo;
    private final InternshipHistoryRepository historyRepo;
    private final InternLookups lookups;
    private final InternshipClock clock;
    private final InternshipCurrency currency;

    public InternshipDto internship(Internship s, LocalDate today, Map<Long, String> users,
                                    Map<Long, String> lists, Map<Long, String> depts) {
        return new InternshipDto(s.getId(), s.getInternId(), s.getReference(), s.getTypeValueId(), lists.get(s.getTypeValueId()),
                s.getSubject(), s.getDepartmentId(), depts.get(s.getDepartmentId()), s.getSupervisorUserId(),
                users.get(s.getSupervisorUserId()), s.getStartDate(), s.getEndDate(), s.getActualEndDate(), s.effectiveEndDate(),
                s.getStipendAmount(), s.getStipendCurrency(), s.getComment(),
                InternshipStatusCalculator.of(s, today), s.getManualStatus(), s.getManualStatusReason(),
                users.get(s.getManualStatusBy()), s.getManualStatusAt(),
                Boolean.TRUE.equals(s.getClosed()), users.get(s.getClosedBy()), s.getClosedAt(),
                s.getHrAppraisal(), users.get(s.getHrAppraisalBy()), s.getHrAppraisalAt(),
                s.getSupervisorAppraisal(), users.get(s.getSupervisorAppraisalBy()), s.getSupervisorAppraisalAt(),
                users.get(s.getCreatedBy()), s.getCreatedAt());
    }

    public InternDocumentDto document(InternDocument d, Intern i, Map<Long, String> refs,
                                      Map<Long, String> lists, Map<Long, String> users) {
        return new InternDocumentDto(d.getId(), d.getInternId(), i == null ? null : i.getMatricule(),
                i == null ? null : i.fullName(), d.getInternshipId(),
                d.getInternshipId() == null ? null : refs.get(d.getInternshipId()), d.getTypeValueId(),
                lists.get(d.getTypeValueId()), d.getFileName(), d.getContentType(),
                d.getSizeBytes() == null ? 0L : d.getSizeBytes(), users.get(d.getUploadedBy()), d.getUploadedAt());
    }

    /** Dossier complet : identité, académique, stages (le plus récent d'abord), documents, historique. */
    public InternDossierDto dossier(Long internId) {
        Intern i = internRepo.findById(internId).orElseThrow(() -> InternAccess.notFound(internId));
        List<Internship> stages = internshipRepo.findByInternIdOrderByStartDateDescIdDesc(internId);
        List<InternDocument> docs = documentRepo.findByInternIdAndDeletedFalseOrderByUploadedAtDesc(internId);
        List<InternshipHistory> history = historyRepo.findByInternIdOrderByCreatedAtDescIdDesc(internId);

        Set<Long> userIds = new HashSet<>(Arrays.asList(i.getCreatedBy(), i.getUpdatedBy(), i.getArchivedBy()));
        Set<Long> valueIds = new HashSet<>(Arrays.asList(i.getSchoolValueId(), i.getStudyLevelValueId()));
        Set<Long> deptIds = new HashSet<>();
        for (Internship s : stages) {
            userIds.addAll(Arrays.asList(s.getCreatedBy(), s.getManualStatusBy(), s.getClosedBy(), s.getHrAppraisalBy(),
                    s.getSupervisorUserId(), s.getSupervisorAppraisalBy()));
            valueIds.add(s.getTypeValueId());
            deptIds.add(s.getDepartmentId());
        }
        docs.forEach(d -> { userIds.add(d.getUploadedBy()); valueIds.add(d.getTypeValueId()); });
        history.forEach(h -> userIds.add(h.getActorUserId()));
        userIds.remove(null);
        valueIds.remove(null);
        deptIds.remove(null);

        Map<Long, String> users = lookups.userNames(userIds);
        Map<Long, String> lists = lookups.listLabels(valueIds);
        Map<Long, String> depts = lookups.departmentLabels(deptIds);
        Map<Long, String> pays = lookups.paysNames(i.getPaysId() == null ? List.of() : List.of(i.getPaysId()));
        Map<Long, String> refs = stages.stream().collect(Collectors.toMap(Internship::getId, Internship::getReference, (a, b) -> a));
        LocalDate today = clock.today(i.getPaysId());

        List<InternshipDto> internships = stages.stream().map(s -> internship(s, today, users, lists, depts)).toList();
        List<InternDocumentDto> documents = docs.stream().map(d -> document(d, i, refs, lists, users)).toList();
        List<InternHistoryEntryDto> entries = history.stream().map(h -> new InternHistoryEntryDto(h.getId(),
                h.getInternshipId(), h.getInternshipId() == null ? null : refs.get(h.getInternshipId()), h.getEvent(),
                h.getDetails(), h.getActorUserId(), users.get(h.getActorUserId()), h.getCreatedAt())).toList();

        String schoolName = i.getSchoolValueId() != null ? lists.get(i.getSchoolValueId()) : i.getSchoolLabel();
        return new InternDossierDto(i.getId(), i.getMatricule(), i.getPaysId(), pays.get(i.getPaysId()), currency.of(i.getPaysId()),
                i.getLastName(), i.getFirstName(), i.getPhone(), i.getEmail(), i.getIdNumber(), i.getBirthDate(),
                i.getAddress(), i.getSchoolValueId(), i.getSchoolLabel(), schoolName, i.getSpecialty(),
                i.getStudyLevelValueId(), lists.get(i.getStudyLevelValueId()), i.getAcademicYear(),
                Boolean.TRUE.equals(i.getArchived()), i.getArchivedAt(), users.get(i.getArchivedBy()),
                users.get(i.getCreatedBy()), i.getCreatedAt(), users.get(i.getUpdatedBy()), i.getUpdatedAt(),
                internships, documents, entries);
    }
}
