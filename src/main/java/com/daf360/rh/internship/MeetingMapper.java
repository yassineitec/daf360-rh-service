package com.daf360.rh.internship;

import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.domain.enums.MeetingStatus;
import com.daf360.rh.dto.internship.AnswerDto;
import com.daf360.rh.dto.internship.MeetingDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;

/** Réunions de suivi → MeetingDto (même DTO pour le RH et l'encadrant) ; un seul lot de noms d'utilisateurs. */
@Component
@RequiredArgsConstructor
public class MeetingMapper {

    private final InternLookups lookups;

    public List<MeetingDto> toDtos(List<InternshipMeeting> all, LocalDate internshipEnd, ZoneId zone, Instant now) {
        return toDtos(all, internshipEnd, zone, now, false, Map.of());
    }

    /** {@code questionnaireMissing} : le questionnaire encadrant du stage est dû et pas rempli (réunion de clôture terminée). */
    public List<MeetingDto> toDtos(List<InternshipMeeting> all, LocalDate internshipEnd, ZoneId zone, Instant now,
                                   boolean questionnaireMissing) {
        return toDtos(all, internshipEnd, zone, now, questionnaireMissing, Map.of());
    }

    /** {@code pvAnswers} : réponses « PV de réunion » par réunion (InternQuestionnaireService.meetingPvAnswers). */
    public List<MeetingDto> toDtos(List<InternshipMeeting> all, LocalDate internshipEnd, ZoneId zone, Instant now,
                                   boolean questionnaireMissing, Map<Long, List<AnswerDto>> pvAnswers) {
        if (all == null || all.isEmpty()) return List.of();
        Set<Long> ids = new HashSet<>();
        for (InternshipMeeting m : all) {
            Collections.addAll(ids, m.getOrganizerUserId(), m.getPostponedBy(), m.getCancelledBy(), m.getFeedbackBy());
        }
        ids.remove(null);
        Map<Long, String> names = ids.isEmpty() ? Map.of() : lookups.userNames(ids);
        List<MeetingDto> out = new ArrayList<>(all.size());
        for (InternshipMeeting m : all) {
            MeetingStatus status = MeetingRules.effectiveStatus(m, now);
            boolean upcoming = MeetingRules.upcoming(m, now);
            OffsetDateTime limit = upcoming && internshipEnd != null ? MeetingRules.postponeLimit(m, all, internshipEnd, zone) : null;
            out.add(new MeetingDto(m.getId(), m.getInternshipId(), m.getSeq() == null ? 0 : m.getSeq(), m.getStartAt(), m.getEndAt(),
                    m.durationMinutes(), Boolean.TRUE.equals(m.getIsFinal()), status, m.getOrganizerUserId(),
                    get(names, m.getOrganizerUserId()), m.getJoinUrl(), m.getSyncStatus(), m.getSyncError(),
                    m.getPostponedFrom(), m.getPostponeReason(), get(names, m.getPostponedBy()), m.getPostponedAt(),
                    m.getCancelReason(), get(names, m.getCancelledBy()), m.getCancelledAt(),
                    m.getFeedbackText(), get(names, m.getFeedbackBy()), m.getFeedbackAt(),
                    m.getReminderCount() == null ? 0 : m.getReminderCount(), m.getLastReminderAt(),
                    upcoming, status == MeetingStatus.DONE && m.getFeedbackAt() == null, limit, zone.getId(),
                    upcoming ? MeetingRules.postponeLowerBound(m, all) : null,
                    questionnaireMissing && Boolean.TRUE.equals(m.getIsFinal()) && status == MeetingStatus.DONE,
                    pvAnswers.getOrDefault(m.getId(), List.of())));
        }
        return out;
    }

    private static String get(Map<Long, String> names, Long id) { return id == null ? null : names.get(id); }
}
