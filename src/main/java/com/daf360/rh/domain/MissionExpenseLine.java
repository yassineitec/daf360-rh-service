package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Maps [dbo].[mission_expense_lines] in DAF360_HR (V155) — one expense of a mission (§5.2).
 * The mission total is the sum of its lines, computed, never stored. The receipt (justificatif)
 * is a file on the service's disk: {@code attachmentPath} is RELATIVE to {@code app.storage-path}.
 */
@Entity
@Table(name = "mission_expense_lines")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MissionExpenseLine {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "mission_id", nullable = false)
    private Long missionId;

    /** Code of a {@link MissionExpenseCategory} (FK since V156). */
    @Column(name = "category", nullable = false, length = 20, columnDefinition = "nvarchar(20)")
    private String category;

    /** Optional sub-expense of that type (V157). */
    @Column(name = "subcategory_id")
    private Long subcategoryId;

    @Column(name = "description", length = 500, columnDefinition = "nvarchar(500)")
    private String description;

    @Column(name = "amount", nullable = false, precision = 18, scale = 4)
    private BigDecimal amount;

    @Column(name = "expense_date", nullable = false)
    private LocalDate expenseDate;

    @Column(name = "comment", length = 1000, columnDefinition = "nvarchar(1000)")
    private String comment;

    @Column(name = "attachment_path", length = 500, columnDefinition = "nvarchar(500)")
    private String attachmentPath;

    @Column(name = "attachment_name", length = 255, columnDefinition = "nvarchar(255)")
    private String attachmentName;

    @Column(name = "attachment_content_type", length = 100, columnDefinition = "nvarchar(100)")
    private String attachmentContentType;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime updatedAt;

    @PrePersist
    protected void prePersist() {
        if (createdAt == null) createdAt = OffsetDateTime.now();
    }
}
