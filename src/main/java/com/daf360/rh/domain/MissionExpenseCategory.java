package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

/**
 * Type de dépense des missions (V156), configurable dans Admin RH › Listes de référence.
 * Global (pas de pays), comme les types de matériel IT. Les lignes de frais gardent le CODE ;
 * un type n'est jamais supprimé, seulement désactivé ({@code isActive = false}).
 */
@Entity
@Table(name = "mission_expense_categories")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MissionExpenseCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "code", nullable = false, length = 20, columnDefinition = "nvarchar(20)")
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
