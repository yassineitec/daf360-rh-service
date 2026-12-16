package com.daf360.rh.mission;

import com.daf360.rh.common.PermissionCatalog;
import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.enums.MissionExpenseStatus;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Qui voit quoi et qui fait quoi sur une mission (spécification §2.2, RG07) : l'action doit être
 * autorisée ET la mission dans le périmètre. Périmètre : RH_VIEW_ALL_MISSIONS = pays du rôle
 * (mode ALL = toutes les missions) ; sinon missions personnelles = créées par l'utilisateur.
 * Hors périmètre, la mission « n'existe pas » (404) ; dans le périmètre sans le droit : 403.
 */
@Component
@RequiredArgsConstructor
public class MissionAccess {

    /** Code finance — appartient au catalogue facturation, pas à PermissionCatalog. */
    public static final String FACT_APPROVE_MISSION_COST = "FACT_APPROVE_MISSION_COST";

    private final TenantService tenantService;

    public boolean has(String code) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    public boolean seesAllOfScope() { return has(PermissionCatalog.RH_VIEW_ALL_MISSIONS); }

    /** Any of the three codes that give a consultation perimeter (§2.2, axe 1). */
    public boolean hasAnyViewCode() {
        return has(PermissionCatalog.RH_VIEW_ALL_MISSIONS) || has(PermissionCatalog.RH_VIEW_MISSIONS)
                || has(PermissionCatalog.RH_CREATE_MISSION);
    }

    /** La mission est dans un pays du rôle (un périmètre non filtré couvre tous les pays). */
    public boolean inCountryScope(Mission m) {
        var scope = tenantService.getPaysScope();
        return scope.unfiltered() || (m.getPaysId() != null && scope.paysIds().contains(m.getPaysId()));
    }

    /** Périmètre RH de consultation (axe 1). */
    public boolean canSee(Mission m, Long callerId) {
        if (seesAllOfScope()) return inCountryScope(m);
        boolean personal = has(PermissionCatalog.RH_VIEW_MISSIONS) || has(PermissionCatalog.RH_CREATE_MISSION);
        return personal && Objects.equals(m.getCreatedBy(), callerId);
    }

    /**
     * Lecture par le guichet frais ou par la finance (détail, justificatifs). Le guichet frais
     * (RH_MANAGE_MISSION_BILLETERIE) lit toute mission de ses pays ; la finance seule ne lit que
     * des frais qui lui ont été soumis ou qu'elle a validés (RG03).
     */
    public boolean canReadAsDesk(Mission m) {
        if (!inCountryScope(m)) return false;
        if (has(PermissionCatalog.RH_MANAGE_MISSION_BILLETERIE)) return true;
        return has(FACT_APPROVE_MISSION_COST)
                && (m.getExpenseStatus() == MissionExpenseStatus.PENDING_FINANCE
                    || m.getExpenseStatus() == MissionExpenseStatus.FINANCE_VALIDATED);
    }

    /** Action RH (axe 2) dans le périmètre (axe 1). */
    public void require(Mission m, Long callerId, String code) {
        if (!hasAnyViewCode()) {
            // Not a 404: the role is mis-configured (an action without any way to see missions).
            throw new AppException(ErrorCode.FORBIDDEN, has(code)
                    ? "Votre rôle doit aussi avoir un droit de consultation des missions"
                    : "Action non autorisée pour votre rôle");
        }
        if (!canSee(m, callerId)) throw notFound(m);
        if (!has(code)) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }

    /** Frais (RH) et finance : périmètre pays du rôle. */
    public void requireDesk(Mission m, String code) {
        if (!inCountryScope(m)) throw notFound(m);
        if (!has(code)) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }

    public static AppException notFound(Mission m) {
        return new AppException(ErrorCode.MISSION_NOT_FOUND, "Mission introuvable : id=" + m.getId());
    }
}
