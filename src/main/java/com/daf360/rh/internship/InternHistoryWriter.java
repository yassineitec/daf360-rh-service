package com.daf360.rh.internship;

import com.daf360.rh.domain.InternshipHistory;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.repository.InternshipHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Trace des actions sur un dossier stagiaire (RG6). Détails tronqués à la taille de la colonne. */
@Component
@RequiredArgsConstructor
public class InternHistoryWriter {
    static final int MAX_DETAILS = 2000;
    private final InternshipHistoryRepository repo;

    public void write(Long internId, Long internshipId, InternshipEvent event, String details, Long actorId) {
        String d = details == null ? null : (details.length() > MAX_DETAILS ? details.substring(0, MAX_DETAILS - 1) + "…" : details);
        repo.save(InternshipHistory.builder().internId(internId).internshipId(internshipId)
                .event(event).details(d).actorUserId(actorId).build());
    }
}
