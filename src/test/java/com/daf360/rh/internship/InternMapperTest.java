package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.dto.internship.InternDossierDto;
import com.daf360.rh.dto.internship.InternshipDto;
import com.daf360.rh.repository.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class InternMapperTest {
    InternRepository internRepo = mock(InternRepository.class);
    InternshipRepository internshipRepo = mock(InternshipRepository.class);
    InternDocumentRepository documentRepo = mock(InternDocumentRepository.class);
    InternshipHistoryRepository historyRepo = mock(InternshipHistoryRepository.class);
    InternLookups lookups = mock(InternLookups.class);
    InternshipClock clock = mock(InternshipClock.class);
    InternshipCurrency currency = mock(InternshipCurrency.class);
    InternMapper mapper = new InternMapper(internRepo, internshipRepo, documentRepo, historyRepo, lookups, clock, currency);

    @Test void dossier_internshipsCarryTheInternCountryZone() {
        Intern i = Intern.builder().id(5L).paysId(179L).archived(false).build();
        Internship s = Internship.builder().id(50L).internId(5L).reference("ST-TN-2026-001")
                .startDate(LocalDate.of(2027, 1, 4)).endDate(LocalDate.of(2027, 3, 31)).closed(false).build();
        when(internRepo.findById(5L)).thenReturn(Optional.of(i));
        when(internshipRepo.findByInternIdOrderByStartDateDescIdDesc(5L)).thenReturn(List.of(s));
        when(documentRepo.findByInternIdAndDeletedFalseOrderByUploadedAtDesc(5L)).thenReturn(List.of());
        when(historyRepo.findByInternIdOrderByCreatedAtDescIdDesc(5L)).thenReturn(List.of());
        when(lookups.userNames(any())).thenReturn(Map.of());
        when(lookups.listLabels(any())).thenReturn(Map.of());
        when(lookups.departmentLabels(any())).thenReturn(Map.of());
        when(lookups.paysNames(any())).thenReturn(Map.of());
        when(clock.today(179L)).thenReturn(LocalDate.of(2026, 12, 18));
        when(clock.zone(179L)).thenReturn(ZoneId.of("Africa/Tunis"));

        InternDossierDto d = mapper.dossier(5L);

        assertThat(d.internships()).extracting(InternshipDto::timeZone).containsExactly("Africa/Tunis");
    }
}
