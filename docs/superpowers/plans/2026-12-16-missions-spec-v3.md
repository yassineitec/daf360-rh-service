# Missions v3 (spécification fonctionnelle) — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Aligner le module Missions sur la spécification fonctionnelle (design `docs/superpowers/specs/2026-12-16-missions-spec-v3-design.md`) : statut mission et statut frais séparés, décision RH (valider / refuser / reporter) depuis Gestion des missions, lignes de frais avec justificatifs locaux, validation finance avec retour en brouillon, Self-Service en lecture seule.

**Architecture:** rh-service porte tout le métier. `MissionService` est réécrit (cycle de vie de la mission) et découpé : `MissionAccess` (droits + périmètre), `MissionChangeTracker` (traçabilité champ par champ), `MissionExpenseService` (lignes, justificatifs, soumission, finance), `MissionAttachmentStore` (fichiers locaux), `MissionMapper` (DTO), `MissionCompletionJob`. Migration V155 dans daf360-sql. Les trois fronts (rh-frontend, shell, facturation-frontend) suivent l'API.

**Tech Stack:** Spring Boot 4 / JPA / SQL Server (rh-service), JUnit 5 + Mockito + AssertJ, Angular standalone + signals (fronts), T-SQL migrations (daf360-sql).

**Règles de travail (toutes les tâches)**
- Local uniquement : jamais de `git push`. `git add` avec chemins explicites. Messages de commit terminés par
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Base locale seulement (`bash <scratchpad>/Q.sh DAF360_HR "…"`), ne jamais afficher DB_PASSWORD. Aucune écriture distante.
- Jamais `ng build` dans un dépôt servi ; les worktrees `C:\Temp\*-v3` ne sont pas servis : `npx ng build --configuration development` y est autorisé.
- Tests Maven rh-service : `cd /c/Temp/rh-v3 && ./mvnw -q test -Dtest=<Classe>` (18 échecs préexistants connus sur la suite complète).

---

## Structure des fichiers

**daf360-sql (`C:\Temp\sql-v3`)**
- Create `db-rh/migration/V155__missions_spec_v3.sql`
- Delete `one-off/hr/2026-12-16_local_accept_mission_request.sql`, `one-off/hr/2026-12-16_local_reassign_mission_employee.sql`

**rh-service (`C:\Temp\rh-v3`, package `com.daf360.rh`)**
- Modify `domain/enums/MissionStatus.java` (4 codes) ; Create `domain/enums/MissionExpenseStatus.java`, `domain/enums/MissionExpenseCategory.java`
- Modify `domain/Mission.java` (colonnes V155) ; `domain/MissionStatusHistory.java` (+`kind`)
- Create `domain/MissionExpenseLine.java`, `domain/MissionChange.java`
- Create `repository/MissionExpenseLineRepository.java`, `repository/MissionChangeRepository.java` ; Modify `repository/MissionRepository.java`
- Create `mission/MissionAccess.java`, `mission/MissionChangeTracker.java`, `mission/MissionAttachmentStore.java`, `mission/MissionMapper.java`, `mission/MissionHistoryWriter.java`, `mission/MissionCompletionJob.java`
- Rewrite `service/MissionService.java` ; Create `service/MissionExpenseService.java`
- Rewrite `controller/MissionController.java`
- DTO (`dto/mission/`) : Modify `MissionDto`, `CreateMissionRequest`, `MissionHistoryEntryDto`, `MissionCalendarEventDto` ; Create `MissionFilter`, `PostponeMissionRequest`, `MissionExpenseLineDto`, `SaveMissionExpensesRequest`, `MissionChangeDto` ; Delete `MissionExpenseDto`, `MissionChangeRequestCreate`, `MissionChangeRequestDto`, `ResolveChangeRequestDto`
- Delete `domain/MissionChangeRequest.java`, `domain/enums/MissionChangeRequestStatus.java`, `domain/enums/MissionChangeRequestType.java`, `repository/MissionChangeRequestRepository.java` (table conservée en base)
- Delete `domain/MissionExpense.java`, `repository/MissionExpenseRepository.java` (données converties par V155 ; table conservée)
- Modify `common/PermissionCatalog.java`, `common/PermissionDescriptions.java`, `exception/ErrorCode.java`, `lifecycle/PresenceStatusJob.java` (ou chemin réel du job)
- Tests : Delete `src/test/java/com/daf360/rh/mission/MissionServiceWorkflowV2Test.java` ; Create `src/test/java/com/daf360/rh/mission/MissionServiceV3Test.java`, `MissionExpenseServiceTest.java`, `MissionChangeTrackerTest.java`, `MissionAccessTest.java`

**rh-frontend (`C:\Temp\rhf-v3/src/app`)**
- Modify `modules/missions/mission.model.ts`, `mission.service.ts`, `mission-display.ts`, `mission-form-modal.component.ts`, `mission-detail-drawer.component.ts`, `missions-list.component.{ts,html}`, `missions-history.component.{ts,html}`, `sections/missions-cards-section.component.ts`, `sections/missions-table-section.component.ts`, `missions.routes.ts`
- Create `modules/missions/mission-decision-dialog.component.ts` (refus / report), `modules/missions/missions-calendar.component.ts`, `modules/missions/frais/mission-expenses-page.component.{ts,html}`, `modules/missions/frais/mission-expense-editor.component.ts`, `modules/missions/mission-access.ts`
- Delete `modules/billeterie/**` ; Modify `app.routes.ts` (redirection `billeterie` → `missions/frais`), `layout/hr-shell.component.ts` (menu), `shared/permission-labels.const.ts`, `shared/guide/guide-pages.ts`, `shared/guide/help-content.ts`, `assets/i18n/fr.json`, `assets/i18n/en.json`

**facturation-frontend (`C:\Temp\factf-v3/src/app/modules/cost/missions`)**
- Modify `mission-approval-item.ts`, `mission-approval.service.ts`, `mission-approval-queue.component.{ts,html}`, `sections/*`

**shell (`C:\Temp\shell-v3/src/app/pages/self-service`)**
- Modify `my-missions.service.ts`, `components/my-missions-drawer.component.ts`, `components/my-missions-history.component.ts` (+ i18n du shell)

---

## Task 0 : daf360-sql — V155 et nettoyage

**Files:** Create `C:\Temp\sql-v3\db-rh\migration\V155__missions_spec_v3.sql` ; Delete les 2 scripts one-off.

- [ ] **Step 1 : Écrire V155**

