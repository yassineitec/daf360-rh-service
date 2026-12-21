package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.InternDocument;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipHistory;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.dto.internship.InternDocumentDto;
import com.daf360.rh.dto.internship.InternDossierDto;
import com.daf360.rh.dto.internship.InternHistoryEntryDto;
import com.daf360.rh.dto.internship.InternshipDto;
import com.daf360.rh.dto.internship.MyInternDto;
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
                                    Map<Long, String> lists, Map<Long, String> depts, String timeZone) {
        return new InternshipDto(s.getId(), s.getInternId(), s.getReference(), s.getTypeValueId(), get(lists, s.getTypeValueId()),
                s.getSubject(), s.getDepartmentId(), get(depts, s.getDepartmentId()), s.getSupervisorUserId(),
                get(users, s.getSupervisorUserId()), s.getStartDate(), s.getEndDate(), s.getActualEndDate(), s.effectiveEndDate(),
                s.getStipendAmount(), s.getStipendCurrency(), s.getComment(),
                InternshipStatusCalculator.of(s, today), s.getManualStatus(), s.getManualStatusReason(),
                get(users, s.getManualStatusBy()), s.getManualStatusAt(),
                Boolean.TRUE.equals(s.getClosed()), get(users, s.getClosedBy()), s.getClosedAt(),
                s.getHrAppraisal(), get(users, s.getHrAppraisalBy()), s.getHrAppraisalAt(),
                s.getSupervisorAppraisal(), get(users, s.getSupervisorAppraisalBy()), s.getSupervisorAppraisalAt(),
                get(users, s.getCreatedBy()), s.getCreatedAt(), timeZone);
    }

    public InternDocumentDto document(InternDocument d, Intern i, Map<Long, String> refs,
                                      Map<Long, String> lists, Map<Long, String> users) {
        return new InternDocumentDto(d.getId(), d.getInternId(), i == null ? null : i.getMatricule(),
                i == null ? null : i.fullName(), d.getInternshipId(),
                d.getInternshipId() == null ? null : get(refs, d.getInternshipId()), d.getTypeValueId(),
                get(lists, d.getTypeValueId()), d.getFileName(), d.getContentType(),
                d.getSizeBytes() == null ? 0L : d.getSizeBytes(), get(users, d.getUploadedBy()), d.getUploadedAt());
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
        java.time.ZoneId zone = clock.zone(i.getPaysId());
        String timeZone = zone == null ? null : zone.getId();

        List<InternshipDto> internships = stages.stream().map(s -> internship(s, today, users, lists, depts, timeZone)).toList();
        List<InternDocumentDto> documents = docs.stream().map(d -> document(d, i, refs, lists, users)).toList();
        List<InternHistoryEntryDto> entries = history.stream().map(h -> new InternHistoryEntryDto(h.getId(),
                h.getInternshipId(), h.getInternshipId() == null ? null : get(refs, h.getInternshipId()), h.getEvent(),
                h.getDetails(), h.getActorUserId(), get(users, h.getActorUserId()), h.getCreatedAt())).toList();

        String schoolName = i.getSchoolValueId() != null ? get(lists, i.getSchoolValueId()) : i.getSchoolLabel();
        return new InternDossierDto(i.getId(), i.getMatricule(), i.getPaysId(), get(pays, i.getPaysId()), currency.of(i.getPaysId()),
                i.getLastName(), i.getFirstName(), i.getPhone(), i.getEmail(), i.getIdNumber(), i.getBirthDate(),
                i.getAddress(), i.getSchoolValueId(), i.getSchoolLabel(), schoolName, i.getSpecialty(),
                i.getStudyLevelValueId(), get(lists, i.getStudyLevelValueId()), i.getAcademicYear(),
                Boolean.TRUE.equals(i.getArchived()), i.getArchivedAt(), get(users, i.getArchivedBy()),
                get(users, i.getCreatedBy()), i.getCreatedAt(), get(users, i.getUpdatedBy()), i.getUpdatedAt(),
                internships, documents, entries, i.getUserId(), lookups.profileIdOfUser(i.getUserId()));
    }

    /**
     * Self-Service encadrant : stagiaires chargés en lot, libellés en lots, statut Java avec la date du
     * jour du pays de chaque stagiaire. Appréciation modifiable tant que le dossier n'est pas archivé.
     */
    public List<MyInternDto> myInterns(List<Internship> list) { return myInterns(list, Map.of()); }

    /** {@code pending} : retours attendus par stage (InternMeetingService.pendingFeedbackCounts). */
    public List<MyInternDto> myInterns(List<Internship> list, Map<Long, Integer> pending) {
        if (list == null || list.isEmpty()) return List.of();
        Map<Long, Intern> interns = internRepo.findAllById(list.stream().map(Internship::getInternId).distinct().toList())
                .stream().collect(Collectors.toMap(Intern::getId, x -> x, (a, b) -> a));
        Set<Long> valueIds = new HashSet<>(), deptIds = new HashSet<>();
        for (Internship s : list) {
            valueIds.add(s.getTypeValueId());
            deptIds.add(s.getDepartmentId());
            Intern i = interns.get(s.getInternId());
            if (i != null) { valueIds.add(i.getSchoolValueId()); valueIds.add(i.getStudyLevelValueId()); }
        }
        valueIds.remove(null);
        deptIds.remove(null);
        Map<Long, String> lists = lookups.listLabels(valueIds);
        Map<Long, String> depts = lookups.departmentLabels(deptIds);
        Map<Long, LocalDate> todays = new HashMap<>();
        List<MyInternDto> out = new ArrayList<>();
        for (Internship s : list) {
            Intern i = interns.get(s.getInternId());
            if (i == null) continue;
            LocalDate today = todays.computeIfAbsent(i.getPaysId() == null ? -1L : i.getPaysId(), k -> clock.today(i.getPaysId()));
            boolean archived = Boolean.TRUE.equals(i.getArchived());
            out.add(new MyInternDto(s.getId(), s.getReference(), i.getId(), i.fullName(), i.getMatricule(),
                    i.getSchoolValueId() != null ? get(lists, i.getSchoolValueId()) : i.getSchoolLabel(), i.getSpecialty(),
                    get(lists, i.getStudyLevelValueId()), get(lists, s.getTypeValueId()), s.getSubject(),
                    get(depts, s.getDepartmentId()), s.getStartDate(), s.getEndDate(), s.getActualEndDate(),
                    InternshipStatusCalculator.of(s, today), s.getSupervisorAppraisal(), s.getSupervisorAppraisalAt(),
                    archived, !archived && s.getManualStatus() != InternshipManualStatus.CANCELLED,
                    pending == null ? 0 : pending.getOrDefault(s.getId(), 0)));
        }
        return out;
    }

    /** Null-safe label lookup (an absent id has no label; immutable maps refuse a null key). */
    private static <V> V get(Map<Long, V> map, Long id) { return id == null || map == null ? null : map.get(id); }
}
