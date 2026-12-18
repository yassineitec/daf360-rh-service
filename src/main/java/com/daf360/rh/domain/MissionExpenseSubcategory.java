package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

/**
 * Sous-dépense d'un type de dépense mission (V157) : Hébergement › Hôtel, Transport › Avion…
 * Gérée dans la fenêtre d'ajout / modification du type ; jamais supprimée, seulement désactivée.
 */
@Entity
@Table(name = "mission_expense_subcategories")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MissionExpenseSubcategory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(name = "code", nullable = false, length = 40, columnDefinition = "nvarchar(40)")
    private String code;

    @Column(name = "label_fr", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String labelFr;

    @Column(name = "label_en", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String labelEn;

    @Column(name = "sort_order", nullable = false)
    @Builder.Default
    private Integer sortOrder = 99;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;
}