```sql
-- =============================================================================
-- V155__missions_spec_v3.sql
-- Missions v3 : alignement sur la « Spécification fonctionnelle – Module Gestion des missions »
-- (design daf360-rh-service docs/superpowers/specs/2026-12-16-missions-spec-v3-design.md).
--   1. statut mission (4 codes) et statut des frais séparés ;
--   2. décision RH, devise et soumission des frais sur la mission ;
--   3. lignes de frais (mission_expense_lines) et traçabilité champ par champ (mission_changes) ;
--   4. conversion des missions existantes et de leurs fiches de frais ;
--   5. permissions Modifier / Valider / Refuser / Reporter ;
--   6. notification MISSION_APPROVED déplacée sur la validation RH (modèles réécrits s'ils sont encore ceux de V154).
-- Re-exécutable. Appliquer AVANT rh-service. Reconnexion des utilisateurs (nouvelles permissions).
-- =============================================================================
SET NOCOUNT ON;

-- ── 1. Colonnes ──────────────────────────────────────────────────────────────
IF COL_LENGTH('dbo.missions', 'expense_status') IS NULL       ALTER TABLE dbo.missions ADD expense_status NVARCHAR(30) NULL;
IF COL_LENGTH('dbo.missions', 'expense_currency') IS NULL     ALTER TABLE dbo.missions ADD expense_currency NVARCHAR(3) NULL;
IF COL_LENGTH('dbo.missions', 'expense_submitted_by') IS NULL ALTER TABLE dbo.missions ADD expense_submitted_by BIGINT NULL;
IF COL_LENGTH('dbo.missions', 'expense_submitted_at') IS NULL ALTER TABLE dbo.missions ADD expense_submitted_at DATETIMEOFFSET(6) NULL;
IF COL_LENGTH('dbo.missions', 'decided_by') IS NULL           ALTER TABLE dbo.missions ADD decided_by BIGINT NULL;
IF COL_LENGTH('dbo.missions', 'decided_at') IS NULL           ALTER TABLE dbo.missions ADD decided_at DATETIMEOFFSET(6) NULL;
IF COL_LENGTH('dbo.missions', 'decision_reason') IS NULL      ALTER TABLE dbo.missions ADD decision_reason NVARCHAR(1000) NULL;
IF COL_LENGTH('dbo.mission_status_history', 'kind') IS NULL
    ALTER TABLE dbo.mission_status_history ADD kind NVARCHAR(10) NOT NULL CONSTRAINT DF_MissionHistory_Kind DEFAULT 'MISSION';
GO

-- ── 2. Tables ────────────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.mission_expense_lines') IS NULL
BEGIN
    CREATE TABLE dbo.mission_expense_lines (
        id                       BIGINT IDENTITY(1,1) NOT NULL,
        mission_id               BIGINT              NOT NULL,
        category                 NVARCHAR(20)        NOT NULL,
        description              NVARCHAR(500)       NULL,
        amount                   DECIMAL(18,4)       NOT NULL,
        expense_date             DATE                NOT NULL,
        comment                  NVARCHAR(1000)      NULL,
        attachment_path          NVARCHAR(500)       NULL,
        attachment_name          NVARCHAR(255)       NULL,
        attachment_content_type  NVARCHAR(100)       NULL,
        created_by               BIGINT              NULL,
        created_at               DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_MissionExpenseLines_Created DEFAULT SYSDATETIMEOFFSET(),
        updated_by               BIGINT              NULL,
        updated_at               DATETIMEOFFSET(6)   NULL,
        CONSTRAINT PK_mission_expense_lines PRIMARY KEY (id),
        CONSTRAINT FK_MissionExpenseLines_Mission FOREIGN KEY (mission_id) REFERENCES dbo.missions(id),
        CONSTRAINT CK_MissionExpenseLines_Category CHECK (category IN ('TRANSPORT','LODGING','MEALS','PER_DIEM','OTHER')),
        CONSTRAINT CK_MissionExpenseLines_Amount CHECK (amount > 0)
    );
    CREATE INDEX IX_MissionExpenseLines_Mission ON dbo.mission_expense_lines(mission_id);
END
IF OBJECT_ID('dbo.mission_changes') IS NULL
BEGIN
    CREATE TABLE dbo.mission_changes (
        id             BIGINT IDENTITY(1,1) NOT NULL,
        mission_id     BIGINT              NOT NULL,
        field          NVARCHAR(50)        NOT NULL,
        old_value      NVARCHAR(1000)      NULL,
        new_value      NVARCHAR(1000)      NULL,
        actor_user_id  BIGINT              NULL,
        created_at     DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_MissionChanges_Created DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT PK_mission_changes PRIMARY KEY (id),
        CONSTRAINT FK_MissionChanges_Mission FOREIGN KEY (mission_id) REFERENCES dbo.missions(id)
    );
    CREATE INDEX IX_MissionChanges_Mission ON dbo.mission_changes(mission_id);
END
GO

-- ── 3. Conversion des données (avant la nouvelle contrainte de statut) ──────
IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_Mission_Status' AND definition LIKE '%PENDING_HR%')
BEGIN
    ALTER TABLE dbo.missions DROP CONSTRAINT CK_Mission_Status;

    -- 3a. Lignes de frais depuis la fiche à champs fixes (une fois : seulement si la mission n'a encore aucune ligne)
    ;WITH src AS (
        SELECT e.mission_id, m.start_date, e.prepared_by, v.category, v.description, v.amount
        FROM dbo.mission_expenses e
        JOIN dbo.missions m ON m.id = e.mission_id
        CROSS APPLY (VALUES
            ('TRANSPORT', NULLIF(CONCAT_WS(' — ', e.transport_carrier, e.ticket_reference), ''), e.ticket_cost),
            ('LODGING',   e.hotel_name,                                                     e.lodging_cost),
            ('PER_DIEM',  N'Indemnité de mission',                                          e.mission_allowance),
            ('OTHER',     N'Frais de visa',                                                 e.visa_fees),
            ('OTHER',     N'Assurance',                                                     e.insurance_fees),
            ('OTHER',     COALESCE(e.other_fees_label, N'Autres frais'),                    e.other_fees)
        ) v(category, description, amount)
        WHERE v.amount > 0
          AND NOT EXISTS (SELECT 1 FROM dbo.mission_expense_lines l WHERE l.mission_id = e.mission_id)
    )
    INSERT INTO dbo.mission_expense_lines (mission_id, category, description, amount, expense_date, created_by)
    SELECT mission_id, category, description, amount, start_date, prepared_by FROM src;
    PRINT CONCAT('Lignes de frais reprises : ', @@ROWCOUNT);

    UPDATE m SET expense_currency = e.currency
    FROM dbo.missions m JOIN dbo.mission_expenses e ON e.mission_id = m.id
    WHERE m.expense_currency IS NULL;

    -- 3b. Décideur RH, soumission des frais
    UPDATE dbo.missions SET
        decided_by           = COALESCE(request_validated_by, hr_validated_by, cancelled_by),
        decided_at           = COALESCE(request_validated_at, hr_validated_at, cancelled_at),
        decision_reason      = CASE WHEN status = 'REJECTED_HR' THEN hr_notes
                                    WHEN status = 'CANCELLED'   THEN cancellation_reason END,
        expense_submitted_by = CASE WHEN status IN ('PENDING_FINANCE','APPROVED','REJECTED_FINANCE') THEN hr_validated_by END,
        expense_submitted_at = CASE WHEN status IN ('PENDING_FINANCE','APPROVED','REJECTED_FINANCE') THEN hr_validated_at END
    WHERE decided_at IS NULL;

    -- 3c. Statuts (frais d'abord : ils lisent l'ancien statut)
    UPDATE m SET expense_status = CASE
            WHEN m.status = 'PENDING_HR' AND EXISTS (SELECT 1 FROM dbo.mission_expenses e WHERE e.mission_id = m.id) THEN 'DRAFT'
            WHEN m.status = 'PENDING_FINANCE'  THEN 'PENDING_FINANCE'
            WHEN m.status = 'APPROVED'         THEN 'FINANCE_VALIDATED'
            WHEN m.status = 'REJECTED_FINANCE' THEN 'DRAFT'
            ELSE m.expense_status END
    FROM dbo.missions m;

    UPDATE dbo.missions SET status = CASE
            WHEN status IN ('PENDING_HR','PENDING_FINANCE','REJECTED_FINANCE') THEN 'VALIDATED'
            WHEN status = 'APPROVED' AND end_date <  CAST(GETDATE() AS DATE) THEN 'COMPLETED'
            WHEN status = 'APPROVED' THEN 'VALIDATED'
            WHEN status IN ('REJECTED_HR','CANCELLED') THEN 'REFUSED'
            ELSE status END;
    PRINT 'Statuts des missions convertis';
END
GO

IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_Mission_Status')
    ALTER TABLE dbo.missions ADD CONSTRAINT CK_Mission_Status
        CHECK (status IN ('PENDING_VALIDATION','VALIDATED','REFUSED','COMPLETED'));
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_Mission_ExpenseStatus')
    ALTER TABLE dbo.missions ADD CONSTRAINT CK_Mission_ExpenseStatus
        CHECK (expense_status IS NULL OR expense_status IN ('DRAFT','PENDING_FINANCE','FINANCE_VALIDATED'));
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_MissionHistory_Kind')
    ALTER TABLE dbo.mission_status_history ADD CONSTRAINT CK_MissionHistory_Kind CHECK (kind IN ('MISSION','EXPENSES'));
GO

-- ── 4. Permissions ───────────────────────────────────────────────────────────
DECLARE @p TABLE (code NVARCHAR(100), source NVARCHAR(100));
INSERT INTO @p VALUES
    ('RH_EDIT_MISSION',     'RH_MANAGE_MISSION_BILLETERIE'),
    ('RH_EDIT_MISSION',     'RH_CREATE_MISSION'),
    ('RH_VALIDATE_MISSION', 'RH_MANAGE_MISSION_BILLETERIE'),
    ('RH_REFUSE_MISSION',   'RH_MANAGE_MISSION_BILLETERIE'),
    ('RH_POSTPONE_MISSION', 'RH_MANAGE_MISSION_BILLETERIE');
INSERT INTO dbo.RolePermissions (role_id, permission)
SELECT DISTINCT rp.role_id, p.code
FROM @p p JOIN dbo.RolePermissions rp ON rp.permission = p.source
WHERE NOT EXISTS (SELECT 1 FROM dbo.RolePermissions x WHERE x.role_id = rp.role_id AND x.permission = p.code);
PRINT CONCAT('Permissions missions accordées : ', @@ROWCOUNT);
GO

-- ── 5. Notification : validation RH ─────────────────────────────────────────
UPDATE dbo.notification_event_types
SET label_fr = N'Mission validée', label_en = N'Mission validated',
    description_fr = N'Quand le RH valide une mission (et à chaque revalidation après un report) : le collaborateur envoyé en mission est prévenu.'
WHERE event_code = 'MISSION_APPROVED';

UPDATE r SET
    inapp_title_template   = N'Mission validée — {title}',
    inapp_body_template    = N'Votre mission « {title} » ({type}) à {destination} du {startDate} au {endDate} ({duration} jour(s)) est validée.',
    email_subject_template = N'[CORE360 RH] Mission validée — {title} ({startDate} → {endDate})',
    email_body_template    = N'<p>Bonjour {employeeName},</p>'
        + N'<p>Votre mission <strong>{title}</strong> a été validée par {actorName}.</p>'
        + N'<table cellpadding="4" style="border-collapse:collapse">'
        + N'<tr><td><strong>Type</strong></td><td>{type}</td></tr>'
        + N'<tr><td><strong>Destination</strong></td><td>{destination}</td></tr>'
        + N'<tr><td><strong>Période</strong></td><td>du {startDate} au {endDate} ({duration} jour(s))</td></tr>'
        + N'<tr><td><strong>Informations complémentaires</strong></td><td>{details}</td></tr>'
        + N'</table><p>Retrouvez le détail dans CORE360 (Self-Service › Missions).</p>'
FROM dbo.notification_routing_rules r
JOIN dbo.notification_event_types et ON et.id = r.event_type_id AND et.event_code = 'MISSION_APPROVED'
WHERE r.inapp_body_template LIKE '%{ticket}%' OR r.email_body_template LIKE '%{ticket}%';
PRINT CONCAT('Modèles MISSION_APPROVED réécrits : ', @@ROWCOUNT);
GO
```

- [ ] **Step 2 : Vérifier les noms de colonnes utilisés en 3a contre V78** (`transport_carrier`, `ticket_reference`, `ticket_cost`, `hotel_name`, `lodging_cost`, `mission_allowance`, `visa_fees`, `insurance_fees`, `other_fees`, `other_fees_label`, `prepared_by`, `currency`) :

Run: `grep -nE "transport_carrier|ticket_reference|ticket_cost|hotel_name|lodging_cost|mission_allowance|visa_fees|insurance_fees|other_fees|prepared_by" db-rh/migration/V78__missions.sql`
Expected: chaque colonne trouvée. `CONCAT_WS` exige SQL Server 2017+ (local = 2022 ; .233/.19 à vérifier avant déploiement : sinon remplacer par `CONCAT(e.transport_carrier, CASE WHEN … THEN ' — ' END, e.ticket_reference)`).

- [ ] **Step 3 : Sauvegarder puis appliquer en local**

```bash
bash <scratchpad>/Q.sh DAF360_HR "SELECT status, COUNT(*) n FROM dbo.missions GROUP BY status"   # avant
bash <scratchpad>/Q.sh DAF360_HR "IF OBJECT_ID('dbo.zz_bak_20261216_missions') IS NULL SELECT * INTO dbo.zz_bak_20261216_missions FROM dbo.missions"
pwsh ./apply.ps1 -Apply -Db hr -Only V155__missions_spec_v3.sql -EnvFile <env local>
bash <scratchpad>/Q.sh DAF360_HR "SELECT status, expense_status, COUNT(*) n FROM dbo.missions GROUP BY status, expense_status"
bash <scratchpad>/Q.sh DAF360_HR "SELECT mission_id, category, amount FROM dbo.mission_expense_lines ORDER BY mission_id"
```
Expected : plus aucun ancien code ; conversion conforme au tableau du design. Relancer V155 une 2ᵉ fois : aucune erreur, 0 ligne reprise.

- [ ] **Step 4 : Supprimer les scripts de test et commit**

```bash
cd /c/Temp/sql-v3
git rm one-off/hr/2026-12-16_local_accept_mission_request.sql one-off/hr/2026-12-16_local_reassign_mission_employee.sql
git add db-rh/migration/V155__missions_spec_v3.sql
git commit -m "feat(hr): V155 missions v3 - statut mission / statut frais, lignes de frais, tracabilite, permissions

Retire aussi les 2 scripts de test locaux arrives avec la v2.

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 1 : rh-service — enums, entités, repositories

**Files:** voir structure (enums, `Mission`, `MissionStatusHistory`, `MissionExpenseLine`, `MissionChange`, repositories). Supprimer les classes v1/v2 listées.

- [ ] **Step 1 : Enums**

`domain/enums/MissionStatus.java`
```java
package com.daf360.rh.domain.enums;

/** Statut de la MISSION (spécification §8.2). Les frais ont leur propre statut : {@link MissionExpenseStatus}. */
public enum MissionStatus {
    /** Créée ou reportée, en attente de décision RH. */
    PENDING_VALIDATION,
    /** Approuvée par le RH : frais saisissables, collaborateur notifié. */
    VALIDATED,
    /** Rejetée (motif obligatoire) : aucun frais possible. */
    REFUSED,
    /** Validée et date de retour passée — posé par MissionCompletionJob. */
    COMPLETED;

    /** Une mission qui peut recevoir des frais (RG01). */
    public boolean acceptsExpenses() { return this == VALIDATED || this == COMPLETED; }
}
```

`domain/enums/MissionExpenseStatus.java`
```java
package com.daf360.rh.domain.enums;

/** Statut des FRAIS d'une mission (§8.2). NULL sur la mission = aucun frais saisi. */
public enum MissionExpenseStatus { DRAFT, PENDING_FINANCE, FINANCE_VALIDATED }
```

`domain/enums/MissionExpenseCategory.java`
```java
package com.daf360.rh.domain.enums;

