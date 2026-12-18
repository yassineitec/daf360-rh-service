package com.daf360.rh.internship;

import com.daf360.rh.common.PermissionCatalog;
import com.daf360.rh.domain.Intern;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Droits du module stages (design décision 3) : l'action doit être autorisée ET le stagiaire dans le
 * périmètre pays du rôle (TenantService.allows : un rôle « Tous les pays » couvre tout).
 * Hors périmètre, le dossier « n'existe pas » (404) ; dans le périmètre sans le droit : 403.
 * Lecture = l'un des cinq codes (V1.1 : RH_MANAGE_INTERN_MEETINGS ouvre aussi la consultation). Encadrant (Self-Service) : voir SupervisorInternService, aucun code.
 */
@Component
@RequiredArgsConstructor
public class InternAccess {

    public static final String VIEW        = PermissionCatalog.RH_VIEW_INTERNS;
    public static final String MANAGE      = PermissionCatalog.RH_MANAGE_INTERNS;
    public static final String DELETE_DOCS = PermissionCatalog.RH_DELETE_INTERN_DOCUMENTS;
    public static final String END_DATE    = PermissionCatalog.RH_SET_INTERNSHIP_END_DATE;
    public static final String MEETINGS    = PermissionCatalog.RH_MANAGE_INTERN_MEETINGS;
    public static final List<String> READ_CODES = List.of(VIEW, MANAGE, DELETE_DOCS, END_DATE, MEETINGS);

    private final TenantService tenantService;

    public boolean has(String code) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    public boolean canRead() { return READ_CODES.stream().anyMatch(this::has); }

    public boolean inScope(Long paysId) { return tenantService.allows(paysId); }

    public void requireRead(Intern i) {
        if (!canRead()) throw forbidden();
        if (!inScope(i.getPaysId())) throw notFound(i.getId());
    }

    public void require(Intern i, String code) {
        if (!inScope(i.getPaysId())) throw notFound(i.getId());
        if (!has(code)) throw forbidden();
    }

    public void requireWritable(Intern i) {
        if (Boolean.TRUE.equals(i.getArchived())) {
            throw new AppException(ErrorCode.INTERN_ARCHIVED, "Dossier archivé : lecture seule (désarchivez-le pour le modifier)");
        }
    }

    public static AppException notFound(Long internId) {
        return new AppException(ErrorCode.INTERN_NOT_FOUND, "Stagiaire introuvable : id=" + internId);
    }

    public static AppException forbidden() {
        return new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }
}
