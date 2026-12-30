package com.daf360.rh.common;

import java.util.List;

/**
 * Un filtre de liste à choix multiple (panneau Filtres, 2026-12-29) pour une clause JPQL de
 * la forme {@code (:xAll = 1 OR col IN :xs)} — même principe que {@code :scopeAll}/{@code :scopeIds}.
 *
 * <p>Rien de coché = aucun filtre : {@link #all()} vaut 1 et {@link #valuesOrPlaceholder()}
 * renvoie une valeur bouche-trou, SQL Server refusant {@code IN ()}.
 *
 * <pre>
 * InFilter&lt;DemandeEtat&gt; etats = InFilter.of(list, DemandeEtat.EN_ATTENTE);
 * repository.find(etats.all(), etats.valuesOrPlaceholder(), …);
 * </pre>
 */
public record InFilter<T>(List<T> values, T placeholder) {

    public static <T> InFilter<T> of(List<T> values, T placeholder) {
        List<T> clean = values == null ? List.of()
                : values.stream().filter(java.util.Objects::nonNull).distinct().toList();
        return new InFilter<>(clean, placeholder);
    }

    /** 1 quand rien n'est coché (aucun filtre), 0 sinon — un int, comme {@code :scopeAll}. */
    public int all() {
        return values.isEmpty() ? 1 : 0;
    }

    /** Pour {@code IN :xs} : jamais vide. */
    public List<T> valuesOrPlaceholder() {
        return values.isEmpty() ? List.of(placeholder) : values;
    }
}