/** Catégories de dépense (§5.2). */
public enum MissionExpenseCategory { TRANSPORT, LODGING, MEALS, PER_DIEM, OTHER }
```

- [ ] **Step 2 : `Mission.java`** — ajouter après `requestValidatedAt` :

```java
    @Enumerated(EnumType.STRING)
    @Column(name = "expense_status", length = 30)
    private MissionExpenseStatus expenseStatus;

    @Column(name = "expense_currency", length = 3)
    private String expenseCurrency;

    @Column(name = "expense_submitted_by")
    private Long expenseSubmittedBy;

    @Column(name = "expense_submitted_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime expenseSubmittedAt;

    @Column(name = "decided_by")
    private Long decidedBy;

    @Column(name = "decided_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime decidedAt;

    @Column(name = "decision_reason", length = 1000, columnDefinition = "nvarchar(1000)")
    private String decisionReason;
```
Garder les colonnes v1/v2 (`hr_*`, `request_validated_*`, `cancelled_*`, responsable, adresse) mappées : elles restent lisibles, plus écrites.

- [ ] **Step 3 : `MissionStatusHistory.java`** — ajouter :

```java
    /** MISSION (décision RH, report, clôture) ou EXPENSES (brouillon, soumission, décision finance). */
    @Builder.Default
    @Column(name = "kind", nullable = false, length = 10)
    private String kind = "MISSION";
```

- [ ] **Step 4 : nouvelles entités** (`@Entity`, Lombok `@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor`, `@PrePersist` qui pose `createdAt = OffsetDateTime.now()` si null — même style que `MissionStatusHistory`).

`domain/MissionExpenseLine.java` : table `mission_expense_lines`, champs `id`, `missionId`, `category` (`@Enumerated STRING`), `description`, `amount` (`BigDecimal`, precision 18 scale 4), `expenseDate` (`LocalDate`), `comment`, `attachmentPath`, `attachmentName`, `attachmentContentType`, `createdBy`, `createdAt`, `updatedBy`, `updatedAt` — noms de colonnes de V155.

`domain/MissionChange.java` : table `mission_changes`, champs `id`, `missionId`, `field`, `oldValue`, `newValue`, `actorUserId`, `createdAt`.

- [ ] **Step 5 : repositories**

```java
public interface MissionExpenseLineRepository extends JpaRepository<MissionExpenseLine, Long> {
    List<MissionExpenseLine> findByMissionIdOrderByExpenseDateAscIdAsc(Long missionId);
    List<MissionExpenseLine> findByMissionIdIn(Collection<Long> missionIds);
}

public interface MissionChangeRepository extends JpaRepository<MissionChange, Long> {
    List<MissionChange> findByMissionIdOrderByCreatedAtAscIdAsc(Long missionId);
}
```

`MissionRepository` : supprimer `findApprovedOverlapping`, `findInvolving`, `findToHandle*` ; remplacer par :

```java
    /** Missions qui occupent le collaborateur : en attente ou validées (une refusée ne bloque rien). */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId = :userId
              AND m.id <> :excludeId
              AND m.status IN (com.daf360.rh.domain.enums.MissionStatus.PENDING_VALIDATION,
                               com.daf360.rh.domain.enums.MissionStatus.VALIDATED,
                               com.daf360.rh.domain.enums.MissionStatus.COMPLETED)
              AND m.startDate <= :to
              AND m.endDate   >= :from
            """)
    List<Mission> findOverlapping(@Param("userId") Long userId, @Param("from") LocalDate from,
                                  @Param("to") LocalDate to, @Param("excludeId") Long excludeId);

    /** Self-Service : missions validées ou terminées du collaborateur (§7). */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId = :userId
              AND m.status IN (com.daf360.rh.domain.enums.MissionStatus.VALIDATED,
                               com.daf360.rh.domain.enums.MissionStatus.COMPLETED)
            ORDER BY m.startDate DESC
            """)
    List<Mission> findVisibleToEmployee(@Param("userId") Long userId);

    /** Calendrier du collaborateur : validées / terminées qui chevauchent [from, to]. */
    @Query("""
            SELECT m FROM Mission m
            WHERE m.employeeUserId = :userId
              AND m.status IN (com.daf360.rh.domain.enums.MissionStatus.VALIDATED,
                               com.daf360.rh.domain.enums.MissionStatus.COMPLETED)
              AND m.startDate <= :to AND m.endDate >= :from
            ORDER BY m.startDate
            """)
    List<Mission> findEmployeeCalendar(@Param("userId") Long userId, @Param("from") LocalDate from,
                                       @Param("to") LocalDate to);

    /** Job de clôture (RG13). */
    List<Mission> findByStatusAndEndDateBefore(MissionStatus status, LocalDate day);

    /** File finance. */
    List<Mission> findByExpenseStatusOrderByStartDateAsc(MissionExpenseStatus status);
    List<Mission> findByExpenseStatusAndPaysIdInOrderByStartDateAsc(MissionExpenseStatus status, Collection<Long> paysIds);

    /** Frais des missions : missions qui acceptent des frais. */
    List<Mission> findByStatusInOrderByStartDateDesc(Collection<MissionStatus> statuses);
    List<Mission> findByStatusInAndPaysIdInOrderByStartDateDesc(Collection<MissionStatus> statuses, Collection<Long> paysIds);
```
Garder `findApprovedCovering(userIds, status, day)` (PresenceStatusJob) mais il recevra désormais une collection : renommer en `findCovering(@Param("userIds") Collection<Long> userIds, @Param("statuses") Collection<MissionStatus> statuses, @Param("day") LocalDate day)` avec `m.status IN :statuses`.

- [ ] **Step 6 : Compiler** — `./mvnw -q -DskipTests compile` ne passera qu'après la Task 5 (le service utilise les classes supprimées). Ne pas committer seul : Tasks 1 à 7 forment un seul commit backend compilable (voir Task 7, Step 4). Continuer.

---

## Task 2 : `MissionAccess` (droits + périmètre) — TDD

**Files:** Create `mission/MissionAccess.java`, Test `src/test/java/com/daf360/rh/mission/MissionAccessTest.java`

Règle (design « Périmètre ») : `RH_VIEW_ALL_MISSIONS` → missions des pays du rôle (`tenantService.getPaysScope()`, `unfiltered()` = tous) ; sinon `RH_VIEW_MISSIONS` / `RH_CREATE_MISSION` → `createdBy == caller`. Les droits d'action (`RH_EDIT_MISSION`…) s'ajoutent à ce périmètre. Hors périmètre ⇒ `MISSION_NOT_FOUND` (404).

- [ ] **Step 1 : Test**

```java
package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.security.PaysScopeContext;
import com.daf360.rh.security.TenantService;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class MissionAccessTest {
    static final long ME = 10L, OTHER = 11L, TN = 179L, EG = 53L;
    TenantService tenant = mock(TenantService.class);
    MissionAccess access = new MissionAccess(tenant);

    @BeforeEach void scope() { when(tenant.getPaysScope()).thenReturn(new PaysScopeContext.Scope(false, Set.of(TN))); }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }
    static Mission m(long createdBy, long pays) { return Mission.builder().id(1L).createdBy(createdBy).paysId(pays).build(); }

    @Test void personal_seesOnlyWhatTheyCreated() {
        as("RH_VIEW_MISSIONS");
        assertThat(access.canSee(m(ME, TN), ME)).isTrue();
        assertThat(access.canSee(m(OTHER, TN), ME)).isFalse();
    }
    @Test void byCountry_seesEveryMissionOfTheRoleCountries() {
        as("RH_VIEW_ALL_MISSIONS");
        assertThat(access.canSee(m(OTHER, TN), ME)).isTrue();
        assertThat(access.canSee(m(OTHER, EG), ME)).isFalse();
    }
    @Test void allCountries_whenScopeUnfiltered() {
        when(tenant.getPaysScope()).thenReturn(new PaysScopeContext.Scope(true, Set.of()));
        as("RH_VIEW_ALL_MISSIONS");
        assertThat(access.canSee(m(OTHER, EG), ME)).isTrue();
    }
    @Test void action_needsTheCodeAndThePerimeter() {
        as("RH_VIEW_MISSIONS", "RH_VALIDATE_MISSION");
        assertThatCode(() -> access.require(m(ME, TN), ME, "RH_VALIDATE_MISSION")).doesNotThrowAnyException();
        assertThatThrownBy(() -> access.require(m(OTHER, TN), ME, "RH_VALIDATE_MISSION"))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.MISSION_NOT_FOUND);
        assertThatThrownBy(() -> access.require(m(ME, TN), ME, "RH_REFUSE_MISSION"))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }
    @Test void desk_billeterieAndFinance_useTheCountryScope() {
        as("RH_MANAGE_MISSION_BILLETERIE");
        assertThat(access.inCountryScope(m(OTHER, TN))).isTrue();
        assertThat(access.inCountryScope(m(OTHER, EG))).isFalse();
    }
}
```
(Vérifier le nom de l'accesseur de code d'erreur dans `AppException` : `grep -n "getErrorCode\|errorCode" src/main/java/com/daf360/rh/exception/AppException.java` et adapter `extracting(...)`.)

- [ ] **Step 2 : Run** `./mvnw -q test -Dtest=MissionAccessTest` → FAIL (classe absente).

- [ ] **Step 3 : Implémentation**

```java
package com.daf360.rh.mission;

import com.daf360.rh.common.PermissionCatalog;
import com.daf360.rh.domain.Mission;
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

    public static final String FACT_APPROVE_MISSION_COST = "FACT_APPROVE_MISSION_COST";
    private final TenantService tenantService;

    public boolean has(String code) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated()
                && auth.getAuthorities().stream().anyMatch(a -> code.equals(a.getAuthority()));
    }

    public boolean seesAllOfScope() { return has(PermissionCatalog.RH_VIEW_ALL_MISSIONS); }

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

    /** Action RH (axe 2) dans le périmètre (axe 1). */
    public void require(Mission m, Long callerId, String code) {
        if (!canSee(m, callerId)) throw notFound(m);
        if (!has(code)) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }

    /** Frais (RH) et finance : périmètre pays du rôle. */
    public void requireDesk(Mission m, String code) {
        if (!inCountryScope(m)) throw notFound(m);
        if (!has(code)) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }

    private static AppException notFound(Mission m) {
        return new AppException(ErrorCode.MISSION_NOT_FOUND, "Mission introuvable : id=" + m.getId());
    }
}
```

- [ ] **Step 4 : Run** → PASS (5 tests).

---

## Task 3 : `MissionChangeTracker` (RG02, RG10) — TDD

**Files:** Create `mission/MissionChangeTracker.java`, Test `MissionChangeTrackerTest.java`

- [ ] **Step 1 : Test**

```java
package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionChange;
import com.daf360.rh.domain.enums.MissionScope;
import com.daf360.rh.repository.MissionChangeRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class MissionChangeTrackerTest {
    MissionChangeRepository repo = mock(MissionChangeRepository.class);
    MissionChangeTracker tracker = new MissionChangeTracker(repo);

    @Test @SuppressWarnings("unchecked")
    void recordsOneRowPerChangedField_withOldAndNewValue() {
        Mission before = Mission.builder().id(7L).title("Audit").city("Sfax").scope(MissionScope.NATIONAL)
                .startDate(LocalDate.of(2026, 12, 20)).endDate(LocalDate.of(2026, 12, 22)).build();
        MissionChangeTracker.Snapshot snap = tracker.snapshot(before);
        before.setCity("Sousse");
        before.setEndDate(LocalDate.of(2026, 12, 23));

        tracker.record(snap, before, 99L);

        ArgumentCaptor<List<MissionChange>> rows = ArgumentCaptor.forClass(List.class);
        verify(repo).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(MissionChange::getField, MissionChange::getOldValue, MissionChange::getNewValue)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("city", "Sfax", "Sousse"),
                        org.assertj.core.groups.Tuple.tuple("endDate", "2026-12-22", "2026-12-23"));
        assertThat(rows.getValue()).allMatch(c -> c.getActorUserId() == 99L && c.getMissionId() == 7L);
    }

    @Test
    void nothingChanged_nothingSaved() {
        Mission m = Mission.builder().id(7L).title("Audit").city("Sfax").build();
        tracker.record(tracker.snapshot(m), m, 1L);
        verify(repo, never()).saveAll(any());
    }
}
```

- [ ] **Step 2 : Run** → FAIL.

- [ ] **Step 3 : Implémentation**

```java
package com.daf360.rh.mission;

import com.daf360.rh.domain.Mission;
import com.daf360.rh.domain.MissionChange;
import com.daf360.rh.repository.MissionChangeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.function.Function;

/**
 * Traçabilité champ par champ des missions (RG02, RG10) : utilisateur, date-heure, ancienne et
 * nouvelle valeur. Une ligne par champ réellement modifié. Les champs suivis sont ceux du
 * formulaire de la spécification (§3.2).
 */
@Component
@RequiredArgsConstructor
public class MissionChangeTracker {

    private static final Map<String, Function<Mission, Object>> FIELDS = new LinkedHashMap<>();
    static {
        FIELDS.put("employeeUserId",    Mission::getEmployeeUserId);
        FIELDS.put("scope",             Mission::getScope);
        FIELDS.put("destinationPaysId", Mission::getDestinationPaysId);
        FIELDS.put("countryLabel",      Mission::getCountryLabel);
        FIELDS.put("city",              Mission::getCity);
        FIELDS.put("startDate",         Mission::getStartDate);
        FIELDS.put("endDate",           Mission::getEndDate);
        FIELDS.put("title",             Mission::getTitle);
        FIELDS.put("details",           Mission::getDetails);
    }

    private final MissionChangeRepository repo;

    public record Snapshot(Map<String, String> values) {}

    public Snapshot snapshot(Mission m) {
        Map<String, String> values = new LinkedHashMap<>();
        FIELDS.forEach((name, getter) -> values.put(name, str(getter.apply(m))));
        return new Snapshot(values);
    }

    public void record(Snapshot before, Mission after, Long actorId) {
        List<MissionChange> rows = new ArrayList<>();
        FIELDS.forEach((name, getter) -> {
            String oldValue = before.values().get(name);
            String newValue = str(getter.apply(after));
            if (!Objects.equals(oldValue, newValue)) {
                rows.add(MissionChange.builder().missionId(after.getId()).field(name)
                        .oldValue(oldValue).newValue(newValue).actorUserId(actorId).build());
            }
        });
        if (!rows.isEmpty()) repo.saveAll(rows);
    }

