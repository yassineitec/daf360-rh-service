package com.daf360.rh.dto.mission;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * « Frais des missions » › Enregistrer (§5) — the whole set of lines, every time. A line without
 * {@code id} is created; an existing line missing from the list is deleted (with its receipt).
 * The total is never sent: it is the sum of the lines.
 */
@Data
public class SaveMissionExpensesRequest {

    @NotBlank
    @Pattern(regexp = "TND|EUR|USD|EGP")
    private String currency;

    @NotNull
    @Valid
    private List<Line> lines = new ArrayList<>();

    public record Line(
            Long id,
            @NotBlank @Size(max = 20) String category,
            /** Optional sub-expense; must belong to {@code category}. */
            Long subcategoryId,
            @Size(max = 500) String description,
            @NotNull @Positive BigDecimal amount,
            @NotNull LocalDate expenseDate,
            @Size(max = 1000) String comment
    ) {}
}
