package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionExpenseLine;
import com.daf360.rh.domain.MissionStatusHistory;
import com.daf360.rh.domain.MissionExpenseCategory;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.domain.enums.MissionStatus;
import com.daf360.rh.dto.mission.MissionDto;
import com.daf360.rh.dto.mission.SaveMissionExpensesRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.domain.MissionExpenseSubcategory;
import com.daf360.rh.repository.MissionExpenseCategoryRepository;
import com.daf360.rh.repository.MissionExpenseSubcategoryRepository;
import com.daf360.rh.repository.MissionExpenseLineRepository;
import com.daf360.rh.repository.MissionRepository;
import com.daf360.rh.repository.MissionStatusHistoryRepository;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import com.daf360.rh.service.MissionExpenseService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Missions v3 : frais (lignes, justificatifs, soumission) et décision finance. */
class MissionExpenseServiceTest {

    static final long DESK = 30L, FINANCE = 50L, EMPLOYEE = 20L, TN = 179L, EG = 53L;

    MissionRepository missionRepo = mock(MissionRepository.class);
    MissionExpenseLineRepository lineRepo = mock(MissionExpenseLineRepository.class);
    MissionStatusHistoryRepository historyRepo = mock(MissionStatusHistoryRepository.class);
    TenantService tenantService = mock(TenantService.class);
    MissionAttachmentStore store = mock(MissionAttachmentStore.class);
    MissionMapper mapper = mock(MissionMapper.class);
    MissionExpenseCategoryRepository categoryRepo = mock(MissionExpenseCategoryRepository.class);
    MissionExpenseSubcategoryRepository subRepo = mock(MissionExpenseSubcategoryRepository.class);
    MissionExpenseTypeService expenseTypes = new MissionExpenseTypeService(categoryRepo, subRepo);

    MissionAccess access = new MissionAccess(tenantService);
    MissionHistoryWriter history = new MissionHistoryWriter(historyRepo);
    MissionExpenseService service = new MissionExpenseService(missionRepo, lineRepo, access, history, store, mapper, tenantService, expenseTypes);