    private static String str(Object v) {
        if (v == null) return null;
        String s = v.toString().trim();
        return s.isEmpty() ? null : s;
    }
}
```

- [ ] **Step 4 : Run** → PASS.

---

## Task 4 : `MissionAttachmentStore` (justificatifs locaux)

**Files:** Create `mission/MissionAttachmentStore.java`

- [ ] **Step 1 : Implémentation** (même racine que `PendingPhotoStore` : `@Value("${app.storage-path:./uploads/hr}")`)

```java
package com.daf360.rh.mission;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.*;
import java.util.Map;
import java.util.UUID;

/**
 * Justificatifs des frais de mission, sur le disque du service :
 * {app.storage-path}/missions/{missionId}/{lineId}-{uuid}.{ext}. Le chemin RELATIF est stocké en base.
 * Remplaçable plus tard par SharePoint sans toucher aux appelants (décision 2026-12-16).
 */
@Component
public class MissionAttachmentStore {

    static final long MAX_BYTES = 10L * 1024 * 1024;
    static final Map<String, String> EXTENSIONS = Map.of(
            "application/pdf", "pdf", "image/jpeg", "jpg", "image/png", "png");

    @Value("${app.storage-path:./uploads/hr}")
    private String storagePath;

    public record Stored(String relativePath, String name, String contentType) {}
    public record Payload(byte[] bytes, String name, String contentType) {}

    public Stored save(Long missionId, Long lineId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Aucun fichier reçu");
        String ext = EXTENSIONS.get(file.getContentType());
        if (ext == null) throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif : PDF, JPG ou PNG uniquement");
        if (file.getSize() > MAX_BYTES) throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif : 10 Mo maximum");
        String relative = "missions/" + missionId + "/" + lineId + "-" + UUID.randomUUID() + "." + ext;
        try {
            Path target = root().resolve(relative).normalize();
            Files.createDirectories(target.getParent());
            Files.write(target, file.getBytes());
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Justificatif non enregistré : " + e.getMessage());
        }
        return new Stored(relative, file.getOriginalFilename(), file.getContentType());
    }

    public Payload read(String relativePath, String name, String contentType) {
        try {
            return new Payload(Files.readAllBytes(resolve(relativePath)), name, contentType);
        } catch (IOException e) {
            throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Justificatif introuvable sur le serveur");
        }
    }

    public void delete(String relativePath) {
        if (relativePath == null) return;
        try { Files.deleteIfExists(resolve(relativePath)); } catch (IOException ignored) { /* best effort */ }
    }

    private Path root() { return Paths.get(storagePath).toAbsolutePath().normalize(); }

    /** Refuse tout chemin qui sortirait de la racine (« ../ »). */
    private Path resolve(String relativePath) {
        Path p = root().resolve(relativePath).normalize();
        if (!p.startsWith(root())) throw new AppException(ErrorCode.FORBIDDEN, "Chemin de justificatif invalide");
        return p;
    }
}
```

- [ ] **Step 2 : ErrorCode** — dans `exception/ErrorCode.java`, après `MISSION_EXPENSES_LOCKED`, ajouter :

```java
    MISSION_ATTACHMENT_INVALID      (HttpStatus.BAD_REQUEST,              "Justificatif invalide"),
    MISSION_FOUR_EYES               (HttpStatus.FORBIDDEN,                "Validation par une autre personne requise"),
```
et supprimer `MISSION_RESPONSABLE_REQUIRED`, `MISSION_INVALID_CODE`, `MISSION_CHANGE_REQUEST_NOT_FOUND`, `MISSION_CHANGE_REQUEST_PENDING` après avoir vérifié qu'aucun autre fichier ne les utilise (`grep -rn "MISSION_RESPONSABLE_REQUIRED\|MISSION_INVALID_CODE\|MISSION_CHANGE_REQUEST" src/main`). Vérifier aussi que `INTERNAL_ERROR` existe (`grep -n "INTERNAL" ErrorCode.java`) ; sinon utiliser le code générique existant.

---

## Task 5 : `MissionService` (cycle de vie) et `MissionMapper` — TDD

**Files:** Rewrite `service/MissionService.java` ; Create `mission/MissionMapper.java` ; DTO ; Test `MissionServiceV3Test.java` ; Delete `MissionServiceWorkflowV2Test.java`.

- [ ] **Step 1 : DTO**

`CreateMissionRequest` : garder `employeeUserId` (@NotNull), `title` (@NotBlank, max 255), `details` (max 2000), `startDate`/`endDate` (@NotNull), `scope` (@NotNull), `destinationPaysId`, `countryLabel`, `city` (@NotBlank). Supprimer `responsableUserId`, `responsableName`, `address`.

`PostponeMissionRequest` : `@NotNull LocalDate startDate; @NotNull LocalDate endDate; @NotBlank @Size(max=1000) String reason;`

`MissionDecisionRequest` (existant) : `notes` — utilisé pour refus (motif) et refus finance.

`MissionFilter` (record) : `List<Long> paysId, Long employeeId, MissionScope scope, LocalDate from, LocalDate to, List<MissionStatus> status`.

`MissionChangeDto` : `id, field, oldValue, newValue, actorUserId, actorName, createdAt`.

`MissionHistoryEntryDto` : ajouter `String kind`.

`MissionExpenseLineDto` : `id, category, description, amount, expenseDate, comment, attachmentName, hasAttachment`.

`SaveMissionExpensesRequest` : `@NotBlank @Pattern("TND|EUR|USD|EGP") String currency; @Valid List<Line> lines;` avec `record Line(Long id, @NotNull MissionExpenseCategory category, @Size(max=500) String description, @NotNull @Positive BigDecimal amount, @NotNull LocalDate expenseDate, @Size(max=1000) String comment)`. Une ligne sans `id` est créée ; une ligne existante absente de la liste est supprimée (et son justificatif).

`MissionDto` : retirer `responsable*`, `address`, `requestValidated*`, `hrValidated*`, `hrNotes`, `cancelled*`, `cancellationReason`, `expenses`, `pendingChangeRequest`. Ajouter :
```java
    private String employeePaysName;      // pays de rattachement (Pays.nom via Users.pays_id)
    private String destinationLabel;      // « Ville, Pays »
    private Long decidedBy; private String decidedByName; private OffsetDateTime decidedAt; private String decisionReason;
    private MissionExpenseStatus expenseStatus; private String expenseCurrency; private BigDecimal expenseTotal;
    private Long expenseSubmittedBy; private String expenseSubmittedByName; private OffsetDateTime expenseSubmittedAt;
    private String lastFinanceRefusal;    // motif du dernier refus finance (historique EXPENSES → DRAFT)
    private List<MissionExpenseLineDto> expenseLines;
    private List<MissionChangeDto> changes;
    // existants gardés : id, paysId, employeeUserId, employeeName, employeeRoleName, createdBy, createdByName, title,
    // details, startDate, endDate, durationDays, scope, destinationPaysId, countryLabel, city, status,
    // financeDecidedBy, financeDecidedByName, financeDecidedAt, financeNotes, createdAt, updatedAt, history
```
`MissionCalendarEventDto` : ajouter `employeeName`, `scope`, `status`, `destinationLabel`.

- [ ] **Step 2 : Tests du cycle de vie** — `MissionServiceV3Test` (même socle que l'ancien test v2 : Mockito, `as(...)`, `mission(status)`), constructeur `MissionService(missionRepo, lineRepo, history, access, tracker, mapper, tenantService, jdbcTemplate, notificationRoutingService)` ; `history` = vrai `MissionHistoryWriter(historyRepo)` (historyRepo mocké) ; `access` = vrai `MissionAccess(tenantService)` ; `tracker` = vrai `MissionChangeTracker(changeRepo)` ; `mapper` mocké (`when(mapper.toDto(any(), anyBoolean())).thenAnswer(i -> dtoOf(i.getArgument(0)))` qui recopie `status` et `expenseStatus`).

Tests à écrire (un `@Test` chacun, assertions sur l'entité sauvée et les mocks) :
1. `create_pendingValidation_noResponsableNeeded` — create sans responsable → `PENDING_VALIDATION`, historique `null → PENDING_VALIDATION`.
2. `validate_setsValidated_stampsDecider_andNotifies` — `as("RH_VIEW_ALL_MISSIONS","RH_VALIDATE_MISSION")`, mission `PENDING_VALIDATION` TN → `VALIDATED`, `decidedBy == DESK`, `verify(notificationRoutingService).dispatchAfterCommit(argThat(c -> "MISSION_APPROVED".equals(c.getEventCode()) && c.getSubjectUserId() == EMPLOYEE))`.
3. `validate_byTheCreator_isAllowed` — `as("RH_VIEW_MISSIONS","RH_VALIDATE_MISSION")`, caller = PLANNER = createdBy → OK (pas de quatre yeux RH).
4. `validate_withoutTheCode_forbidden` — `as("RH_VIEW_ALL_MISSIONS")` → `FORBIDDEN`.
5. `validate_outsidePerimeter_notFound` — mission EG, scope TN → `MISSION_NOT_FOUND`.
6. `refuse_needsReason_andIsOnlyFromPending` — notes vides → `MISSION_REASON_REQUIRED` ; sur `VALIDATED` → `MISSION_INVALID_TRANSITION` ; OK → `REFUSED`, `decisionReason` posé.
7. `postpone_validatedMission_backToPending_tracksDates_andPullsBackPendingExpenses` — mission `VALIDATED`, `expenseStatus PENDING_FINANCE` → status `PENDING_VALIDATION`, `expenseStatus DRAFT`, `verify(changeRepo).saveAll(argThat(l -> l.size() == 2))`, historique MISSION avec le motif ; `FINANCE_VALIDATED` reste inchangé (2ᵉ test).
8. `postpone_refused_isInvalid` → `MISSION_INVALID_TRANSITION` ; motif vide → `MISSION_REASON_REQUIRED` ; dates inversées → `MISSION_INVALID_PERIOD`.
9. `revalidate_afterPostpone_notifiesAgain` — postpone puis validate → `dispatchAfterCommit` appelé à la validation (vérifier `times(1)` après la revalidation, aucun appel au report).
10. `edit_validated_cannotChangeDatesOrEmployee` — `RH_EDIT_MISSION`, mission `VALIDATED`, requête avec autre `endDate` → `MISSION_INVALID_TRANSITION` (message « utilisez Reporter ») ; changement de `city` → OK et une ligne `mission_changes`.
11. `edit_pending_canChangeEverything_overlapChecked` — mission `PENDING_VALIDATION`, nouvelles dates qui chevauchent → `MISSION_OVERLAP`.
12. `edit_refusedOrCompleted_isInvalid`.
13. `listVisible_personal_onlyCreated` — `as("RH_VIEW_MISSIONS")` : `missionRepo.findAll(spec)` n'est pas utilisé ; vérifier que la requête passe `createdBy = caller` (voir implémentation : `findByCreatedByOrderByStartDateDesc`) et que les filtres statut/période/type/collaborateur s'appliquent en mémoire.
14. `myMissions_onlyValidatedOrCompleted` — `listMine` appelle `findVisibleToEmployee`.
15. `complete_job_movesValidatedPastEndDate` — `completeFinished(LocalDate.of(2026,12,23))` sur une mission `VALIDATED` finie le 22 → `COMPLETED`, historique acteur null.

- [ ] **Step 3 : Run** `./mvnw -q test -Dtest=MissionServiceV3Test` → FAIL (compilation).

- [ ] **Step 4 : Implémenter `MissionService`** — méthodes publiques et règles :

```java
@Slf4j @Service @Transactional @RequiredArgsConstructor
public class MissionService {
    private final MissionRepository missionRepo;
    private final MissionExpenseLineRepository lineRepo;
    private final MissionHistoryWriter history;
    private final MissionAccess access;
    private final MissionChangeTracker tracker;
    private final MissionMapper mapper;
    private final TenantService tenantService;
    private final JdbcTemplate jdbcTemplate;
    private final NotificationRoutingService notificationRoutingService;

    public List<MissionEligibleEmployeeDto> eligibleEmployees(Long callerId)      // inchangé (copier l'actuel)

