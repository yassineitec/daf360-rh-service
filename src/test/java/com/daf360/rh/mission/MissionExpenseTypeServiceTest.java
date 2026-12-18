package com.daf360.rh.mission;

import com.daf360.rh.domain.MissionExpenseCategory;
import com.daf360.rh.domain.MissionExpenseSubcategory;
import com.daf360.rh.dto.ref.MissionExpenseTypeDto;
import com.daf360.rh.dto.ref.SaveMissionExpenseTypeRequest;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.repository.MissionExpenseCategoryRepository;
import com.daf360.rh.repository.MissionExpenseSubcategoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Admin › Listes de référence › Types de dépense mission: types and their sub-expenses (V156 / V157). */
class MissionExpenseTypeServiceTest {

    MissionExpenseCategoryRepository typeRepo = mock(MissionExpenseCategoryRepository.class);
    MissionExpenseSubcategoryRepository subRepo = mock(MissionExpenseSubcategoryRepository.class);
    MissionExpenseTypeService service = new MissionExpenseTypeService(typeRepo, subRepo);

    final AtomicLong ids = new AtomicLong(100);
    final List<MissionExpenseSubcategory> subsOfLodging = new ArrayList<>();
    MissionExpenseCategory lodging;

    @BeforeEach
    void setUp() {
        lodging = MissionExpenseCategory.builder().id(2L).code("LODGING").labelFr("Hébergement").labelEn("Accommodation").sortOrder(20).build();
        subsOfLodging.add(MissionExpenseSubcategory.builder().id(61L).categoryId(2L).code("HOTEL").labelFr("Hôtel").labelEn("Hotel").sortOrder(10).build());
        subsOfLodging.add(MissionExpenseSubcategory.builder().id(62L).categoryId(2L).code("GITE").labelFr("Gîte").labelEn("Cottage").sortOrder(20).build());
        when(typeRepo.findById(2L)).thenReturn(Optional.of(lodging));
        when(typeRepo.findAllByOrderBySortOrderAscIdAsc()).thenReturn(List.of(lodging));
        when(typeRepo.save(any())).thenAnswer(i -> {
            MissionExpenseCategory t = i.getArgument(0);
            if (t.getId() == null) t.setId(ids.incrementAndGet());
            return t;
        });
        when(subRepo.findByCategoryIdOrderBySortOrderAscIdAsc(2L)).thenReturn(subsOfLodging);
        when(subRepo.save(any())).thenAnswer(i -> {
            MissionExpenseSubcategory s = i.getArgument(0);
            if (s.getId() == null) s.setId(ids.incrementAndGet());
            return s;
        });
    }

    static SaveMissionExpenseTypeRequest req(String fr, SaveMissionExpenseTypeRequest.Sub... subs) {
        SaveMissionExpenseTypeRequest r = new SaveMissionExpenseTypeRequest();
        r.setLabelFr(fr);
        r.setSubcategories(new ArrayList<>(List.of(subs)));
        return r;
    }

    @Test
    void update_editsKeptSubs_addsNewOnes_inOrder_andDeactivatesTheMissingOnes() {
        MissionExpenseTypeDto dto = service.update(2L, req("Logement",
                new SaveMissionExpenseTypeRequest.Sub(null, "Appartement meublé", "Serviced apartment"),
                new SaveMissionExpenseTypeRequest.Sub(61L, "Hôtel ***", null)));

        assertThat(lodging.getLabelFr()).isEqualTo("Logement");
        assertThat(lodging.getCode()).isEqualTo("LODGING");
        assertThat(dto.getSubcategories()).extracting(MissionExpenseTypeDto.Sub::getLabelFr)
                .containsExactly("Appartement meublé", "Hôtel ***");
        assertThat(dto.getSubcategories()).extracting(MissionExpenseTypeDto.Sub::getCode)
                .containsExactly("APPARTEMENT_MEUBLE", "HOTEL");
        assertThat(subsOfLodging.get(0).getLabelEn()).isEqualTo("Hôtel ***");   // English falls back to French
        assertThat(subsOfLodging.get(1).getIsActive()).isFalse();               // Gîte left out
    }

    @Test
    void update_readdingADeactivatedSub_reactivatesIt() {
        subsOfLodging.get(1).setIsActive(false);
        service.update(2L, req("Hébergement",
                new SaveMissionExpenseTypeRequest.Sub(61L, "Hôtel", "Hotel"),
                new SaveMissionExpenseTypeRequest.Sub(null, "Gîte", "Cottage")));

        assertThat(subsOfLodging.get(1).getIsActive()).isTrue();
        verify(subRepo, never()).save(argThat(s -> s.getId() == null));
    }

    @Test
    void update_subOfAnotherType_isRejected() {
        assertThatThrownBy(() -> service.update(2L, req("Hébergement",
                new SaveMissionExpenseTypeRequest.Sub(999L, "Avion", null))))
                .isInstanceOfSatisfying(AppException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.MISSION_EXPENSE_SUBCATEGORY_INVALID));
    }

    @Test
    void create_derivesTheCode_andSavesItsSubs() {
        when(typeRepo.findByCode("FRAIS_DE_VISA")).thenReturn(Optional.empty());
        MissionExpenseTypeDto dto = service.create(req("Frais de visa",
                new SaveMissionExpenseTypeRequest.Sub(null, "Visa Schengen", null)));

        assertThat(dto.getCode()).isEqualTo("FRAIS_DE_VISA");
        assertThat(dto.getSortOrder()).isEqualTo(30);
        assertThat(dto.getSubcategories()).singleElement()
                .satisfies(s -> assertThat(s.getCode()).isEqualTo("VISA_SCHENGEN"));
    }

    @Test
    void create_anActiveCode_isAConflict() {
        when(typeRepo.findByCode("LODGING")).thenReturn(Optional.of(lodging));
        SaveMissionExpenseTypeRequest r = req("Hébergement");
        r.setCode("lodging");
        assertThatThrownBy(() -> service.create(r))
                .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ALREADY_EXISTS));
    }

    @Test
    void codes_areUpperCaseAscii_withinTheColumn() {
        assertThat(MissionExpenseTypeService.toCode("Frais de visa", 20)).isEqualTo("FRAIS_DE_VISA");
        assertThat(MissionExpenseTypeService.toCode("  Péage / parking ", 20)).isEqualTo("PEAGE_PARKING");
        assertThat(MissionExpenseTypeService.toCode("Indemnités kilométriques véhicule personnel", 20))
                .hasSizeLessThanOrEqualTo(20).doesNotEndWith("_");
        assertThat(MissionExpenseTypeService.toCode("—", 20)).isEqualTo("TYPE");
    }
}