    @BeforeEach
    void setUp() {
        when(tenantService.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(TN)));
        when(missionRepo.save(any(Mission.class))).thenAnswer(i -> i.getArgument(0));
        // The five historical types plus VISA, deactivated in the admin.
        List<MissionExpenseCategory> types = new ArrayList<>();
        long typeId = 1;
        for (String c : List.of("TRANSPORT", "LODGING", "MEALS", "PER_DIEM", "OTHER")) {
            types.add(MissionExpenseCategory.builder().id(typeId++).code(c).labelFr(c).labelEn(c).build());
        }
        types.add(MissionExpenseCategory.builder().code("VISA").labelFr("Visa").labelEn("Visa").isActive(false).build());
        when(categoryRepo.findAllByOrderBySortOrderAscIdAsc()).thenReturn(types);
        // LODGING (id 2) › Hôtel (61), Gîte (62, deactivated); TRANSPORT (id 1) › Avion (63).
        when(subRepo.findAllByOrderByCategoryIdAscSortOrderAscIdAsc()).thenReturn(List.of(
                MissionExpenseSubcategory.builder().id(61L).categoryId(2L).code("HOTEL").labelFr("Hôtel").labelEn("Hotel").build(),
                MissionExpenseSubcategory.builder().id(62L).categoryId(2L).code("GITE").labelFr("Gîte").labelEn("Cottage").isActive(false).build(),
                MissionExpenseSubcategory.builder().id(63L).categoryId(1L).code("AVION").labelFr("Avion").labelEn("Flight").build()));
        when(lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(anyLong())).thenReturn(List.of());
        when(mapper.toDto(any(), anyBoolean())).thenAnswer(i -> {
            Mission m = i.getArgument(0);
            MissionDto d = new MissionDto();
            d.setId(m.getId());
            d.setStatus(m.getStatus());
            d.setExpenseStatus(m.getExpenseStatus());
            return d;
        });
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    static void as(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, authorities));
    }

    static ErrorCode codeOf(Throwable t) { return ((AppException) t).getErrorCode(); }

    Mission mission(MissionStatus status, MissionExpenseStatus expenseStatus, long paysId) {
        Mission m = Mission.builder().id(5L).paysId(paysId).employeeUserId(EMPLOYEE).createdBy(10L)
                .title("Audit").city("Sfax").scope(MissionScope.NATIONAL)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22))
                .status(status).expenseStatus(expenseStatus).build();
        when(missionRepo.findById(5L)).thenReturn(Optional.of(m));
        when(missionRepo.findByIdForUpdate(5L)).thenReturn(Optional.of(m));
        return m;
    }

    static SaveMissionExpensesRequest request(String currency, SaveMissionExpensesRequest.Line... lines) {
        SaveMissionExpensesRequest r = new SaveMissionExpensesRequest();
        r.setCurrency(currency);
        r.setLines(new ArrayList<>(List.of(lines)));
        return r;
    }

    static SaveMissionExpensesRequest.Line line(Long id, String c, String amount) {
        return lineWithSub(id, c, null, amount);
    }

    static SaveMissionExpensesRequest.Line lineWithSub(Long id, String c, Long sub, String amount) {
        return new SaveMissionExpensesRequest.Line(id, c, sub, "desc", new BigDecimal(amount), LocalDate.of(2026, 12, 20), null);
    }

    static MissionExpenseLine stored(long id, String path) {
        return MissionExpenseLine.builder().id(id).missionId(5L).category("OTHER")
                .amount(BigDecimal.ONE).expenseDate(LocalDate.of(2026, 12, 20)).attachmentPath(path).build();
    }

    private List<MissionStatusHistory> savedHistory() {
        ArgumentCaptor<MissionStatusHistory> c = ArgumentCaptor.forClass(MissionStatusHistory.class);
        verify(historyRepo, atLeastOnce()).save(c.capture());
        return c.getAllValues();
    }

    // 1
    @Test
    @SuppressWarnings("unchecked")
    void save_onValidatedMission_createsDraft_withCurrencyAndLines() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        Mission m = mission(MissionStatus.VALIDATED, null, TN);

        service.save(5L, request("EUR", line(null, "TRANSPORT", "300"),
                line(null, "LODGING", "150.5")), DESK);

        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);
        assertThat(m.getExpenseCurrency()).isEqualTo("EUR");
        ArgumentCaptor<List<MissionExpenseLine>> saved = ArgumentCaptor.forClass(List.class);
        verify(lineRepo).saveAll(saved.capture());
        assertThat(saved.getValue()).hasSize(2).allMatch(l -> l.getMissionId() == 5L && l.getCreatedBy() == DESK);
        MissionStatusHistory h = savedHistory().get(0);
        assertThat(h.getKind()).isEqualTo("EXPENSES");
        assertThat(h.getFromStatus()).isNull();
        assertThat(h.getToStatus()).isEqualTo("DRAFT");
    }

    // 2
    @Test
    void save_onPendingValidationOrRefused_isInvalid() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.PENDING_VALIDATION, null, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", line(null, "MEALS", "10")), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
        mission(MissionStatus.REFUSED, null, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", line(null, "MEALS", "10")), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
        verify(lineRepo, never()).saveAll(any());
    }

    // 3
    @Test
    void save_whilePendingFinance_isLocked() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", line(null, "MEALS", "10")), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_EXPENSES_LOCKED));
    }

    // 4
    @Test
    void save_afterFinanceValidated_goesBackToDraft() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        Mission m = mission(MissionStatus.COMPLETED, MissionExpenseStatus.FINANCE_VALIDATED, TN);

        service.save(5L, request("TND", line(null, "MEALS", "10")), DESK);

        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);
        MissionStatusHistory h = savedHistory().get(0);
        assertThat(h.getFromStatus()).isEqualTo("FINANCE_VALIDATED");
        assertThat(h.getNotes()).contains("Frais modifiés après validation financière");
    }

    // 5
    @Test
    void save_removesMissingLines_andTheirFiles() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        MissionExpenseLine kept = stored(2L, null);
        MissionExpenseLine gone = stored(3L, "missions/5/3-x.pdf");
        when(lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(5L)).thenReturn(List.of(kept, gone));

        service.save(5L, request("EUR", line(2L, "MEALS", "42")), DESK);

        verify(lineRepo).deleteAll(List.of(gone));
        verify(store).delete("missions/5/3-x.pdf");
        assertThat(kept.getAmount()).isEqualByComparingTo("42");
        assertThat(kept.getUpdatedBy()).isEqualTo(DESK);
        // already DRAFT: no new history entry
        verify(historyRepo, never()).save(any());
    }

    // 5 ter — types de dépense configurables (V156)
    @Test
    void save_unknownCategory_isRejected() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, null, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", line(null, "NOPE", "10")), DESK))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MISSION_EXPENSE_CATEGORY_INVALID));
    }

    @Test
    void save_deactivatedCategory_isRejectedOnANewLine() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, null, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", line(null, "VISA", "10")), DESK))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MISSION_EXPENSE_CATEGORY_INVALID));
    }

    @Test
    void save_deactivatedCategory_staysOnTheLineThatAlreadyHadIt() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        MissionExpenseLine old = stored(2L, null);
        old.setCategory("VISA");
        when(lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(5L)).thenReturn(List.of(old));

        service.save(5L, request("EUR", line(2L, "VISA", "60")), DESK);

        assertThat(old.getCategory()).isEqualTo("VISA");
        assertThat(old.getAmount()).isEqualByComparingTo("60");
    }

    // 5 quater — sous-dépenses (V157)
    @Test
    @SuppressWarnings("unchecked")
    void save_subcategoryOfTheType_isKept() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, null, TN);

        service.save(5L, request("EUR", lineWithSub(null, "LODGING", 61L, "200")), DESK);

        ArgumentCaptor<List<MissionExpenseLine>> saved = ArgumentCaptor.forClass(List.class);
        verify(lineRepo).saveAll(saved.capture());
        assertThat(saved.getValue().get(0).getSubcategoryId()).isEqualTo(61L);
    }

    @Test
    void save_subcategoryOfAnotherType_isRejected() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, null, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", lineWithSub(null, "LODGING", 63L, "200")), DESK))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MISSION_EXPENSE_SUBCATEGORY_INVALID));
    }

    @Test
    void save_deactivatedSubcategory_isRejectedOnANewLine_butKeptOnItsLine() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", lineWithSub(null, "LODGING", 62L, "80")), DESK))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MISSION_EXPENSE_SUBCATEGORY_INVALID));

        MissionExpenseLine old = stored(2L, null);
        old.setCategory("LODGING");
        old.setSubcategoryId(62L);
        when(lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(5L)).thenReturn(List.of(old));
        service.save(5L, request("EUR", lineWithSub(2L, "LODGING", 62L, "90")), DESK);
        assertThat(old.getSubcategoryId()).isEqualTo(62L);
    }

    // 5 bis
    @Test
    void save_unknownLineId_isRejected() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        assertThatThrownBy(() -> service.save(5L, request("EUR", line(99L, "MEALS", "42")), DESK))
                .satisfies(e -> {
                    assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_EXPENSE_LINE_UNKNOWN);
                    assertThat(codeOf(e).getStatus().value()).isEqualTo(422);
                });
    }

    // 6
    @Test
    void submit_needsAtLeastOneLine_andDraft() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        Mission m = mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        assertThatThrownBy(() -> service.submit(5L, DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_EXPENSES_MISSING));

        when(lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(5L)).thenReturn(List.of(stored(2L, null)));
        service.submit(5L, DESK);
        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.PENDING_FINANCE);
        assertThat(m.getExpenseSubmittedBy()).isEqualTo(DESK);
        assertThat(m.getExpenseSubmittedAt()).isNotNull();

        assertThatThrownBy(() -> service.submit(5L, DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_INVALID_TRANSITION));
    }

    // 7
    @Test
    void financeApprove_byTheSubmitter_isRefused() {
        as("FACT_APPROVE_MISSION_COST");
        Mission m = mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        m.setExpenseSubmittedBy(FINANCE);
        assertThatThrownBy(() -> service.financeApprove(5L, null, FINANCE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_FOUR_EYES));
        assertThatThrownBy(() -> service.financeReject(5L, "non", FINANCE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_FOUR_EYES));
        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.PENDING_FINANCE);
    }

    // 8
    @Test
    void financeApprove_setsFinanceValidated() {
        as("FACT_APPROVE_MISSION_COST");
        Mission m = mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        m.setExpenseSubmittedBy(DESK);

        service.financeApprove(5L, "OK", FINANCE);

        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.FINANCE_VALIDATED);
        assertThat(m.getFinanceDecidedBy()).isEqualTo(FINANCE);
        assertThat(m.getStatus()).isEqualTo(MissionStatus.VALIDATED);
        assertThat(savedHistory().get(0).getToStatus()).isEqualTo("FINANCE_VALIDATED");
    }

    // 8 bis
    @Test
    void financeApprove_withoutTheCode_orOutOfScope() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN).setExpenseSubmittedBy(DESK);
        assertThatThrownBy(() -> service.financeApprove(5L, null, FINANCE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.FORBIDDEN));
        as("FACT_APPROVE_MISSION_COST");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, EG).setExpenseSubmittedBy(DESK);
        assertThatThrownBy(() -> service.financeApprove(5L, null, FINANCE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
    }

    // 9
    @Test
    void financeReject_needsReason_backToDraft_reasonKept() {
        as("FACT_APPROVE_MISSION_COST");
        Mission m = mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        m.setExpenseSubmittedBy(DESK);
        assertThatThrownBy(() -> service.financeReject(5L, " ", FINANCE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_REASON_REQUIRED));

        service.financeReject(5L, "Facture hôtel manquante", FINANCE);

        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);
        assertThat(m.getFinanceNotes()).isEqualTo("Facture hôtel manquante");
        MissionStatusHistory h = savedHistory().get(0);
        assertThat(h.getKind()).isEqualTo("EXPENSES");
        assertThat(h.getToStatus()).isEqualTo("DRAFT");
        assertThat(h.getNotes()).isEqualTo("Refus finance — Facture hôtel manquante");
    }

    // 10
    @Test
    void financeQueue_onlySubmitted() {
        when(tenantService.resolvePaysList(any())).thenReturn(List.of(TN));
        service.financeQueue(null);
        verify(missionRepo).findByExpenseStatusAndPaysIdInOrderByStartDateAsc(MissionExpenseStatus.PENDING_FINANCE, List.of(TN));

        when(tenantService.resolvePaysList(any())).thenReturn(null);
        service.financeQueue(null);
        verify(missionRepo).findByExpenseStatusOrderByStartDateAsc(MissionExpenseStatus.PENDING_FINANCE);
    }

    // 10 bis
    @Test
    void listEligible_validatedOrCompleted_inScope() {
        when(tenantService.resolvePaysList(any())).thenReturn(List.of(TN));
        service.listEligible(null);
        verify(missionRepo).findByStatusInAndPaysIdInOrderByStartDateDesc(
                argThat(s -> s.size() == 2 && s.contains(MissionStatus.VALIDATED) && s.contains(MissionStatus.COMPLETED)),
                eq(List.of(TN)));
    }

    // 11
    @Test
    void attachment_upload_onlyWhenEditable() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        MockMultipartFile file = new MockMultipartFile("file", "ticket.pdf", "application/pdf", new byte[]{1, 2});
        MissionExpenseLine l = stored(3L, "missions/5/3-old.pdf");
        when(lineRepo.findById(3L)).thenReturn(Optional.of(l));
        when(store.save(5L, 3L, file)).thenReturn(new MissionAttachmentStore.Stored("missions/5/3-new.pdf", "ticket.pdf", "application/pdf"));

        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        assertThatThrownBy(() -> service.uploadAttachment(5L, 3L, file, DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_EXPENSES_LOCKED));
        verify(store, never()).save(any(), any(), any());

        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        service.uploadAttachment(5L, 3L, file, DESK);
        assertThat(l.getAttachmentPath()).isEqualTo("missions/5/3-new.pdf");
        assertThat(l.getAttachmentName()).isEqualTo("ticket.pdf");
        assertThat(l.getAttachmentContentType()).isEqualTo("application/pdf");
        verify(store).delete("missions/5/3-old.pdf");

        Mission validated = mission(MissionStatus.VALIDATED, MissionExpenseStatus.FINANCE_VALIDATED, TN);
        service.uploadAttachment(5L, 3L, file, DESK);
        assertThat(validated.getExpenseStatus()).isEqualTo(MissionExpenseStatus.DRAFT);
    }

    // 11 bis
    @Test
    void attachment_lineOfAnotherMission_notFound() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        MissionExpenseLine foreign = stored(3L, null);
        foreign.setMissionId(77L);
        when(lineRepo.findById(3L)).thenReturn(Optional.of(foreign));
        assertThatThrownBy(() -> service.uploadAttachment(5L, 3L,
                new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[]{1}), DESK))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
    }

    // 12
    @Test
    void attachment_download_financeOrDesk_inScope() {
        as("FACT_APPROVE_MISSION_COST");
        MissionExpenseLine l = stored(3L, "missions/5/3-x.pdf");
        l.setAttachmentName("x.pdf");
        l.setAttachmentContentType("application/pdf");
        when(lineRepo.findById(3L)).thenReturn(Optional.of(l));
        when(store.read("missions/5/3-x.pdf", "x.pdf", "application/pdf"))
                .thenReturn(new MissionAttachmentStore.Payload(new byte[]{1}, "x.pdf", "application/pdf"));

        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        assertThat(service.downloadAttachment(5L, 3L).name()).isEqualTo("x.pdf");

        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, EG);
        assertThatThrownBy(() -> service.downloadAttachment(5L, 3L))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));

        as("RH_VIEW_ALL_MISSIONS");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN);
        assertThatThrownBy(() -> service.downloadAttachment(5L, 3L))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
    }

    @Test
    void attachment_download_financeOnly_needsSubmittedOrValidatedExpenses_deskAlways() {
        MissionExpenseLine l = stored(3L, "missions/5/3-x.pdf");
        when(lineRepo.findById(3L)).thenReturn(Optional.of(l));
        when(store.read(any(), any(), any())).thenReturn(new MissionAttachmentStore.Payload(new byte[]{1}, "x.pdf", "application/pdf"));

        as("FACT_APPROVE_MISSION_COST");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        assertThatThrownBy(() -> service.downloadAttachment(5L, 3L))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_NOT_FOUND));
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.FINANCE_VALIDATED, TN);
        assertThat(service.downloadAttachment(5L, 3L)).isNotNull();

        as("RH_MANAGE_MISSION_BILLETERIE");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        assertThat(service.downloadAttachment(5L, 3L)).isNotNull();
    }

    @Test
    void financeReject_reasonLongerThan900_isRejected() {
        as("FACT_APPROVE_MISSION_COST");
        mission(MissionStatus.VALIDATED, MissionExpenseStatus.PENDING_FINANCE, TN).setExpenseSubmittedBy(DESK);
        assertThatThrownBy(() -> service.financeReject(5L, "x".repeat(901), FINANCE))
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.MISSION_REASON_TOO_LONG));
    }

    @Test
    void save_nothingOnAMissionWithoutExpenses_staysNotEntered() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        Mission m = mission(MissionStatus.VALIDATED, null, TN);

        service.save(5L, request("EUR"), DESK);

        assertThat(m.getExpenseStatus()).isNull();
        verify(historyRepo, never()).save(any());
        verify(lineRepo, never()).saveAll(any());
        verify(missionRepo, never()).save(any());
    }

    @Test
    void writes_loadTheMissionLocked() {
        as("RH_MANAGE_MISSION_BILLETERIE", "FACT_APPROVE_MISSION_COST");
        Mission m = mission(MissionStatus.VALIDATED, MissionExpenseStatus.DRAFT, TN);
        when(lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(5L)).thenReturn(List.of(stored(2L, null)));
        service.save(5L, request("EUR", line(2L, "MEALS", "5")), DESK);
        service.submit(5L, DESK);
        service.financeApprove(5L, null, FINANCE);
        verify(missionRepo, times(3)).findByIdForUpdate(5L);
        verify(missionRepo, never()).findById(anyLong());
        assertThat(m.getExpenseStatus()).isEqualTo(MissionExpenseStatus.FINANCE_VALIDATED);
    }
}