    public MissionDto create(CreateMissionRequest req, Long callerId) {
        assertInScope(callerId, req.getEmployeeUserId());
        assertPeriod(req.getStartDate(), req.getEndDate());
        assertDestination(req.getScope(), req.getDestinationPaysId(), req.getCountryLabel());
        assertNoOverlap(req.getEmployeeUserId(), req.getStartDate(), req.getEndDate(), null);
        Mission m = Mission.builder().paysId(paysIdOf(req.getEmployeeUserId()))
                .employeeUserId(req.getEmployeeUserId()).createdBy(callerId)
                .title(req.getTitle().trim()).details(trimToNull(req.getDetails()))
                .startDate(req.getStartDate()).endDate(req.getEndDate()).scope(req.getScope())
                .destinationPaysId(req.getDestinationPaysId()).countryLabel(trimToNull(req.getCountryLabel()))
                .city(req.getCity().trim()).status(MissionStatus.PENDING_VALIDATION).build();
        Mission saved = missionRepo.save(m);
        history.mission(saved, null, MissionStatus.PENDING_VALIDATION, callerId, "Mission créée");
        return mapper.toDto(saved, false);
    }

    @Transactional(readOnly = true)
    public List<MissionDto> list(MissionFilter f, Long callerId) {
        List<Mission> base;
        if (access.seesAllOfScope()) {
            List<Long> paysIds = tenantService.resolvePaysList(f.paysId());
            base = paysIds == null ? missionRepo.findAllByOrderByStartDateDesc()
                                   : missionRepo.findByPaysIdInOrderByStartDateDesc(paysIds);
        } else {
            base = missionRepo.findByCreatedByOrderByStartDateDesc(callerId);
        }
        return mapper.toDtos(base.stream().filter(m -> matches(m, f)).toList());
    }

    @Transactional(readOnly = true)
    public List<MissionCalendarEventDto> calendar(MissionFilter f, Long callerId)  // list(f) puis map en événements
                                                                                  // (from/to = chevauchement, voir matches)

    public MissionDto update(Long id, CreateMissionRequest req, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_EDIT_MISSION);
        if (m.getStatus() == MissionStatus.VALIDATED
                && (!m.getStartDate().equals(req.getStartDate()) || !m.getEndDate().equals(req.getEndDate())
                    || !m.getEmployeeUserId().equals(req.getEmployeeUserId()))) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION,
                    "Mission validée : utilisez « Reporter » pour changer les dates ; le collaborateur ne change plus");
        }
        if (m.getStatus() != MissionStatus.PENDING_VALIDATION && m.getStatus() != MissionStatus.VALIDATED) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Mission non modifiable au statut " + m.getStatus());
        }
        if (!m.getEmployeeUserId().equals(req.getEmployeeUserId())) assertInScope(callerId, req.getEmployeeUserId());
        assertPeriod(req.getStartDate(), req.getEndDate());
        assertDestination(req.getScope(), req.getDestinationPaysId(), req.getCountryLabel());
        assertNoOverlap(req.getEmployeeUserId(), req.getStartDate(), req.getEndDate(), m.getId());
        var before = tracker.snapshot(m);
        m.setEmployeeUserId(req.getEmployeeUserId()); m.setPaysId(paysIdOf(req.getEmployeeUserId()));
        m.setTitle(req.getTitle().trim()); m.setDetails(trimToNull(req.getDetails()));
        m.setStartDate(req.getStartDate()); m.setEndDate(req.getEndDate()); m.setScope(req.getScope());
        m.setDestinationPaysId(req.getDestinationPaysId()); m.setCountryLabel(trimToNull(req.getCountryLabel()));
        m.setCity(req.getCity().trim()); m.setUpdatedAt(OffsetDateTime.now());
        Mission saved = missionRepo.save(m);
        tracker.record(before, saved, callerId);
        return mapper.toDto(saved, true);
    }

    public MissionDto validate(Long id, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_VALIDATE_MISSION);
        requireStatus(m, MissionStatus.PENDING_VALIDATION);
        m.setStatus(MissionStatus.VALIDATED); stampDecision(m, callerId, null);
        Mission saved = missionRepo.save(m);
        history.mission(saved, MissionStatus.PENDING_VALIDATION, MissionStatus.VALIDATED, callerId, "Mission validée");
        notifyValidated(saved, callerId);
        return mapper.toDto(saved, true);
    }

    public MissionDto refuse(Long id, String reason, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_REFUSE_MISSION);
        requireStatus(m, MissionStatus.PENDING_VALIDATION);
        assertReason(reason, "Motif de refus obligatoire");
        m.setStatus(MissionStatus.REFUSED); stampDecision(m, callerId, reason.trim());
        Mission saved = missionRepo.save(m);
        history.mission(saved, MissionStatus.PENDING_VALIDATION, MissionStatus.REFUSED, callerId, "Mission refusée — " + reason.trim());
        return mapper.toDto(saved, true);
    }

    public MissionDto postpone(Long id, PostponeMissionRequest req, Long callerId) {
        Mission m = load(id);
        access.require(m, callerId, PermissionCatalog.RH_POSTPONE_MISSION);
        if (m.getStatus() != MissionStatus.PENDING_VALIDATION && m.getStatus() != MissionStatus.VALIDATED) {
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Report impossible au statut " + m.getStatus());
        }
        assertReason(req.getReason(), "Motif de report obligatoire");
        assertPeriod(req.getStartDate(), req.getEndDate());
        assertNoOverlap(m.getEmployeeUserId(), req.getStartDate(), req.getEndDate(), m.getId());
        MissionStatus from = m.getStatus();
        var before = tracker.snapshot(m);
        m.setStartDate(req.getStartDate()); m.setEndDate(req.getEndDate());
        m.setStatus(MissionStatus.PENDING_VALIDATION); m.setUpdatedAt(OffsetDateTime.now());
        if (m.getExpenseStatus() == MissionExpenseStatus.PENDING_FINANCE) {
            m.setExpenseStatus(MissionExpenseStatus.DRAFT);
            history.expenses(m, MissionExpenseStatus.PENDING_FINANCE, MissionExpenseStatus.DRAFT, callerId,
                    "Frais retirés de la validation financière : mission reportée");
        }
        Mission saved = missionRepo.save(m);
        tracker.record(before, saved, callerId);
        history.mission(saved, from, MissionStatus.PENDING_VALIDATION, callerId, "Mission reportée — " + req.getReason().trim());
        return mapper.toDto(saved, true);
    }

    @Transactional(readOnly = true) public MissionDto getById(Long id, Long callerId)
        // RH : access.canSee ; desk frais / finance : access.inCountryScope && (BILLETERIE || FACT_APPROVE) ; sinon MISSION_NOT_FOUND

    @Transactional(readOnly = true) public List<MissionDto> listMine(Long callerId)          // findVisibleToEmployee
    @Transactional(readOnly = true) public MissionDto getForEmployee(Long id, Long callerId) // employé + statut VALIDATED/COMPLETED, sinon NOT_FOUND
    @Transactional(readOnly = true) public List<MissionCalendarEventDto> myCalendar(Long callerId, LocalDate from, LocalDate to) // findEmployeeCalendar

    /** RG13, appelé par MissionCompletionJob. Retourne le nombre de missions terminées. */
    public int completeFinished(LocalDate today) {
        List<Mission> done = missionRepo.findByStatusAndEndDateBefore(MissionStatus.VALIDATED, today);
        for (Mission m : done) {
            m.setStatus(MissionStatus.COMPLETED);
            missionRepo.save(m);
            history.mission(m, MissionStatus.VALIDATED, MissionStatus.COMPLETED, null, "Terminée automatiquement après la date de retour");
        }
        return done.size();
    }
```
`mission/MissionHistoryWriter.java` (@Component, `@RequiredArgsConstructor`, champ `MissionStatusHistoryRepository historyRepo`) :

```java
    public void mission(Mission m, MissionStatus from, MissionStatus to, Long actorId, String notes) {
        save(m, "MISSION", from == null ? null : from.name(), to.name(), actorId, notes);
    }
    public void expenses(Mission m, MissionExpenseStatus from, MissionExpenseStatus to, Long actorId, String notes) {
        save(m, "EXPENSES", from == null ? null : from.name(), to.name(), actorId, notes);
    }
    private void save(Mission m, String kind, String from, String to, Long actorId, String notes) {
        historyRepo.save(MissionStatusHistory.builder().missionId(m.getId()).kind(kind)
                .fromStatus(from).toStatus(to).actorUserId(actorId).notes(notes).build());
    }
```

Helpers privés du service : `load`, `requireStatus`, `stampDecision(m, actor, reason)` (pose `decidedBy/At/decisionReason`), `assertInScope`, `assertPeriod`, `assertDestination`, `assertNoOverlap`, `assertReason`, `paysIdOf`, `trimToNull` — copiés de la version actuelle. `matches(m, f)` :

```java
    private static boolean matches(Mission m, MissionFilter f) {
        if (f == null) return true;
        if (f.employeeId() != null && !f.employeeId().equals(m.getEmployeeUserId())) return false;
        if (f.scope() != null && f.scope() != m.getScope()) return false;
        if (f.status() != null && !f.status().isEmpty() && !f.status().contains(m.getStatus())) return false;
        if (f.from() != null && m.getEndDate().isBefore(f.from())) return false;
        if (f.to() != null && m.getStartDate().isAfter(f.to())) return false;
        return true;
    }
```

`notifyValidated(Mission m, Long actorId)` : même envoi que l'ancien `notifyApproved` (eventCode `MISSION_APPROVED`, `subjectUserId` = collaborateur, `link("/self-service")`) avec les variables `employeeName, title, type ("Nationale"/"Internationale"), destination, startDate, endDate (dd/MM/yyyy), duration, details (dash), actorName`.

- [ ] **Step 5 : `MissionMapper`** (@Component) : `toDto(Mission, boolean withDetail)` et `toDtos(List<Mission>)` — reprendre `userRows`, `nameOf`, `addIfPresent` de l'ancien service ; ajouter le nom du pays de rattachement (`SELECT id, nom FROM Pays WHERE id IN (…)` — vérifier le nom réel de la table/colonne : `grep -rn "FROM Pays\|FROM pays" src/main/java | head -3`) ; `expenseTotal` = somme des lignes (`lineRepo.findByMissionIdIn` en lot pour les listes) ; `destinationLabel` = `city` + (`countryLabel` ou nom du pays `destinationPaysId`). Avec `withDetail` : `history` (kind inclus), `changes` (`changeRepo`), `expenseLines`, `lastFinanceRefusal` (dernier historique `EXPENSES` `PENDING_FINANCE → DRAFT` dont l'acteur ≠ null et la note commence par « Refus finance »).

- [ ] **Step 6 : Run** `./mvnw -q test -Dtest='MissionServiceV3Test,MissionAccessTest,MissionChangeTrackerTest'` → PASS.

---

## Task 6 : `MissionExpenseService` (frais + finance) — TDD

**Files:** Create `service/MissionExpenseService.java`, Test `MissionExpenseServiceTest.java`

- [ ] **Step 1 : Tests** (Mockito ; `access` réel sur `tenantService` mocké scope TN ; `store` mocké)
1. `save_onValidatedMission_createsDraft_withCurrencyAndLines` — `as("RH_MANAGE_MISSION_BILLETERIE")`, mission `VALIDATED`, `expenseStatus null`, 2 lignes → `expenseStatus DRAFT`, `expenseCurrency "EUR"`, `lineRepo.saveAll` 2 lignes, historique EXPENSES `null → DRAFT`.
2. `save_onPendingValidationOrRefused_isInvalid` (RG01) → `MISSION_INVALID_TRANSITION`.
3. `save_whilePendingFinance_isLocked` → `MISSION_EXPENSES_LOCKED`.
4. `save_afterFinanceValidated_goesBackToDraft` (décision 5) → `FINANCE_VALIDATED` → `DRAFT`, historique avec note « Frais modifiés après validation financière ».
5. `save_removesMissingLines_andTheirFiles` — ligne existante id 3 absente de la requête → `lineRepo.deleteAll([3])`, `store.delete(path3)`.
6. `submit_needsAtLeastOneLine_andDraft` — 0 ligne → `MISSION_EXPENSES_MISSING` ; `DRAFT` → `PENDING_FINANCE`, `expenseSubmittedBy == DESK`.
7. `financeApprove_byTheSubmitter_isRefused` → `MISSION_FOUR_EYES`.
8. `financeApprove_setsFinanceValidated` — `as("FACT_APPROVE_MISSION_COST")`, autre utilisateur → `FINANCE_VALIDATED`, `financeDecidedBy`.
9. `financeReject_needsReason_backToDraft_reasonKept` (RG12) → `DRAFT`, `financeNotes`, historique EXPENSES note « Refus finance — motif ».
10. `financeQueue_onlySubmitted` (RG03) — appelle `findByExpenseStatusAndPaysIdInOrderByStartDateAsc(PENDING_FINANCE, [TN])`.
11. `attachment_upload_onlyWhenEditable` — upload sur `PENDING_FINANCE` → `MISSION_EXPENSES_LOCKED` ; sur `DRAFT` → `store.save`, champs de la ligne remplis, ancien fichier supprimé. Upload sur `FINANCE_VALIDATED` → repasse en `DRAFT` (même règle que save).
12. `attachment_download_financeOrDesk_inScope` — mission EG → `MISSION_NOT_FOUND`.

- [ ] **Step 2 : Run** → FAIL.

- [ ] **Step 3 : Implémentation** — méthodes :

```java
@Service @Transactional @RequiredArgsConstructor
public class MissionExpenseService {
    private final MissionRepository missionRepo;
    private final MissionExpenseLineRepository lineRepo;
    private final MissionAccess access;
    private final MissionHistoryWriter history;
    private final MissionAttachmentStore store;
    private final MissionMapper mapper;
    private final TenantService tenantService;

