package com.daf360.rh.service;

import com.daf360.rh.dto.internship.CreateInternRequest;
import com.daf360.rh.dto.internship.InternDossierDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class InternCreationServiceTest {

    private final InternshipService internships = mock(InternshipService.class);
    private final InternProfileService profiles = mock(InternProfileService.class);
    private final InternCreationService service = new InternCreationService(internships, profiles);

    private InternDossierDto dossier(long id) {
        InternDossierDto d = mock(InternDossierDto.class);
        when(d.id()).thenReturn(id);
        return d;
    }

    @Test
    void withoutWorkEmail_noProfile() {
        InternDossierDto d = dossier(7);
        when(internships.create(any(), anyLong())).thenReturn(d);
        assertThat(service.create(new CreateInternRequest(null, null, "  "), 1L)).isSameAs(d);
        assertThat(service.create(new CreateInternRequest(null, null), 1L)).isSameAs(d);
        verifyNoInteractions(profiles);
    }

    @Test
    void withWorkEmail_profileCreatedOnTheNewDossier() {
        InternDossierDto d = dossier(7);
        InternDossierDto withProfile = dossier(7);
        when(internships.create(any(), anyLong())).thenReturn(d);
        when(profiles.createProfile(7L, "a.b@itec.tn", 1L)).thenReturn(withProfile);
        assertThat(service.create(new CreateInternRequest(null, null, "a.b@itec.tn"), 1L)).isSameAs(withProfile);
    }

    @Test
    void profileRefused_errorPropagates_soTheTransactionRollsBack() {
        InternDossierDto d = dossier(7);
        when(internships.create(any(), anyLong())).thenReturn(d);
        when(profiles.createProfile(anyLong(), anyString(), anyLong()))
                .thenThrow(new AppException(ErrorCode.IT_EMAIL_ALREADY_IN_USE, "pris"));
        assertThatThrownBy(() -> service.create(new CreateInternRequest(null, null, "pris@itec.tn"), 1L))
                .isInstanceOf(AppException.class);
    }
}
