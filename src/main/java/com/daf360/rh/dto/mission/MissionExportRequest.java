package com.daf360.rh.dto.mission;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Excel export of a missions screen (« Gestion », « Historique », « Frais des missions »).
 *
 * The three screens filter and sort their list in the browser (search, employee, type, status
 * pills…), so the page sends what it shows — headers and rows already labelled in the user's
 * language — and the service only builds the file ({@link com.daf360.rh.export.XlsxExport}).
 * Nothing here reaches the database: the rows are data the caller already holds.
 *
 * Cells: string, number, boolean; an ISO day « yyyy-MM-dd » becomes an Excel date.
 */
public record MissionExportRequest(
        @NotBlank @Size(max = 80) @Pattern(regexp = "[A-Za-z0-9_.-]+\\.xlsx") String fileName,
        @NotBlank @Size(max = 31) String sheetName,
        @NotEmpty @Size(max = 40) List<@NotNull @Size(max = 120) String> headers,
        @NotNull @Size(max = 10_000) List<@NotNull List<Object>> rows) {
}