    private static final Set<MissionStatus> ELIGIBLE = EnumSet.of(MissionStatus.VALIDATED, MissionStatus.COMPLETED);

    @Transactional(readOnly = true)
    public List<MissionDto> listEligible(List<Long> requestedPaysIds)     // findByStatusIn(…AndPaysIdIn) ; resolvePaysList

    public MissionDto save(Long missionId, SaveMissionExpensesRequest req, Long callerId) {
        Mission m = editable(missionId);
        Map<Long, MissionExpenseLine> existing = lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(missionId)
                .stream().collect(Collectors.toMap(MissionExpenseLine::getId, l -> l));
        Set<Long> kept = new HashSet<>();
        List<MissionExpenseLine> toSave = new ArrayList<>();
        for (var in : req.getLines()) {
            MissionExpenseLine line = in.id() == null ? null : existing.get(in.id());
            if (in.id() != null && line == null) throw new AppException(ErrorCode.MISSION_NOT_FOUND, "Ligne de frais inconnue : " + in.id());
            if (line == null) line = MissionExpenseLine.builder().missionId(missionId).createdBy(callerId).build();
            else { kept.add(line.getId()); line.setUpdatedBy(callerId); line.setUpdatedAt(OffsetDateTime.now()); }
            line.setCategory(in.category()); line.setDescription(trimToNull(in.description()));
            line.setAmount(in.amount()); line.setExpenseDate(in.expenseDate()); line.setComment(trimToNull(in.comment()));
            toSave.add(line);
        }
        List<MissionExpenseLine> removed = existing.values().stream().filter(l -> !kept.contains(l.getId())).toList();
        removed.forEach(l -> store.delete(l.getAttachmentPath()));
        if (!removed.isEmpty()) lineRepo.deleteAll(removed);
        lineRepo.saveAll(toSave);
        m.setExpenseCurrency(req.getCurrency());
        backToDraft(m, callerId, "Frais enregistrés en brouillon");
        return mapper.toDto(missionRepo.save(m), true);
    }

    public MissionDto submit(Long missionId, Long callerId) {
        Mission m = load(missionId);
        access.requireDesk(m, PermissionCatalog.RH_MANAGE_MISSION_BILLETERIE);
        requireEligible(m);
        if (m.getExpenseStatus() != MissionExpenseStatus.DRAFT) throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Seuls des frais en brouillon peuvent être soumis");
        if (lineRepo.findByMissionIdOrderByExpenseDateAscIdAsc(missionId).isEmpty()) throw new AppException(ErrorCode.MISSION_EXPENSES_MISSING, "Ajoutez au moins une dépense avant de soumettre");
        m.setExpenseStatus(MissionExpenseStatus.PENDING_FINANCE);
        m.setExpenseSubmittedBy(callerId); m.setExpenseSubmittedAt(OffsetDateTime.now());
        Mission saved = missionRepo.save(m);
        history.expenses(saved, MissionExpenseStatus.DRAFT, MissionExpenseStatus.PENDING_FINANCE, callerId, "Frais soumis pour validation financière");
        return mapper.toDto(saved, true);
    }

    public MissionDto uploadAttachment(Long missionId, Long lineId, MultipartFile file, Long callerId) {
        Mission m = editable(missionId);
        MissionExpenseLine line = lineOf(missionId, lineId);
        var stored = store.save(missionId, lineId, file);
        store.delete(line.getAttachmentPath());
        line.setAttachmentPath(stored.relativePath()); line.setAttachmentName(stored.name());
        line.setAttachmentContentType(stored.contentType()); line.setUpdatedBy(callerId); line.setUpdatedAt(OffsetDateTime.now());
        lineRepo.save(line);
        backToDraft(m, callerId, "Justificatif ajouté");
        return mapper.toDto(missionRepo.save(m), true);
    }

    @Transactional(readOnly = true)
    public MissionAttachmentStore.Payload downloadAttachment(Long missionId, Long lineId) {
        Mission m = load(missionId);
        if (!access.inCountryScope(m) || !(access.has(PermissionCatalog.RH_MANAGE_MISSION_BILLETERIE)
                || access.has(MissionAccess.FACT_APPROVE_MISSION_COST))) {
            throw new AppException(ErrorCode.MISSION_NOT_FOUND, "Mission introuvable : id=" + missionId);
        }
        MissionExpenseLine line = lineOf(missionId, lineId);
        if (line.getAttachmentPath() == null) throw new AppException(ErrorCode.MISSION_ATTACHMENT_INVALID, "Aucun justificatif sur cette dépense");
        return store.read(line.getAttachmentPath(), line.getAttachmentName(), line.getAttachmentContentType());
    }

    @Transactional(readOnly = true)
    public List<MissionDto> financeQueue(List<Long> requestedPaysIds)   // RG03 : PENDING_FINANCE seulement

    public MissionDto financeApprove(Long missionId, String notes, Long callerId) {
        Mission m = pendingFinance(missionId, callerId);
        m.setExpenseStatus(MissionExpenseStatus.FINANCE_VALIDATED);
        stampFinance(m, callerId, notes);
        Mission saved = missionRepo.save(m);
        history.expenses(saved, MissionExpenseStatus.PENDING_FINANCE, MissionExpenseStatus.FINANCE_VALIDATED, callerId, "Frais validés financièrement");
        return mapper.toDto(saved, true);
    }

    public MissionDto financeReject(Long missionId, String notes, Long callerId) {
        if (!StringUtils.hasText(notes)) throw new AppException(ErrorCode.MISSION_REASON_REQUIRED, "Motif de refus obligatoire");
        Mission m = pendingFinance(missionId, callerId);
        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        stampFinance(m, callerId, notes);
        Mission saved = missionRepo.save(m);
        history.expenses(saved, MissionExpenseStatus.PENDING_FINANCE, MissionExpenseStatus.DRAFT, callerId, "Refus finance — " + notes.trim());
        return mapper.toDto(saved, true);
    }

    /** Frais modifiables : mission validée/terminée, frais NULL / DRAFT / FINANCE_VALIDATED (décision 5). */
    private Mission editable(Long missionId) {
        Mission m = load(missionId);
        access.requireDesk(m, PermissionCatalog.RH_MANAGE_MISSION_BILLETERIE);
        requireEligible(m);
        if (m.getExpenseStatus() == MissionExpenseStatus.PENDING_FINANCE)
            throw new AppException(ErrorCode.MISSION_EXPENSES_LOCKED, "Frais en attente de validation financière : non modifiables");
        return m;
    }

    private void backToDraft(Mission m, Long callerId, String note) {
        MissionExpenseStatus from = m.getExpenseStatus();
        if (from == MissionExpenseStatus.DRAFT) return;
        m.setExpenseStatus(MissionExpenseStatus.DRAFT);
        history.expenses(m, from, MissionExpenseStatus.DRAFT, callerId,
                from == MissionExpenseStatus.FINANCE_VALIDATED ? "Frais modifiés après validation financière : à resoumettre" : note);
    }

    private Mission pendingFinance(Long missionId, Long callerId) {
        Mission m = load(missionId);
        access.requireDesk(m, MissionAccess.FACT_APPROVE_MISSION_COST);
        if (m.getExpenseStatus() != MissionExpenseStatus.PENDING_FINANCE)
            throw new AppException(ErrorCode.MISSION_INVALID_TRANSITION, "Ces frais n'attendent pas de décision financière");
        if (Objects.equals(m.getExpenseSubmittedBy(), callerId))
            throw new AppException(ErrorCode.MISSION_FOUR_EYES, "Vous avez soumis ces frais : un autre financier doit les valider");
        return m;
    }
    // requireEligible (RG01 → MISSION_INVALID_TRANSITION), lineOf (ligne de CETTE mission, sinon NOT_FOUND), load,
    // stampFinance (financeDecidedBy/At/Notes), trimToNull
}
```

- [ ] **Step 4 : Run** `./mvnw -q test -Dtest=MissionExpenseServiceTest` → PASS.

---

## Task 7 : contrôleur, permissions, jobs — commit backend

**Files:** Rewrite `controller/MissionController.java` ; Modify `PermissionCatalog`, `PermissionDescriptions`, `PresenceStatusJob` ; Create `mission/MissionCompletionJob.java`

- [ ] **Step 1 : Contrôleur** — endpoints du design (`/api/hr/missions`). Garder `actorId(auth)` actuel. Points précis :

```java
    @GetMapping
    @PreAuthorize("hasAnyAuthority('RH_CREATE_MISSION','RH_VIEW_MISSIONS','RH_VIEW_ALL_MISSIONS')")
    public List<MissionDto> list(@RequestParam(required = false) List<Long> paysId,
                                 @RequestParam(required = false) Long employeeId,
                                 @RequestParam(required = false) MissionScope scope,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(required = false) List<MissionStatus> status,
                                 Authentication auth) {
        return service.list(new MissionFilter(paysId, employeeId, scope, from, to, status), actorId(auth));
    }
    // GET /calendar : mêmes paramètres, from/to obligatoires → service.calendar(...)
    // POST "" RH_CREATE_MISSION · PUT /{id} RH_EDIT_MISSION · POST /{id}/validate RH_VALIDATE_MISSION
    // POST /{id}/refuse RH_REFUSE_MISSION (@Valid MissionDecisionRequest) · POST /{id}/postpone RH_POSTPONE_MISSION (@Valid PostponeMissionRequest)
    // GET /expenses RH_MANAGE_MISSION_BILLETERIE (paysId) → expenseService.listEligible
    // PUT /{id}/expenses RH_MANAGE_MISSION_BILLETERIE (@Valid SaveMissionExpensesRequest)
    // POST /{id}/expenses/submit RH_MANAGE_MISSION_BILLETERIE
    // POST /{id}/expenses/lines/{lineId}/attachment (consumes multipart, @RequestPart("file")) RH_MANAGE_MISSION_BILLETERIE
    // GET /{id}/expenses/lines/{lineId}/attachment hasAnyAuthority(BILLETERIE, FACT_APPROVE_MISSION_COST) →
    //     ResponseEntity<byte[]> avec Content-Type du fichier et Content-Disposition inline; filename*=UTF-8''<nom encodé>
    // GET /pending-finance, POST /{id}/finance-approve, POST /{id}/finance-reject : FACT_APPROVE_MISSION_COST → expenseService
    // GET /my, /my/calendar, /my/{id} : sans permission (service vérifie)
    // GET /{id} : hasAnyAuthority(CREATE, VIEW, VIEW_ALL, BILLETERIE, FACT_APPROVE_MISSION_COST) — déclaré EN DERNIER
```
Supprimer tous les autres endpoints (liste du design).

- [ ] **Step 2 : Permissions** — `PermissionCatalog` : ajouter les constantes

```java
    public static final String RH_EDIT_MISSION     = "RH_EDIT_MISSION";
    public static final String RH_VALIDATE_MISSION = "RH_VALIDATE_MISSION";
    public static final String RH_REFUSE_MISSION   = "RH_REFUSE_MISSION";
    public static final String RH_POSTPONE_MISSION = "RH_POSTPONE_MISSION";
