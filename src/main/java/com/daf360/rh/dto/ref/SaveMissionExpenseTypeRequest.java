package com.daf360.rh.dto.ref;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Add / edit a mission expense type WITH its sub-expenses, as the admin form sends them.
 * The sub-expense list is the whole wanted list, in display order: a known one missing from it
 * is deactivated, one without id is added.
 */
@Data
public class SaveMissionExpenseTypeRequest {

    /** Only read on creation (derived from the French label when blank); a type keeps its code. */
    @Size(max = 20)
    private String code;

    @NotBlank
    @Size(max = 100)
    private String labelFr;

    @Size(max = 100)
    private String labelEn;

    private Integer sortOrder;

    @Valid
    private List<Sub> subcategories = new ArrayList<>();

    public record Sub(Long id, @NotBlank @Size(max = 100) String labelFr, @Size(max = 100) String labelEn) {}
}
