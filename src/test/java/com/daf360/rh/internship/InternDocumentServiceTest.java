package com.daf360.rh.internship;

import com.daf360.rh.domain.Intern;
import com.daf360.rh.domain.InternDocument;
import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.InternshipHistory;
import com.daf360.rh.domain.enums.InternshipEvent;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.lists.ConfigurableListType;
import com.daf360.rh.lists.ConfigurableListTypeRepository;
import com.daf360.rh.lists.ConfigurableListValue;
import com.daf360.rh.lists.ConfigurableListValueRepository;
import com.daf360.rh.repository.InternDocumentRepository;
import com.daf360.rh.repository.InternRepository;
import com.daf360.rh.repository.InternshipHistoryRepository;
import com.daf360.rh.repository.InternshipRepository;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.InternDocumentService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InternDocumentServiceTest {
    static final long TN = 179L, EG = 53L, ME = 10L, DOC_TYPE_LIST = 4L;

    InternDocumentRepository docRepo = mock(InternDocumentRepository.class);
    InternRepository internRepo = mock(InternRepository.class);
    InternshipRepository internshipRepo = mock(InternshipRepository.class);
    InternDocumentStore store = mock(InternDocumentStore.class);
    TenantService tenantService = mock(TenantService.class);
    InternAccess access = new InternAccess(tenantService);
    ConfigurableListTypeRepository listTypeRepo = mock(ConfigurableListTypeRepository.class);
    ConfigurableListValueRepository listValueRepo = mock(ConfigurableListValueRepository.class);
    InternshipHistoryRepository historyRepo = mock(InternshipHistoryRepository.class);
    InternHistoryWriter history = new InternHistoryWriter(historyRepo);
    InternMapper mapper = mock(InternMapper.class);
    InternLookups lookups = mock(InternLookups.class);
    InternDocumentMirror mirror = mock(InternDocumentMirror.class);
    InternDocumentService service = new InternDocumentService(docRepo, internRepo, internshipRepo, store, access,
            listTypeRepo, listValueRepo, history, mapper, lookups, mirror);

    Intern tn, eg, archived;
    MockMultipartFile file = new MockMultipartFile("file", "cv.pdf", "application/pdf", new byte[]{'%', 'P', 'D', 'F'});

    @BeforeEach void setUp() {
        as("RH_MANAGE_INTERNS");
        when(tenantService.allows(TN)).thenReturn(true);
        when(tenantService.allows(EG)).thenReturn(false);
        tn = Intern.builder().id(5L).paysId(TN).archived(false).build();
        eg = Intern.builder().id(6L).paysId(EG).archived(false).build();
        archived = Intern.builder().id(7L).paysId(TN).archived(true).build();
        for (Intern i : new Intern[]{tn, eg, archived}) {
            when(internRepo.findByIdForUpdate(i.getId())).thenReturn(Optional.of(i));
            when(internRepo.findById(i.getId())).thenReturn(Optional.of(i));
        }
        when(listTypeRepo.findByCode("INTERN_DOCUMENT_TYPE")).thenReturn(Optional.of(ConfigurableListType.builder().id(DOC_TYPE_LIST).build()));
        when(listValueRepo.findById(40L)).thenReturn(Optional.of(ConfigurableListValue.builder().id(40L).listTypeId(DOC_TYPE_LIST).isActive(true).build()));
        when(listValueRepo.findById(41L)).thenReturn(Optional.of(ConfigurableListValue.builder().id(41L).listTypeId(2L).isActive(true).build()));
        when(lookups.listLabels(any())).thenReturn(Map.of(40L, "CV"));
        when(store.save(eq(5L), any())).thenReturn(new InternDocumentStore.Stored("interns/5/u.pdf", "cv.pdf", "application/pdf", 4));
        when(docRepo.save(any())).thenAnswer(inv -> { InternDocument d = inv.getArgument(0); if (d.getId() == null) d.setId(900L); return d; });
        when(internshipRepo.findById(50L)).thenReturn(Optional.of(Internship.builder().id(50L).internId(5L).reference("ST-2026-0001").build()));
        when(internshipRepo.findById(60L)).thenReturn(Optional.of(Internship.builder().id(60L).internId(8L).reference("ST-2026-0009").build()));
    }

    @AfterEach void tearDown() { SecurityContextHolder.clearContext(); }

    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }

    static void fails(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(code);
    }
    static void fails(ThrowingCallable call, ErrorCode code, String fragment) {
        assertThatThrownBy(call).isInstanceOf(AppException.class).hasMessageContaining(fragment)
                .extracting("errorCode").isEqualTo(code);
    }

    InternshipHistory lastEvent() {
        ArgumentCaptor<InternshipHistory> c = ArgumentCaptor.forClass(InternshipHistory.class);
        verify(historyRepo, atLeastOnce()).save(c.capture());
        return c.getValue();
    }

    // ── upload ──
    @Test void upload_withoutManage_isForbidden() {
        as("RH_VIEW_INTERNS", "RH_DELETE_INTERN_DOCUMENTS");
        fails(() -> service.upload(5L, 40L, null, file, ME), ErrorCode.FORBIDDEN);
        verify(store, never()).save(any(), any());
    }

    @Test void upload_otherCountry_is404() {
        fails(() -> service.upload(6L, 40L, null, file, ME), ErrorCode.INTERN_NOT_FOUND);
    }

    @Test void upload_archived_isReadOnly() {
        fails(() -> service.upload(7L, 40L, null, file, ME), ErrorCode.INTERN_ARCHIVED);
    }

    @Test void upload_unknownType() {
        fails(() -> service.upload(5L, 41L, null, file, ME), ErrorCode.INTERN_DOCUMENT_INVALID, "Type de document inconnu");
        fails(() -> service.upload(5L, 999L, null, file, ME), ErrorCode.INTERN_DOCUMENT_INVALID, "Type de document inconnu");
        fails(() -> service.upload(5L, null, null, file, ME), ErrorCode.INTERN_DOCUMENT_INVALID, "Type de document obligatoire");
        verify(store, never()).save(any(), any());
    }

    @Test void upload_inactiveType_isRefused() {
        when(listValueRepo.findById(42L)).thenReturn(Optional.of(ConfigurableListValue.builder().id(42L).listTypeId(DOC_TYPE_LIST).isActive(false).build()));
        fails(() -> service.upload(5L, 42L, null, file, ME), ErrorCode.INTERN_DOCUMENT_INVALID, "désactivé");
    }

    @Test void upload_internshipOfAnotherIntern_isRefused() {
        fails(() -> service.upload(5L, 40L, 60L, file, ME), ErrorCode.INTERN_DOCUMENT_INVALID, "Ce stage n'appartient pas à ce stagiaire");
        fails(() -> service.upload(5L, 40L, 61L, file, ME), ErrorCode.INTERN_DOCUMENT_INVALID, "Ce stage n'appartient pas à ce stagiaire");
    }

    @Test void upload_success_recordsTheRowAndTheEvent() {
        service.upload(5L, 40L, 50L, file, ME);
        ArgumentCaptor<InternDocument> c = ArgumentCaptor.forClass(InternDocument.class);
        verify(docRepo).save(c.capture());
        InternDocument d = c.getValue();
        assertThat(d.getInternId()).isEqualTo(5L);
        assertThat(d.getInternshipId()).isEqualTo(50L);
        assertThat(d.getTypeValueId()).isEqualTo(40L);
        assertThat(d.getSizeBytes()).isEqualTo(4L);
        assertThat(d.getContentType()).isEqualTo("application/pdf");
        assertThat(d.getStoragePath()).isEqualTo("interns/5/u.pdf");
        assertThat(d.getUploadedBy()).isEqualTo(ME);
        InternshipHistory h = lastEvent();
        assertThat(h.getEvent()).isEqualTo(InternshipEvent.DOCUMENT_ADDED);
        assertThat(h.getDetails()).isEqualTo("CV — cv.pdf");
        assertThat(h.getInternshipId()).isEqualTo(50L);
        verify(mapper).document(eq(d), eq(tn), any(), any(), any());
    }

    // ── delete ──
    InternDocument doc(long id, long internId, boolean deleted) {
        InternDocument d = InternDocument.builder().id(id).internId(internId).typeValueId(40L).fileName("cv.pdf")
                .contentType("application/pdf").sizeBytes(4L).storagePath("interns/" + internId + "/u.pdf").deleted(deleted).build();
        when(docRepo.findById(id)).thenReturn(Optional.of(d));
        when(docRepo.findInternIdById(id)).thenReturn(Optional.of(internId));
        when(docRepo.findByIdForUpdate(id)).thenReturn(Optional.of(d));
        return d;
    }

    @Test void delete_withoutTheCode_isForbidden_evenWithManage() {
        doc(900L, 5L, false);
        fails(() -> service.delete(900L, ME), ErrorCode.FORBIDDEN);
        verify(store, never()).delete(any());
    }

    @Test void delete_alreadyDeleted_is404() {
        as("RH_DELETE_INTERN_DOCUMENTS");
        doc(901L, 5L, true);
        fails(() -> service.delete(901L, ME), ErrorCode.INTERN_DOCUMENT_NOT_FOUND);
        when(docRepo.findInternIdById(902L)).thenReturn(Optional.empty());
        fails(() -> service.delete(902L, ME), ErrorCode.INTERN_DOCUMENT_NOT_FOUND);
    }

    @Test void delete_archived_isReadOnly() {
        as("RH_DELETE_INTERN_DOCUMENTS");
        doc(903L, 7L, false);
        fails(() -> service.delete(903L, ME), ErrorCode.INTERN_ARCHIVED);
    }

    @Test void delete_success() {
        as("RH_DELETE_INTERN_DOCUMENTS");
        InternDocument d = doc(900L, 5L, false);
        service.delete(900L, ME);
        assertThat(d.getDeleted()).isTrue();
        assertThat(d.getDeletedBy()).isEqualTo(ME);
        assertThat(d.getDeletedAt()).isNotNull();
        verify(store).delete("interns/5/u.pdf");
        InternshipHistory h = lastEvent();
        assertThat(h.getEvent()).isEqualTo(InternshipEvent.DOCUMENT_DELETED);
        assertThat(h.getDetails()).isEqualTo("CV — cv.pdf");
    }

    // ── download ──
    @Test void download_otherCountry_is404() {
        as("RH_VIEW_INTERNS");
        doc(904L, 6L, false);
        fails(() -> service.download(904L), ErrorCode.INTERN_NOT_FOUND);
    }

    @Test void download_deleted_is404() {
        as("RH_VIEW_INTERNS");
        doc(905L, 5L, true);
        fails(() -> service.download(905L), ErrorCode.INTERN_DOCUMENT_NOT_FOUND);
    }

    @Test void download_readsTheFile() {
        as("RH_VIEW_INTERNS");
        doc(906L, 5L, false);
        InternDocumentStore.Payload p = new InternDocumentStore.Payload(new byte[]{1}, "cv.pdf", "application/pdf");
        when(store.read("interns/5/u.pdf", "cv.pdf", "application/pdf")).thenReturn(p);
        assertThat(service.download(906L)).isSameAs(p);
    }

    @Test void download_withoutAnyCode_isForbidden() {
        as("RH_VIEW_MISSIONS");
        doc(907L, 5L, false);
        fails(() -> service.download(907L), ErrorCode.FORBIDDEN);
    }

    @Test void delete_concurrentlyDeleted_isSeenUnderTheLock_noSecondEvent() {
        as("RH_DELETE_INTERN_DOCUMENTS");
        doc(910L, 5L, false);
        InternDocument lockedView = InternDocument.builder().id(910L).internId(5L).typeValueId(40L).fileName("cv.pdf")
                .storagePath("interns/5/u.pdf").deleted(true).build();
        when(docRepo.findByIdForUpdate(910L)).thenReturn(Optional.of(lockedView));
        fails(() -> service.delete(910L, ME), ErrorCode.INTERN_DOCUMENT_NOT_FOUND);
        verify(historyRepo, never()).save(any());
        verify(store, never()).delete(any());
        org.mockito.InOrder order = inOrder(internRepo, docRepo);
        order.verify(internRepo).findByIdForUpdate(5L);
        order.verify(docRepo).findByIdForUpdate(910L);
    }
}