```
et le groupe `new PermGroup("Missions", List.of(RH_CREATE_MISSION, RH_VIEW_MISSIONS, RH_VIEW_ALL_MISSIONS, RH_EDIT_MISSION, RH_VALIDATE_MISSION, RH_REFUSE_MISSION, RH_POSTPONE_MISSION, RH_MANAGE_MISSION_BILLETERIE))`. Vérifier les autres listes du fichier qui énumèrent les codes (ex. ensemble « ALL » ou validation) : `grep -n "RH_VIEW_ALL_MISSIONS" src/main/java -r` et ajouter les 4 codes partout où `RH_VIEW_ALL_MISSIONS` apparaît. `PermissionDescriptions` : libellés FR — « Ajouter une mission », « Consulter ses missions (créées par soi) », « Consulter les missions du périmètre pays », « Modifier une mission », « Valider une mission », « Refuser une mission », « Reporter une mission », « Affecter et soumettre les frais des missions ».

- [ ] **Step 3 : Jobs**

`PresenceStatusJob` : remplacer l'appel `findApprovedCovering(userIds, MissionStatus.APPROVED, today)` par `findCovering(userIds, EnumSet.of(MissionStatus.VALIDATED, MissionStatus.COMPLETED), today)` (une mission terminée ne couvre plus aujourd'hui ; la garder dans la liste est sans effet et évite un trou le jour même de la clôture).

`mission/MissionCompletionJob.java` :
```java
@Slf4j @Component @RequiredArgsConstructor
public class MissionCompletionJob {
    private final MissionService missionService;

    /** RG13 : chaque nuit, les missions validées dont la date de retour est passée deviennent « Terminée ». */
    @Scheduled(cron = "0 15 0 * * *")
    public void run() {
        int n = missionService.completeFinished(LocalDate.now());
        if (n > 0) log.info("Missions terminées automatiquement : {}", n);
    }
}
```
Vérifier que `@EnableScheduling` est actif (`grep -rn "EnableScheduling" src/main/java`) — il l'est pour PresenceStatusJob.

- [ ] **Step 4 : Compiler, tester, commit**

```bash
cd /c/Temp/rh-v3
./mvnw -q -DskipTests compile
./mvnw -q test -Dtest='Mission*Test'
./mvnw -q test 2>&1 | tail -30     # attendu : seulement les 18 échecs préexistants
git add -A src/main/java/com/daf360/rh src/test/java/com/daf360/rh/mission
git status --short                  # relire : uniquement des fichiers missions / permissions / ErrorCode / PresenceStatusJob
git commit -m "feat(missions): v3 selon la specification - statut mission / frais, decision RH, report, lignes de frais, justificatifs locaux, finance

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
(`git add -A` limité aux deux dossiers ci-dessus pour inclure les suppressions ; relire `git status` avant le commit.)

---

## Task 8 : rh-frontend — modèle, service, droits, menu

**Files:** `modules/missions/mission.model.ts`, `mission.service.ts`, `mission-display.ts`, Create `mission-access.ts` ; `layout/hr-shell.component.ts` ; `app.routes.ts` ; `missions.routes.ts` ; `shared/permission-labels.const.ts` ; i18n.

- [ ] **Step 1 : `mission.model.ts`** — refléter le DTO de la Task 5 :

```ts
export type MissionStatus = 'PENDING_VALIDATION' | 'VALIDATED' | 'REFUSED' | 'COMPLETED';
export type MissionExpenseStatus = 'DRAFT' | 'PENDING_FINANCE' | 'FINANCE_VALIDATED';
export type MissionScope = 'NATIONAL' | 'INTERNATIONAL';
export type MissionExpenseCategory = 'TRANSPORT' | 'LODGING' | 'MEALS' | 'PER_DIEM' | 'OTHER';
export const MISSION_CURRENCIES = ['TND', 'EUR', 'USD', 'EGP'] as const;

export interface MissionExpenseLine {
  id: number | null; category: MissionExpenseCategory; description: string | null; amount: number;
  expenseDate: string; comment: string | null; attachmentName: string | null; hasAttachment: boolean;
}
export interface MissionHistoryEntry { id: number; kind: 'MISSION' | 'EXPENSES'; fromStatus: string | null; toStatus: string;
  actorUserId: number | null; actorName: string | null; notes: string | null; createdAt: string; }
export interface MissionChange { id: number; field: string; oldValue: string | null; newValue: string | null;
  actorUserId: number | null; actorName: string | null; createdAt: string; }
export interface Mission {
  id: number; paysId: number | null; employeeUserId: number; employeeName: string | null; employeeRoleName: string | null;
  employeePaysName: string | null; createdBy: number; createdByName: string | null;
  title: string; details: string | null; startDate: string; endDate: string; durationDays: number;
  scope: MissionScope; destinationPaysId: number | null; countryLabel: string | null; city: string; destinationLabel: string;
  status: MissionStatus; decidedBy: number | null; decidedByName: string | null; decidedAt: string | null; decisionReason: string | null;
  expenseStatus: MissionExpenseStatus | null; expenseCurrency: string | null; expenseTotal: number | null;
  expenseSubmittedBy: number | null; expenseSubmittedByName: string | null; expenseSubmittedAt: string | null;
  financeDecidedByName: string | null; financeDecidedAt: string | null; financeNotes: string | null; lastFinanceRefusal: string | null;
  expenseLines?: MissionExpenseLine[]; history?: MissionHistoryEntry[]; changes?: MissionChange[];
  createdAt: string; updatedAt: string | null;
}
export interface MissionPayload { employeeUserId: number; title: string; details: string | null; startDate: string; endDate: string;
  scope: MissionScope; destinationPaysId: number | null; countryLabel: string | null; city: string; }
export interface MissionFilter { paysId?: string; employeeId?: number; scope?: MissionScope; from?: string; to?: string; status?: MissionStatus[]; }
export interface MissionCalendarEvent { id: number; title: string; startDate: string; endDate: string; employeeName: string;
  scope: MissionScope; status: MissionStatus; destinationLabel: string; }
export interface SaveMissionExpensesPayload { currency: string; lines: Omit<MissionExpenseLine, 'attachmentName' | 'hasAttachment'>[]; }
```
Garder `MissionEligibleEmployee` tel quel. Supprimer `MissionChangeRequest`, `MissionExpensePayload`.

- [ ] **Step 2 : `mission.service.ts`** — méthodes : `eligibleEmployees()`, `list(f: MissionFilter)`, `calendar(f: MissionFilter & {from: string; to: string})`, `get(id)`, `create(p)`, `update(id, p)`, `validate(id)`, `refuse(id, notes)`, `postpone(id, {startDate, endDate, reason})`, `expenses(pays?)`, `saveExpenses(id, p)`, `submitExpenses(id)`, `uploadAttachment(id, lineId, file)` (FormData champ `file`), `attachmentUrl(id, lineId)` → ouverture via `http.get(..., {responseType: 'blob'})` puis `URL.createObjectURL` (le jeton passe par l'intercepteur ; un simple lien `<a href>` n'aurait pas le jeton). Construire les `HttpParams` en ignorant les valeurs vides et en répétant `status`.

- [ ] **Step 3 : `mission-access.ts`**

```ts
export const MISSION_PERMS = {
  CREATE: 'RH_CREATE_MISSION', VIEW: 'RH_VIEW_MISSIONS', VIEW_ALL: 'RH_VIEW_ALL_MISSIONS',
  EDIT: 'RH_EDIT_MISSION', VALIDATE: 'RH_VALIDATE_MISSION', REFUSE: 'RH_REFUSE_MISSION',
  POSTPONE: 'RH_POSTPONE_MISSION', EXPENSES: 'RH_MANAGE_MISSION_BILLETERIE',
} as const;
export const MISSIONS_PAGE = [MISSION_PERMS.CREATE, MISSION_PERMS.VIEW, MISSION_PERMS.VIEW_ALL];

/** Actions proposées sur une mission, selon les droits ET le statut (le serveur re-vérifie tout). */
export function missionActions(m: Mission, has: (code: string) => boolean) {
  const pending = m.status === 'PENDING_VALIDATION', validated = m.status === 'VALIDATED';
  return {
    validate: pending && has(MISSION_PERMS.VALIDATE),
    refuse:   pending && has(MISSION_PERMS.REFUSE),
    postpone: (pending || validated) && has(MISSION_PERMS.POSTPONE),
    edit:     (pending || validated) && has(MISSION_PERMS.EDIT),
  };
}
```
(`has` = la fonction de permission utilisée par les autres écrans — voir comment `missions-list.component.ts` lit les permissions aujourd'hui : `grep -n "hasPermission\|permissions" src/app/modules/missions/missions-list.component.ts` et réutiliser le même store.)

- [ ] **Step 4 : `mission-display.ts`** — libellés / classes de badge pour les 4 statuts mission et 3 statuts frais (+ « Non saisis »), catégories (`Transport`, `Hébergement`, `Restauration`, `Indemnités journalières`, `Autres frais`), type (`Nationale` / `Internationale`), noms de champs de `MissionChange.field` (`city` → « Ville de destination », `startDate` → « Date de départ », etc.). Mettre à jour `mission-display.spec.ts` en conséquence.

- [ ] **Step 5 : Menu et routes** — `hr-shell.component.ts`, groupe `missions` :
  - `missions-manage` : libellé `NAV.MISSIONS_MANAGE` (« Gestion des missions »), route `missions`, permissions `MISSIONS_PAGE` ;
  - `missions-history` : `NAV.MISSIONS_HISTORY` (« Historique des missions »), route `missions/historique`, `MISSIONS_PAGE` ;
  - `missions-expenses` : `NAV.MISSIONS_EXPENSES` (« Frais des missions »), route `missions/frais`, `['RH_MANAGE_MISSION_BILLETERIE']` ;
  - permissions du groupe = union.
  `app.routes.ts` : la route `missions` accepte `[...MISSIONS_PAGE, 'RH_MANAGE_MISSION_BILLETERIE']` (le guard enfant de `frais` restreint) ; remplacer la route `billeterie` par `{ path: 'billeterie', redirectTo: 'missions/frais', pathMatch: 'full' }`. `missions.routes.ts` : `''` (liste, guard `MISSIONS_PAGE`), `historique` (guard `MISSIONS_PAGE`), `frais` (guard `RH_MANAGE_MISSION_BILLETERIE`, `loadComponent` `./frais/mission-expenses-page.component`). Reprendre le guard/`data.permissions` utilisé par les autres routes du fichier.
  `permission-labels.const.ts` : 4 nouveaux codes + nouveau libellé de BILLETERIE.

- [ ] **Step 6 : i18n FR/EN** (`assets/i18n/fr.json`, `en.json`) : `NAV.MISSIONS_MANAGE`, `NAV.MISSIONS_EXPENSES` ; supprimer `NAV.MISSIONS_CURRENT`, `NAV.BILLETERIE` si plus utilisés (`grep -rn "NAV.BILLETERIE\|NAV.MISSIONS_CURRENT" src`).

- [ ] **Step 7 :** pas de build ici (composants pas encore adaptés) ; enchaîner Task 9.

---

## Task 9 : rh-frontend — Gestion des missions (liste, actions, formulaire, calendrier)

**Files:** `missions-list.component.{ts,html}`, `sections/missions-cards-section.component.ts`, `sections/missions-table-section.component.ts`, `mission-form-modal.component.ts`, Create `mission-decision-dialog.component.ts`, `missions-calendar.component.ts`, `mission-detail-drawer.component.ts`

- [ ] **Step 1 : Liste** — `missions-list.component.ts` : charger `service.list({...filtres, status: filtreStatut ?? ['PENDING_VALIDATION','VALIDATED']})`. Filtres (signals) : collaborateur (select sur `eligibleEmployees()` + « Tous »), pays (drapeaux de la barre, comme aujourd'hui), type, période (du / au), statut (multi). Bascule de vue : `cards | table | calendar` (mémoriser comme aujourd'hui cartes/tableau). Colonnes du tableau dans l'ordre §3.1 : Collaborateur, Pays (`employeePaysName`), Type, Destination (`destinationLabel`), Départ, Retour, Objet (`title`), Créée par, Statut, Actions.
- [ ] **Step 2 : Actions dans la carte et la ligne** — boutons « Valider », « Refuser », « Reporter », « Modifier », « Consulter » selon `missionActions(m, has)`. « Valider » : confirmation intégrée à la carte (bouton → « Confirmer la validation ? Oui / Non », pas de `confirm()`), puis `service.validate(id)` → remplacer la mission dans la liste + toast « Mission validée — le collaborateur est notifié ». « Refuser » / « Reporter » → `MissionDecisionDialogComponent`.
- [ ] **Step 3 : `mission-decision-dialog.component.ts`** — composant standalone, `input mode: 'refuse' | 'postpone'`, `input mission`, `output done(Mission)`. Refus : textarea motif (obligatoire, max 1000). Report : nouvelles dates départ / retour (préremplies, retour ≥ départ) + motif obligatoire ; bandeau si `mission.status === 'VALIDATED'` : « La mission repassera en attente de validation RH et devra être revalidée. » ; bandeau si `expenseStatus === 'PENDING_FINANCE'` : « Les frais soumis reviendront en brouillon. ». Reprendre le style de l'ancien `billeterie/mission-decision-modal.component.ts` (à supprimer ensuite).
- [ ] **Step 4 : Formulaire** — `mission-form-modal.component.ts` (création et modification) : champs §3.2 dans l'ordre : Collaborateur, Pays de rattachement (lecture seule : `paysId` du collaborateur choisi → nom), Type, Pays de destination (national = pays du collaborateur, non modifiable ; international = liste des pays connus + saisie libre `countryLabel` comme aujourd'hui), Ville, Départ, Retour, Objet (`title`), Commentaire (`details`). Supprimer responsable et adresse. En modification d'une mission `VALIDATED` : collaborateur et dates désactivés avec l'aide « Pour changer les dates, utilisez Reporter ».
- [ ] **Step 5 : Calendrier** — `missions-calendar.component.ts` standalone, sans dépendance : `input month` (Date), `input events: MissionCalendarEvent[]`, `output openMission(id)`, `output monthChange(Date)`. Grille 7 colonnes (lundi → dimanche) sur les semaines du mois ; chaque mission est une barre par semaine qu'elle couvre (début/fin coupés aux bords de la semaine, coins arrondis seulement aux vraies dates de début/fin), libellé « Collaborateur — Destination », couleur `--mission-national` / `--mission-international`, style barré/atténué si `REFUSED`, info-bulle avec dates complètes et type ; boutons « ‹ Mois précédent », « Mois suivant › », « Aujourd'hui ». La liste charge `service.calendar({...filtres, from: 1er jour affiché, to: dernier jour affiché})` quand la vue calendrier est active ; filtres du calendrier = pays, collaborateur, type, statut (refusées incluses par défaut, §3.4). Clic → `MissionDetailDrawerComponent`.
- [ ] **Step 6 : Détail** — `mission-detail-drawer.component.ts` : en-tête (statut mission + statut frais), bloc mission §3.1, bloc décision (décidée par / le / motif), bloc frais (total + devise + statut, lien vers Frais des missions si droit), onglet « Historique » : chronologie fusionnée `history` (statuts, avec `kind`) + `changes` (« Ville de destination : Sfax → Sousse »), triée par date, avec acteur et date-heure (RG10).
- [ ] **Step 7 : Build**

