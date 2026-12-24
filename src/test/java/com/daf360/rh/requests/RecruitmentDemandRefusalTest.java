package com.daf360.rh.requests;

import com.daf360.rh.domain.RecruitmentDemand;
import com.daf360.rh.domain.enums.RecruitmentDemandStatus;
import com.daf360.rh.dto.recruitment.ReviewRecruitmentDemandRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.repository.RecruitmentDemandRepository;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.AuditService;
import com.daf360.rh.service.RecruitmentDemandService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Refusing a hiring request needs a reason: without one, nothing is saved. */
@ExtendWith(MockitoExtension.class)
class RecruitmentDemandRefusalTest {

    @Mock RecruitmentDemandRepository demandRepo;
    @Mock AuditService  auditService;
    @Mock TenantService tenantService;
    @InjectMocks RecruitmentDemandService service;

    @Test
    void refusalWithoutReason_isRejected() {
        RecruitmentDemand d = RecruitmentDemand.builder().id(3L).paysId(1L).createdByUserId(100L)
                .statut(RecruitmentDemandStatus.EN_ATTENTE).build();
        when(demandRepo.findById(3L)).thenReturn(Optional.of(d));
        lenient().when(tenantService.allows(any())).thenReturn(true);
        lenient().when(tenantService.getPaysScope()).thenReturn(
                new com.daf360.rh.security.PaysScopeContext.Scope(true, java.util.Set.of()));

        ReviewRecruitmentDemandRequest request = new ReviewRecruitmentDemandRequest();
        request.setApproved(false);
        request.setComment("   ");
        assertThatThrownBy(() -> service.review(3L, request, 200L))
                .isInstanceOf(AppException.class).hasMessageContaining("motif du refus");
        assertThat(d.getStatut()).isEqualTo(RecruitmentDemandStatus.EN_ATTENTE);
        verify(demandRepo, never()).save(any());
        verifyNoInteractions(auditService);
    }
}