```bash
cd /c/Temp/rhf-v3 && npx ng build --configuration development 2>&1 | tail -20
```
Expected : erreurs seulement dans `modules/billeterie/**` et `missions-history` (traités Task 10). Ne pas committer encore.

---

## Task 10 : rh-frontend — Historique et Frais des missions ; suppression billeterie ; commit

**Files:** `missions-history.component.{ts,html}`, Create `frais/mission-expenses-page.component.{ts,html}`, `frais/mission-expense-editor.component.ts` ; Delete `modules/billeterie/**` ; `shared/guide/guide-pages.ts`, `shared/guide/help-content.ts`.

- [ ] **Step 1 : Historique** — `service.list({...filtres})` sans filtre de statut par défaut (tous statuts, §4), colonnes : Collaborateur, Destination, Type, Départ, Retour, Objet, Statut, Créée par, Décidée par ; clic → drawer en lecture seule (aucun bouton d'action, §4 « lecture seule »).
- [ ] **Step 2 : Page Frais** — `mission-expenses-page.component` : `service.expenses(pays)`, colonnes §5.1 : Collaborateur, Destination, Type, Départ, Retour, Durée (j), Statut des frais (`Non saisis` si null), Total, Devise ; filtre statut des frais ; bouton « Saisir les frais » / « Modifier les frais » / « Consulter » (si `PENDING_FINANCE`).
- [ ] **Step 3 : Éditeur** — `mission-expense-editor.component` (drawer/modal) : sélecteur de devise (obligatoire avant la 1ʳᵉ ligne, RG11 ; changer la devise est permis tant que les frais sont modifiables, avec l'aide « les montants ne sont pas convertis ») ; tableau de lignes éditables (Type, Description, Montant, Date, Justificatif, Commentaire, supprimer) ; « Ajouter une dépense » ; total calculé en direct dans la devise. Justificatif : après le premier enregistrement (la ligne a un `id`), bouton « Joindre » (input file `accept=".pdf,.jpg,.jpeg,.png"`, 10 Mo, message clair sinon) → `uploadAttachment` ; nom du fichier cliquable → ouverture en blob. Boutons « Enregistrer en brouillon » (`saveExpenses`) et « Soumettre pour validation » (`saveExpenses` puis `submitExpenses`). Bandeaux : motif du dernier refus finance (`lastFinanceRefusal`) ; si `FINANCE_VALIDATED` : « Ces frais sont validés par la finance. Toute modification les remettra en brouillon et ils devront être soumis de nouveau. » ; si `PENDING_FINANCE` : lecture seule « En attente de validation financière ».
- [ ] **Step 4 : Supprimer billeterie et aides**

```bash
cd /c/Temp/rhf-v3
git rm -r src/app/modules/billeterie
grep -rn "billeterie\|BILLETERIE" src/app --include=*.ts | grep -v "RH_MANAGE_MISSION_BILLETERIE"
```
Mettre à jour `guide-pages.ts` (entrées `missions`, `missions-expenses` à la place de `billeterie`) et `help-content.ts` (FAQ : créer, valider/refuser/reporter, calendrier, saisir et soumettre les frais, refus finance → brouillon) + clés i18n correspondantes FR/EN.
- [ ] **Step 5 : Build + tests + commit**

```bash
npx ng build --configuration development 2>&1 | tail -20     # Expected: build OK
npx ng test --watch=false --include='src/app/modules/missions/**/*.spec.ts' 2>&1 | tail -15   # si Karma/Jest configuré ; sinon noter « pas de runner »
git add src/app/modules/missions src/app/app.routes.ts src/app/layout/hr-shell.component.ts src/app/shared src/assets/i18n
git status --short
git commit -m "feat(missions): v3 - Gestion des missions (valider/refuser/reporter dans la carte, calendrier), Historique, Frais des missions (lignes, justificatifs, brouillon/soumission)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 11 : facturation-frontend — validation finance

**Files:** `C:\Temp\factf-v3\src\app\modules\cost\missions\*`

- [ ] **Step 1 :** lire `mission-approval.service.ts` et `mission-approval-item.ts` ; adapter le modèle au nouveau `MissionDto` (champs Task 5 : `expenseStatus`, `expenseCurrency`, `expenseTotal`, `expenseSubmittedByName`, `expenseLines`, `destinationLabel`, `employeePaysName`, `scope`). Endpoints inchangés : `GET /pending-finance`, `POST /{id}/finance-approve`, `POST /{id}/finance-reject` ; ajouter `GET /{id}` (détail avec lignes) et le téléchargement blob `GET /{id}/expenses/lines/{lineId}/attachment`.
- [ ] **Step 2 :** liste (cartes + tableau) — colonnes §6.1 : Collaborateur, Pays, Destination, Type, Dates, Montant total, Devise, Soumis par, Statut (« En attente de validation financière »). Supprimer l'affichage des anciens champs (billet, hôtel, avance, retrait d'argent…).
- [ ] **Step 3 :** détail — tableau des lignes (Type, Description, Date, Montant, Commentaire, Justificatif → ouverture blob), total ; « Valider » ; « Refuser » avec motif obligatoire et le texte « Les frais reviendront en brouillon au responsable RH. ». Afficher l'erreur 403 « Vous avez soumis ces frais… » renvoyée par le serveur (quatre yeux).
- [ ] **Step 4 :** build + commit

```bash
cd /c/Temp/factf-v3 && npx ng build --configuration development 2>&1 | tail -15
git add src/app/modules/cost/missions
git commit -m "feat(cost): validation finance des frais de mission v3 - lignes de depense, justificatifs, refus vers brouillon

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 12 : shell — Self-Service en lecture seule

**Files:** `C:\Temp\shell-v3\src\app\pages\self-service\my-missions.service.ts`, `components/my-missions-drawer.component.ts`, `components/my-missions-history.component.ts`, i18n du shell.

- [ ] **Step 1 :** supprimer `requestChange` / `requestCancellation` du service et tous les boutons / formulaires associés ; adapter le modèle (statuts `VALIDATED` → « Validée » / `COMPLETED` → « Terminée », `scope`, `destinationLabel`, `durationDays`, `details`).
- [ ] **Step 2 :** carte / détail §7 : Objet, Type (Nationale / Internationale), Destination, Départ, Retour, Durée, Statut, Informations complémentaires (`details`). Aucun montant de frais.
- [ ] **Step 3 :** vérifier qu'aucun autre écran du shell n'appelle les endpoints supprimés : `grep -rn "change-request\|cancel-request\|PENDING_HR\|APPROVED" src/app --include=*.ts | grep -i mission`.
- [ ] **Step 4 :** build + commit

```bash
cd /c/Temp/shell-v3 && npx ng build --configuration development 2>&1 | tail -15
git add src/app/pages/self-service src/assets/i18n
git commit -m "feat(self-service): missions en lecture seule (spec v3) - plus de demandes de modification / annulation

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 13 : vérification de bout en bout (local)

- [ ] **Step 1 :** reconstruire l'image rh-service locale depuis le worktree (même procédure que la v2 : `docker compose` dev, contexte pointé sur `C:\Temp\rh-v3`) et vérifier le démarrage (`docker logs` : pas d'erreur Hibernate de validation de schéma).
- [ ] **Step 2 :** parcours API avec des JWT de test (scratchpad, comme pour la v2), utilisateurs locaux distincts : RH créateur (A), RH validateur (B), finance (C), collaborateur (E) :
  1. A crée → `PENDING_VALIDATION` ; 2. A valide sa propre mission → `VALIDATED` + notification (journal LogMailServiceImpl + table des notifications in-app) ; 3. A reporte → `PENDING_VALIDATION`, 2 lignes `mission_changes` ; 4. B revalide → `VALIDATED`, 2ᵉ notification ; 5. A modifie la ville → 1 ligne `mission_changes` ; tentative de changer les dates → 422 ; 6. B enregistre 3 lignes en EUR → `DRAFT` ; upload d'un PDF → fichier présent sous `uploads/hr/missions/<id>/` ; 7. B soumet → `PENDING_FINANCE` ; B tente une modification → 409 ; 8. C ne voit la mission dans `/pending-finance` qu'après la soumission (RG03) ; B (soumetteur) tente `finance-approve` avec le droit finance → 403 quatre yeux ; 9. C refuse sans motif → 400, avec motif → `DRAFT` + `lastFinanceRefusal` ; 10. B corrige, resoumet ; C valide → `FINANCE_VALIDATED` ; 11. B modifie une ligne → `DRAFT` ; 12. E : `/my` montre la mission (lecture seule), pas les missions refusées ; 13. utilisateur sans `RH_VIEW_ALL_MISSIONS` ne voit que ses missions créées ; mission d'un autre pays → 404 ; 14. `completeFinished` : mettre une mission de test au passé et appeler le job (ou attendre 00:15) → `COMPLETED`.
- [ ] **Step 3 :** builds Docker de production des 3 fronts (comme la v2). Navigateur : non vérifiable (connexion Microsoft) — le dire dans le rapport.
- [ ] **Step 4 :** nettoyer les missions de test locales créées par le parcours (script dans le scratchpad, pas dans le dépôt).

---

## Self-review (couverture du design)
- Statuts séparés, transitions, report avec frais en attente → Tasks 0, 5, 6.
- Permissions axe 1/axe 2, quatre yeux finance seulement → Tasks 0, 2, 6, 7.
- Traçabilité RG02/RG04/RG10/RG12 → Tasks 0, 3, 5, 6 (historique `kind`).
- Notification à la validation RH + revalidation (RG06/RG09) → Tasks 0, 5.
- Lignes de frais, devise unique (RG11), justificatifs locaux (RG08), brouillon/soumission, modifiable après validation finance → Tasks 0, 4, 6, 10.
- Terminée automatique (RG13) + présence → Task 7.
- Écrans §2.1, §3.1–3.4, §4, §5, §6, §7 → Tasks 8–12.
- Conversion des données + suppression des scripts de test → Task 0.
- Suppressions (demandes collaborateur, annulation, responsable, adresse, avance) → Tasks 1, 5, 7, 9, 12.
