# Gestion des stages V1 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implémenter TOUT le module « Gestion des stages » V1 décrit par la spécification du 16/12/2026 (§1 à §9, RG1 à RG7, 8 décisions) et par le design `docs/superpowers/specs/2026-12-18-internships-v1-design.md` : référentiel stagiaires + stages, statuts calculés avec statuts manuels prioritaires, clôture, date effective de fin, deux appréciations, documents, liste, planning, tableau de bord, paramètre d'horizon, encadrant en Self-Service.

**Architecture:** rh-service porte tout le métier dans un nouveau paquet `com.daf360.rh.internship` (règles, accès, statut, séquences, horloge par pays, stockage des documents, mapper, requêtes SQL) + trois services (`InternshipService`, `InternDocumentService`, `InternshipQueryService`), un service encadrant (`SupervisorInternService`), un service de paramètres (`HrSettingService`) et un contrôleur `/api/hr/internships`. Migration V156 dans daf360-sql (tables, listes, permissions, déclencheurs d'audit). rh-frontend gagne un module `modules/internships` (menu RH › Stages) et une carte d'administration ; le shell gagne « Mes stagiaires » dans le Self-Service.

**Tech Stack:** Spring Boot 4 / JPA / JdbcTemplate / SQL Server 2022 (rh-service), JUnit 5 + Mockito + AssertJ, Angular standalone + signals + `@khalilrebhiitec/daf360` (rh-frontend, shell), ngx-translate, T-SQL (daf360-sql).

---

## Règles de travail (toutes les tâches)

- **Local uniquement** : jamais de `git push`. `git add` avec chemins explicites (jamais `git add .` / `-A`). Messages de commit
  en français, terminés par la ligne `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Worktrees (branche `feature/internships` partout) : `C:\Temp\rh-stg` (rh-service), `C:\Temp\rhf-stg` (rh-frontend),
  `C:\Temp\shell-stg` (shell), `C:\Temp\sql-stg` (daf360-sql). **rh-service, rh-frontend et shell sont empilés sur la branche
  missions v3 non fusionnée** (`feature/missions-spec-v3`) : ne pas rebaser, ne pas fusionner ; le signaler au déploiement.
- Base : **locale seulement**. Lecture : `bash "$S/q.sh" DAF360_HR "SELECT …"` ; fichier : `bash "$S/qfile.sh" DAF360_HR C:/Temp/…` (chemin
  au format `C:/`), avec `S=C:/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad`.
  Ne jamais afficher de mot de passe. Aucune écriture distante (.233 / .19).
- Tests rh-service : `cd /c/Temp/rh-stg && ./mvnw -q test -Dtest=<Classe>` ; suite complète : 18 échecs préexistants connus
  (missions v3) — comparer à cette liste, ne rien « réparer » hors périmètre.
- Fronts : jamais `ng build` dans un dépôt servi par `ng serve`. Les worktrees `C:\Temp\*-stg` ne sont pas servis :
  `npx ng build --configuration development` y est autorisé.
- Erreurs : rh-service renvoie un ProblemDetail ; les fronts lisent `error.detail` (helper `errorMessage` des missions).
- Les contrôles de saisie sont faits **dans le service** avec des messages français explicites (un `@Valid` produit
  seulement « Validation failed ») : les DTO de requête ne portent pas d'annotations jakarta.validation.
- Pas de `TBD` : si un nom réel diffère de ce plan (colonne, composant de la lib), adapter au réel et le noter dans le
  rapport de tâche.

---

## Décisions de conception prises par ce plan (à confirmer par le contrôleur)

1. **Devise de la gratification** : rh-service n'a aucune devise par pays (`PaysForSyncDto` le dit). Règle : paramètre
   `parameter_sets` clé `DEVISE` du pays (Administration › Paramètres) s'il existe, sinon repli par code ISO aligné sur
   `DAF360_PAYROLL.payroll_countries` (TN → TND, EG → USD), sinon pas de devise ; saisir un montant sans devise
   résoluble → 422 explicite. Le repli du pipeline candidats (`PipelineService.currencyOf` : EG → EGP) n'est PAS modifié
   (incohérence existante, signalée).
2. **Paramètre d'horizon** : `parameter_sets` existe mais est par pays (`pays_id` NOT NULL) et sert aux signataires de
   documents → nouvelle table globale `hr_settings` (design). Lecture : tous les codes stages ou `ADMIN_LISTS` ; écriture :
   `ADMIN_LISTS` (même droit que les 4 listes). Carte d'administration « Stages » gatée `ADMIN_LISTS`.
3. **Permissions** : les 4 codes sont accordés aux rôles qui ont `HR_CREATE_PROFILE` (création de collaborateur) ou
   `ADMIN_ROLES`. En local : Administrateur (1), Chargé RH (2), DRH (5), Ressources Humaines (12), Super Admin (22).
4. **Lecture** : chacun des 4 codes ouvre la consultation (un rôle « date de fin seule » doit voir le dossier pour agir).
   `/supervisors` est ouvert aux mêmes codes (filtre « Encadrant » de la liste), pas seulement à MANAGE.
5. **Pays du stagiaire** : choisi à la création parmi les pays du périmètre qui ont au moins un département actif
   (`/pays-options`), défaut = pays de l'utilisateur ; **non modifiable ensuite** (les départements sont par pays).
6. **Encadrant actif** : vérifié à la création et à chaque changement d'encadrant ; un encadrant devenu inactif reste
   accepté si on modifie le stage sans le changer. Le Self-Service liste aussi les stages des dossiers archivés (lecture
   seule, appréciation non modifiable).
7. **Chevauchement** : deux stages non annulés d'un même stagiaire ne peuvent pas se chevaucher (409).
8. **Archivage** : autorisé quel que soit le statut, avec avertissement côté écran si le stage courant est en préparation,
   en cours ou suspendu. Dossier archivé = lecture seule pour tout (y compris documents et appréciation encadrant), sauf
   « Désarchiver ».
9. **Transitions** : suspendre si statut calculé ∈ {En préparation, En cours} ; annuler si ∈ {En préparation, En cours,
   Suspendu} ; reprendre si statut manuel posé ; clôturer si aucun statut manuel et pas déjà clôturé ; rouvrir si clôturé.
   Date effective et appréciations : tout stage d'un dossier non archivé. Modification du bloc C : tout stage d'un dossier
   non archivé.
10. **Historique** : `internship_history` reçoit aussi `intern_id` (les événements de dossier — archivage, document sans
    stage, modification A+B — n'ont pas de stage) ; événements ajoutés au design : `INTERN_UPDATED`, `INTERNSHIP_CREATED`,
    `REOPENED`. Colonne `supervisor_appraisal_by` ajoutée (l'encadrant peut changer).
11. **Liste** : une ligne par stagiaire = son stage le plus récent (`start_date` puis `id` décroissants) ; tous les filtres
    (type, département, encadrant, statut, période) portent sur ce stage. Période = chevauchement avec
    [`start_date`, date de fin effective]. « Afficher les archivés » = archivés inclus (avec badge).
12. **Tableau de bord** : compte tous les stages du périmètre (dossiers archivés inclus — ils font l'historique des
    « Terminés ») ; listes « prochainement » : en préparation qui commencent dans [aujourd'hui, +N] ; en cours dont la fin
    effective tombe dans [aujourd'hui, +N].
13. **Niveau d'études** : nouvelle liste `STUDY_LEVEL` (année en cours : L1…M2, Ing 1-3…) plutôt que `EDUCATION_LEVEL`
    (diplôme visé, recrutement) — sémantiques différentes.
14. **Suppression d'une valeur de liste utilisée** : clés étrangères vers `configurable_list_values` + contrôle préalable
    dans `ConfigurableListService.deleteListValue` (409 `LIST_VALUE_IN_USE` avec message « utilisée par des stagiaires »).
15. **Déclencheurs d'audit** (`audit_trail`, mécanisme V126) posés sur `interns`, `internships`, `intern_documents`,
    `hr_settings`.

---

## Structure des fichiers

**daf360-sql (`C:\Temp\sql-stg`)**
- Create `db-rh/migration/V156__internships.sql`

**rh-service (`C:\Temp\rh-stg`, racine `src/main/java/com/daf360/rh/`)**
- Create `domain/enums/InternshipStatus.java`, `domain/enums/InternshipManualStatus.java`, `domain/enums/InternshipEvent.java`
- Create `domain/Intern.java`, `domain/Internship.java`, `domain/InternDocument.java`, `domain/InternshipHistory.java`, `domain/HrSetting.java`
- Create `repository/InternRepository.java`, `repository/InternshipRepository.java`, `repository/InternDocumentRepository.java`,
  `repository/InternshipHistoryRepository.java`, `repository/HrSettingRepository.java`
- Create `internship/InternshipStatusCalculator.java`, `internship/InternshipClock.java`, `internship/InternSequenceService.java`,
  `internship/InternAccess.java`, `internship/InternRules.java`, `internship/InternshipCurrency.java`,
  `internship/InternDocumentStore.java`, `internship/InternLookups.java`, `internship/InternMapper.java`,
  `internship/InternHistoryWriter.java`, `internship/InternListUsage.java`
- Create `service/InternshipService.java`, `service/InternDocumentService.java`, `service/InternshipQueryService.java`,
  `service/SupervisorInternService.java`, `service/HrSettingService.java`
- Create `controller/InternshipController.java`
- Create DTO `dto/internship/` : `InternIdentityRequest`, `InternshipRequest`, `CreateInternRequest`, `ReasonRequest`,
  `DateRequest`, `TextRequest`, `InternshipSettingsDto`, `InternListRowDto`, `InternFilter`, `InternDossierDto`,
  `InternshipDto`, `InternDocumentDto`, `InternHistoryEntryDto`, `PlanningItemDto`, `PlanningFilter`, `DashboardDto`,
  `CountDto`, `SupervisorOptionDto`, `PaysOptionDto`, `MyInternDto`, `DocumentFilter`
- Modify `common/PermissionCatalog.java`, `common/PermissionDescriptions.java`, `exception/ErrorCode.java`,
  `lists/ConfigurableListService.java`
- Tests `src/test/java/com/daf360/rh/internship/` : `InternshipStatusCalculatorTest`, `InternshipClockTest`,
  `InternSequenceServiceTest`, `InternAccessTest`, `InternRulesTest`, `InternshipCurrencyTest`, `InternDocumentStoreTest`,
  `InternshipServiceTest`, `InternDocumentServiceTest`, `InternshipQueryServiceTest`, `SupervisorInternServiceTest`,
  `HrSettingServiceTest` ; Modify `src/test/java/com/daf360/rh/lists/ConfigurableListServiceTest.java`

**rh-frontend (`C:\Temp\rhf-stg`, racine `src/app/`)**
- Create `modules/internships/internship.model.ts`, `internship.service.ts`, `internship-access.ts`,
  `internship-display.ts`, `internship-display.spec.ts`, `internships.routes.ts`
- Create `modules/internships/dashboard/internships-dashboard.component.ts`
- Create `modules/internships/list/interns-list.component.ts`, `list/interns-list.component.html`
- Create `modules/internships/form/intern-identity-fields.component.ts`, `form/internship-fields.component.ts`,
  `form/intern-new-page.component.ts`, `form/intern-edit-modal.component.ts`, `form/internship-modal.component.ts`
- Create `modules/internships/dossier/intern-dossier.component.ts`, `dossier/intern-dossier.component.html`,
  `dossier/internship-card.component.ts`, `dossier/internship-action-dialog.component.ts`,
  `dossier/intern-documents-panel.component.ts`
- Create `modules/internships/documents/intern-documents-page.component.ts`, `documents/document-upload-modal.component.ts`
- Create `modules/internships/planning/internships-planning.component.ts`, `planning/planning-columns.component.ts`,
  `planning/planning-timeline.component.ts`, `planning/planning-timeline.ts`, `planning/planning-timeline.spec.ts`
- Create `modules/admin/internship-settings-admin.component.ts`
- Modify `app.routes.ts`, `layout/hr-shell.component.ts`, `modules/admin/admin.component.ts`,
  `modules/admin/admin-access.ts`, `modules/admin/models/admin.model.ts`, `shared/permission-labels.const.ts`,
  `shared/guide/guide-pages.ts`, `shared/guide/help-content.ts`, `public/assets/i18n/fr.json`, `public/assets/i18n/en.json`

**shell (`C:\Temp\shell-stg`, racine `src/app/pages/self-service/`)**
- Create `my-interns.service.ts`, `components/my-interns-drawer.component.ts`, `components/my-interns-history.component.ts`
- Modify `self-service.component.ts` ; `public/assets/i18n/fr.json`, `en.json` (+ `ar.json` : mêmes clés en anglais)

---

## Task 0 : daf360-sql — V156

**Files:** Create `C:\Temp\sql-stg\db-rh\migration\V156__internships.sql`

- [ ] **Step 1 : Écrire V156 (complet)**

```sql
-- =============================================================================
-- V156__internships.sql
-- Module « Gestion des stages » V1 (spécification du 16/12/2026 ; design daf360-rh-service
-- docs/superpowers/specs/2026-12-18-internships-v1-design.md).
--   1. paramètres globaux RH (hr_settings) + horizon « prochainement » (15 jours) ;
--   2. séquences annuelles STG-AAAA-NNNN / ST-AAAA-NNNN ;
--   3. stagiaires, stages, documents, historique ;
--   4. listes paramétrables INTERNSHIP_TYPE, STUDY_LEVEL, SCHOOL, INTERN_DOCUMENT_TYPE ;
--   5. permissions RH_VIEW_INTERNS, RH_MANAGE_INTERNS, RH_DELETE_INTERN_DOCUMENTS, RH_SET_INTERNSHIP_END_DATE ;
--   6. déclencheurs d'audit (audit_trail, mécanisme V126).
-- V155 est réservée par la branche missions v3. Re-exécutable. Appliquer AVANT rh-service.
-- Les utilisateurs doivent se reconnecter (nouvelles permissions dans le JWT).
-- =============================================================================
SET NOCOUNT ON;

-- ── 1. Paramètres globaux ────────────────────────────────────────────────────
IF OBJECT_ID('dbo.hr_settings') IS NULL
BEGIN
    CREATE TABLE dbo.hr_settings (
        setting_key    NVARCHAR(100)     NOT NULL,
        setting_value  NVARCHAR(500)     NOT NULL,
        description    NVARCHAR(500)     NULL,
        updated_by     BIGINT            NULL,
        updated_at     DATETIMEOFFSET(6) NOT NULL CONSTRAINT DF_HrSettings_Updated DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT PK_hr_settings PRIMARY KEY (setting_key)
    );
END
IF NOT EXISTS (SELECT 1 FROM dbo.hr_settings WHERE setting_key = 'INTERNSHIP_UPCOMING_DAYS')
    INSERT INTO dbo.hr_settings (setting_key, setting_value, description)
    VALUES ('INTERNSHIP_UPCOMING_DAYS', '15', N'Stages — horizon « prochainement » du tableau de bord, en jours');
GO

-- ── 2. Séquences ─────────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.intern_sequences') IS NULL
BEGIN
    CREATE TABLE dbo.intern_sequences (
        kind        NVARCHAR(20) NOT NULL,
        [year]      INT          NOT NULL,
        last_value  INT          NOT NULL,
        CONSTRAINT PK_intern_sequences PRIMARY KEY (kind, [year]),
        CONSTRAINT CK_InternSequences_Kind CHECK (kind IN ('INTERN','INTERNSHIP'))
    );
END
GO

-- ── 3. Stagiaires, stages, documents, historique ────────────────────────────
IF OBJECT_ID('dbo.interns') IS NULL
BEGIN
    CREATE TABLE dbo.interns (
        id                    BIGINT IDENTITY(1,1) NOT NULL,
        pays_id               BIGINT              NOT NULL,
        matricule             NVARCHAR(20)        NOT NULL,
        last_name             NVARCHAR(100)       NOT NULL,
        first_name            NVARCHAR(100)       NOT NULL,
        phone                 NVARCHAR(30)        NOT NULL,
        email                 NVARCHAR(255)       NOT NULL,
        id_number             NVARCHAR(50)        NULL,
        birth_date            DATE                NULL,
        address               NVARCHAR(500)       NULL,
        school_value_id       BIGINT              NULL,
        school_label          NVARCHAR(255)       NULL,
        specialty             NVARCHAR(255)       NOT NULL,
        study_level_value_id  BIGINT              NOT NULL,
        academic_year         NVARCHAR(9)         NOT NULL,
        archived              BIT                 NOT NULL CONSTRAINT DF_Interns_Archived DEFAULT 0,
        archived_at           DATETIMEOFFSET(6)   NULL,
        archived_by           BIGINT              NULL,
        created_by            BIGINT              NOT NULL,
        created_at            DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_Interns_Created DEFAULT SYSDATETIMEOFFSET(),
        updated_by            BIGINT              NULL,
        updated_at            DATETIMEOFFSET(6)   NULL,
        CONSTRAINT PK_interns PRIMARY KEY (id),
        CONSTRAINT UQ_Interns_Matricule UNIQUE (matricule),
        CONSTRAINT FK_Interns_Pays FOREIGN KEY (pays_id) REFERENCES dbo.pays(id),
        CONSTRAINT FK_Interns_School FOREIGN KEY (school_value_id) REFERENCES dbo.configurable_list_values(id),
        CONSTRAINT FK_Interns_StudyLevel FOREIGN KEY (study_level_value_id) REFERENCES dbo.configurable_list_values(id),
        CONSTRAINT CK_Interns_School CHECK (school_value_id IS NOT NULL OR NULLIF(LTRIM(RTRIM(school_label)), '') IS NOT NULL)
    );
    CREATE INDEX IX_Interns_Pays ON dbo.interns(pays_id, archived);
END
GO

IF OBJECT_ID('dbo.internships') IS NULL
BEGIN
    CREATE TABLE dbo.internships (
        id                       BIGINT IDENTITY(1,1) NOT NULL,
        intern_id                BIGINT              NOT NULL,
        reference                NVARCHAR(20)        NOT NULL,
        type_value_id            BIGINT              NOT NULL,
        subject                  NVARCHAR(500)       NOT NULL,
        department_id            BIGINT              NOT NULL,
        supervisor_user_id       BIGINT              NOT NULL,
        start_date               DATE                NOT NULL,
        end_date                 DATE                NOT NULL,
        actual_end_date          DATE                NULL,
        stipend_amount           DECIMAL(18,3)       NULL,
        stipend_currency         NVARCHAR(3)         NULL,
        comment                  NVARCHAR(2000)      NULL,
        manual_status            NVARCHAR(20)        NULL,
        manual_status_reason     NVARCHAR(1000)      NULL,
        manual_status_by         BIGINT              NULL,
        manual_status_at         DATETIMEOFFSET(6)   NULL,
        closed                   BIT                 NOT NULL CONSTRAINT DF_Internships_Closed DEFAULT 0,
        closed_by                BIGINT              NULL,
        closed_at                DATETIMEOFFSET(6)   NULL,
        hr_appraisal             NVARCHAR(4000)      NULL,
        hr_appraisal_by          BIGINT              NULL,
        hr_appraisal_at          DATETIMEOFFSET(6)   NULL,
        supervisor_appraisal     NVARCHAR(4000)      NULL,
        supervisor_appraisal_by  BIGINT              NULL,
        supervisor_appraisal_at  DATETIMEOFFSET(6)   NULL,
        created_by               BIGINT              NOT NULL,
        created_at               DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_Internships_Created DEFAULT SYSDATETIMEOFFSET(),
        updated_by               BIGINT              NULL,
        updated_at               DATETIMEOFFSET(6)   NULL,
        CONSTRAINT PK_internships PRIMARY KEY (id),
        CONSTRAINT UQ_Internships_Reference UNIQUE (reference),
        CONSTRAINT FK_Internships_Intern FOREIGN KEY (intern_id) REFERENCES dbo.interns(id),
        CONSTRAINT FK_Internships_Type FOREIGN KEY (type_value_id) REFERENCES dbo.configurable_list_values(id),
        CONSTRAINT FK_Internships_Department FOREIGN KEY (department_id) REFERENCES dbo.departments(id),
        CONSTRAINT FK_Internships_Supervisor FOREIGN KEY (supervisor_user_id) REFERENCES dbo.Users(id),
        CONSTRAINT CK_Internships_Period CHECK (end_date > start_date),
        CONSTRAINT CK_Internships_ActualEnd CHECK (actual_end_date IS NULL OR actual_end_date >= start_date),
        CONSTRAINT CK_Internships_Stipend CHECK (stipend_amount IS NULL OR stipend_amount >= 0),
        CONSTRAINT CK_Internships_ManualStatus CHECK (manual_status IS NULL OR manual_status IN ('SUSPENDED','CANCELLED')),
        CONSTRAINT CK_Internships_ManualReason CHECK (manual_status IS NULL OR manual_status_reason IS NOT NULL)
    );
    CREATE INDEX IX_Internships_Intern ON dbo.internships(intern_id, start_date DESC);
    CREATE INDEX IX_Internships_Supervisor ON dbo.internships(supervisor_user_id);
    CREATE INDEX IX_Internships_Period ON dbo.internships(start_date, end_date);
END
GO

IF OBJECT_ID('dbo.intern_documents') IS NULL
BEGIN
    CREATE TABLE dbo.intern_documents (
        id             BIGINT IDENTITY(1,1) NOT NULL,
        intern_id      BIGINT              NOT NULL,
        internship_id  BIGINT              NULL,
        type_value_id  BIGINT              NOT NULL,
        file_name      NVARCHAR(255)       NOT NULL,
        content_type   NVARCHAR(150)       NOT NULL,
        size_bytes     BIGINT              NOT NULL,
        storage_path   NVARCHAR(500)       NOT NULL,
        uploaded_by    BIGINT              NOT NULL,
        uploaded_at    DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_InternDocuments_Uploaded DEFAULT SYSDATETIMEOFFSET(),
        deleted        BIT                 NOT NULL CONSTRAINT DF_InternDocuments_Deleted DEFAULT 0,
        deleted_by     BIGINT              NULL,
        deleted_at     DATETIMEOFFSET(6)   NULL,
        CONSTRAINT PK_intern_documents PRIMARY KEY (id),
        CONSTRAINT FK_InternDocuments_Intern FOREIGN KEY (intern_id) REFERENCES dbo.interns(id),
        CONSTRAINT FK_InternDocuments_Internship FOREIGN KEY (internship_id) REFERENCES dbo.internships(id),
        CONSTRAINT FK_InternDocuments_Type FOREIGN KEY (type_value_id) REFERENCES dbo.configurable_list_values(id)
    );
    CREATE INDEX IX_InternDocuments_Intern ON dbo.intern_documents(intern_id, deleted);
END
GO

IF OBJECT_ID('dbo.internship_history') IS NULL
BEGIN
    CREATE TABLE dbo.internship_history (
        id             BIGINT IDENTITY(1,1) NOT NULL,
        intern_id      BIGINT              NOT NULL,
        internship_id  BIGINT              NULL,
        event          NVARCHAR(40)        NOT NULL,
        details        NVARCHAR(2000)      NULL,
        actor_user_id  BIGINT              NULL,
        created_at     DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_InternshipHistory_Created DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT PK_internship_history PRIMARY KEY (id),
        CONSTRAINT FK_InternshipHistory_Intern FOREIGN KEY (intern_id) REFERENCES dbo.interns(id),
        CONSTRAINT FK_InternshipHistory_Internship FOREIGN KEY (internship_id) REFERENCES dbo.internships(id),
        CONSTRAINT CK_InternshipHistory_Event CHECK (event IN (
            'CREATED','INTERN_UPDATED','INTERNSHIP_CREATED','UPDATED','STATUS_MANUAL','STATUS_MANUAL_REMOVED',
            'CLOSED','REOPENED','END_DATE_SET','HR_APPRAISAL','SUPERVISOR_APPRAISAL','ARCHIVED','UNARCHIVED',
            'DOCUMENT_ADDED','DOCUMENT_DELETED'))
    );
    CREATE INDEX IX_InternshipHistory_Intern ON dbo.internship_history(intern_id, created_at);
END
GO

-- ── 4. Listes paramétrables (non par pays) ──────────────────────────────────
DECLARE @types TABLE (code VARCHAR(100), label_fr NVARCHAR(255), label_en NVARCHAR(255), descr NVARCHAR(500));
INSERT INTO @types VALUES
    ('INTERNSHIP_TYPE',      N'Type de stage',               N'Internship type',      N'Stages — type de stage (PFE, été, initiation, perfectionnement)'),
    ('STUDY_LEVEL',          N'Niveau d''études (stagiaire)', N'Study level (intern)', N'Stages — année d''études en cours du stagiaire'),
    ('SCHOOL',               N'Établissement',               N'School / university',  N'Stages — universités et écoles ; saisie libre possible dans le dossier'),
    ('INTERN_DOCUMENT_TYPE', N'Type de document stagiaire',  N'Intern document type', N'Stages — pièces du dossier stagiaire');
INSERT INTO dbo.configurable_list_types (code, label_fr, label_en, description, is_per_pays, is_system, created_at)
SELECT t.code, t.label_fr, t.label_en, t.descr, 0, 1, GETDATE()
FROM @types t
WHERE NOT EXISTS (SELECT 1 FROM dbo.configurable_list_types x WHERE x.code = t.code);

DECLARE @vals TABLE (type_code VARCHAR(100), value_code VARCHAR(100), label_fr NVARCHAR(255), label_en NVARCHAR(255), sort_order INT);
INSERT INTO @vals VALUES
    ('INTERNSHIP_TYPE', 'PFE',              N'PFE (projet de fin d''études)', N'Final-year project', 1),
    ('INTERNSHIP_TYPE', 'SUMMER',           N'Stage d''été',                  N'Summer internship',  2),
    ('INTERNSHIP_TYPE', 'INITIATION',       N'Stage d''initiation',           N'Introductory internship', 3),
    ('INTERNSHIP_TYPE', 'PERFECTIONNEMENT', N'Stage de perfectionnement',     N'Advanced internship', 4),
    ('STUDY_LEVEL', 'L1',       N'Licence 1',   N'Bachelor year 1', 1),
    ('STUDY_LEVEL', 'L2',       N'Licence 2',   N'Bachelor year 2', 2),
    ('STUDY_LEVEL', 'L3',       N'Licence 3',   N'Bachelor year 3', 3),
    ('STUDY_LEVEL', 'M1',       N'Master 1',    N'Master year 1',   4),
    ('STUDY_LEVEL', 'M2',       N'Master 2',    N'Master year 2',   5),
    ('STUDY_LEVEL', 'ING1',     N'Ingénieur 1', N'Engineering year 1', 6),
    ('STUDY_LEVEL', 'ING2',     N'Ingénieur 2', N'Engineering year 2', 7),
    ('STUDY_LEVEL', 'ING3',     N'Ingénieur 3', N'Engineering year 3', 8),
    ('STUDY_LEVEL', 'DOCTORAT', N'Doctorat',    N'PhD',             9),
    ('STUDY_LEVEL', 'BTS',      N'BTS',         N'BTS',             10),
    ('STUDY_LEVEL', 'AUTRE',    N'Autre',       N'Other',           11),
    ('INTERN_DOCUMENT_TYPE', 'CV',                    N'CV',                             N'Resume',                  1),
    ('INTERN_DOCUMENT_TYPE', 'ID_COPY',               N'Copie CIN / passeport',          N'ID card / passport copy', 2),
    ('INTERN_DOCUMENT_TYPE', 'AGREEMENT',             N'Convention de stage',            N'Internship agreement',    3),
    ('INTERN_DOCUMENT_TYPE', 'INSURANCE',             N'Attestation d''assurance',       N'Insurance certificate',   4),
    ('INTERN_DOCUMENT_TYPE', 'ASSIGNMENT_LETTER',     N'Lettre d''affectation',          N'Assignment letter',       5),
    ('INTERN_DOCUMENT_TYPE', 'REPORT',                N'Rapport de stage',               N'Internship report',       6),
    ('INTERN_DOCUMENT_TYPE', 'COMPLETION_CERTIFICATE',N'Attestation de fin de stage',    N'Completion certificate',  7);
INSERT INTO dbo.configurable_list_values (list_type_id, value_code, label_fr, label_en, is_system, pays_id, sort_order, is_active, created_at)
SELECT t.id, v.value_code, v.label_fr, v.label_en, 0, NULL, v.sort_order, 1, SYSDATETIMEOFFSET()
FROM @vals v
JOIN dbo.configurable_list_types t ON t.code = v.type_code
WHERE NOT EXISTS (SELECT 1 FROM dbo.configurable_list_values x
                  WHERE x.list_type_id = t.id AND x.value_code = v.value_code AND x.pays_id IS NULL);
PRINT CONCAT('Valeurs de listes stages ajoutées : ', @@ROWCOUNT);
GO

-- ── 5. Permissions (rôles qui créent des collaborateurs + administrateurs) ──
-- (aucune contrainte CHECK sur RolePermissions depuis V40 ; le catalogue est dans rh-service)
DECLARE @codes TABLE (code VARCHAR(100));
INSERT INTO @codes VALUES ('RH_VIEW_INTERNS'), ('RH_MANAGE_INTERNS'), ('RH_DELETE_INTERN_DOCUMENTS'), ('RH_SET_INTERNSHIP_END_DATE');
INSERT INTO dbo.RolePermissions (role_id, permission)
SELECT DISTINCT rp.role_id, c.code
FROM dbo.RolePermissions rp
CROSS JOIN @codes c
WHERE rp.permission IN ('HR_CREATE_PROFILE', 'ADMIN_ROLES')
  AND NOT EXISTS (SELECT 1 FROM dbo.RolePermissions x WHERE x.role_id = rp.role_id AND x.permission = c.code);
PRINT CONCAT('Permissions stages accordées : ', @@ROWCOUNT);
GO

-- ── 6. Déclencheurs d'audit (même corps que V126) ───────────────────────────
DECLARE @template NVARCHAR(MAX) = N'
CREATE OR ALTER TRIGGER [dbo].[trg_audit_{T}]
ON [dbo].[{T}]
AFTER INSERT, UPDATE, DELETE
AS
BEGIN
    SET NOCOUNT ON;
    DECLARE @actor NVARCHAR(200) = CAST(SESSION_CONTEXT(N''app_user'') AS NVARCHAR(200));
    DECLARE @now DATETIME2 = SYSUTCDATETIME();
    ;WITH ins AS (SELECT *, (SELECT i.* FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS row_json FROM inserted i),
          del AS (SELECT *, (SELECT d.* FOR JSON PATH, WITHOUT_ARRAY_WRAPPER) AS row_json FROM deleted d)
    INSERT INTO dbo.audit_trail (table_name, pk_json, action, old_value, new_value, changed_by, changed_at)
    SELECT ''{T}'',
           (SELECT COALESCE(ins.[{PK}], del.[{PK}]) AS [{PK}] FOR JSON PATH, WITHOUT_ARRAY_WRAPPER),
           CASE WHEN del.[{PK}] IS NULL THEN ''I'' WHEN ins.[{PK}] IS NULL THEN ''D'' ELSE ''U'' END,
           del.row_json, ins.row_json, @actor, @now
    FROM ins FULL OUTER JOIN del ON ins.[{PK}] = del.[{PK}];
END;';
DECLARE @t SYSNAME, @pk SYSNAME, @sql NVARCHAR(MAX);
DECLARE c CURSOR LOCAL FAST_FORWARD FOR
    SELECT t, pk FROM (VALUES ('interns','id'), ('internships','id'), ('intern_documents','id'), ('hr_settings','setting_key')) v(t, pk);
OPEN c;
FETCH NEXT FROM c INTO @t, @pk;
WHILE @@FETCH_STATUS = 0
BEGIN
    SET @sql = REPLACE(REPLACE(@template, N'{T}', @t), N'{PK}', @pk);
    EXEC sys.sp_executesql @sql;
    FETCH NEXT FROM c INTO @t, @pk;
END
CLOSE c;
DEALLOCATE c;
PRINT 'Déclencheurs d''audit des stages posés';
GO
```

- [ ] **Step 2 : Vérifier les noms réels utilisés** (déjà contrôlés le 2026-12-18 en local : `pays(id)`, `departments(id, pays_id, label_fr, is_active)`,
  `Users(id, fullName, email, username, isActive, is_employee, pays_id, role_id)`, `configurable_list_types(code, label_fr, label_en,
  description, is_per_pays, is_system, created_at)`, `configurable_list_values(list_type_id, value_code, label_fr, label_en, is_system,
  pays_id, sort_order, is_active, created_at)`, `RolePermissions(role_id, permission)`, `audit_trail(table_name, pk_json, action, old_value,
  new_value, changed_by, changed_at)`) — relancer pour la trace :

```bash
S=C:/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad
bash "$S/q.sh" DAF360_HR "SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_NAME IN ('departments','configurable_list_values','RolePermissions','audit_trail') ORDER BY TABLE_NAME, ORDINAL_POSITION"
bash "$S/q.sh" DAF360_HR "SELECT OBJECT_ID('dbo.interns') i, OBJECT_ID('dbo.hr_settings') s"
```
Expected : colonnes présentes ; les deux OBJECT_ID à NULL avant application.

- [ ] **Step 3 : Appliquer en local, deux fois**

```bash
bash "$S/qfile.sh" DAF360_HR C:/Temp/sql-stg/db-rh/migration/V156__internships.sql
bash "$S/qfile.sh" DAF360_HR C:/Temp/sql-stg/db-rh/migration/V156__internships.sql
bash "$S/q.sh" DAF360_HR "SELECT t.code, COUNT(v.id) n FROM configurable_list_types t LEFT JOIN configurable_list_values v ON v.list_type_id = t.id WHERE t.code IN ('INTERNSHIP_TYPE','STUDY_LEVEL','SCHOOL','INTERN_DOCUMENT_TYPE') GROUP BY t.code"
bash "$S/q.sh" DAF360_HR "SELECT r.frenchName, COUNT(*) n FROM RolePermissions rp JOIN Roles r ON r.id = rp.role_id WHERE rp.permission LIKE '%INTERN%' GROUP BY r.frenchName"
bash "$S/q.sh" DAF360_HR "SELECT name FROM sys.triggers WHERE name LIKE 'trg_audit_intern%' OR name IN ('trg_audit_hr_settings')"
bash "$S/q.sh" DAF360_HR "SELECT * FROM hr_settings"
```
Expected : 1ʳᵉ exécution « Valeurs de listes stages ajoutées : 22 », « Permissions stages accordées : 20 » (5 rôles × 4) ;
2ᵉ exécution sans erreur avec 0 et 0. Listes : INTERNSHIP_TYPE 4, STUDY_LEVEL 11, INTERN_DOCUMENT_TYPE 7, SCHOOL 0. 4 déclencheurs.
`INTERNSHIP_UPCOMING_DAYS = 15`.

- [ ] **Step 4 : Commit**

```bash
cd /c/Temp/sql-stg
git add db-rh/migration/V156__internships.sql
git commit -m "feat(hr): V156 gestion des stages - stagiaires, stages, documents, historique, sequences, listes, permissions, horizon

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 1 : rh-service — enums, entités, repositories

**Files:** `domain/enums/Internship{Status,ManualStatus,Event}.java`, `domain/{Intern,Internship,InternDocument,InternshipHistory,HrSetting}.java`,
`repository/{Intern,Internship,InternDocument,InternshipHistory,HrSetting}Repository.java`

Le profil par défaut a `ddl-auto: update` : chaque `@Column` reprend exactement le type de V156 (`nvarchar(n)`,
`DATETIMEOFFSET(6)`, `decimal(18,3)`), sinon Hibernate tenterait d'altérer les tables.

- [ ] **Step 1 : Enums**

```java
package com.daf360.rh.domain.enums;

/** Statut d'un stage (spécification §5) — CALCULÉ, jamais stocké : voir InternshipStatusCalculator. */
public enum InternshipStatus { PREPARATION, IN_PROGRESS, COMPLETED, SUSPENDED, CANCELLED }
```
```java
package com.daf360.rh.domain.enums;

/** Statuts manuels posés par le RH (§5, décision 2) : prioritaires sur le calcul automatique. */
public enum InternshipManualStatus { SUSPENDED, CANCELLED }
```
```java
package com.daf360.rh.domain.enums;

/** Événements de internship_history (RG6). Même liste que CK_InternshipHistory_Event (V156). */
public enum InternshipEvent {
    CREATED, INTERN_UPDATED, INTERNSHIP_CREATED, UPDATED, STATUS_MANUAL, STATUS_MANUAL_REMOVED,
    CLOSED, REOPENED, END_DATE_SET, HR_APPRAISAL, SUPERVISOR_APPRAISAL, ARCHIVED, UNARCHIVED,
    DOCUMENT_ADDED, DOCUMENT_DELETED
}
```

- [ ] **Step 2 : `domain/Intern.java`**

```java
package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * [dbo].[interns] (V156) — le stagiaire : référentiel séparé des collaborateurs (pas de compte, pas de
 * dossier salarié, aucun lien paie). Un stagiaire a un ou plusieurs stages (RG1, {@link Internship}).
 * Le pays est fixé à la création (les départements sont par pays) ; archivé = lecture seule (RG5).
 */
@Entity
@Table(name = "interns")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class Intern {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "pays_id", nullable = false)
    private Long paysId;

    /** STG-AAAA-NNNN, attribué à la création (InternSequenceService). */
    @Column(name = "matricule", nullable = false, length = 20, columnDefinition = "nvarchar(20)")
    private String matricule;

    @Column(name = "last_name", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String lastName;

    @Column(name = "first_name", nullable = false, length = 100, columnDefinition = "nvarchar(100)")
    private String firstName;

    @Column(name = "phone", nullable = false, length = 30, columnDefinition = "nvarchar(30)")
    private String phone;

    @Column(name = "email", nullable = false, length = 255, columnDefinition = "nvarchar(255)")
    private String email;

    @Column(name = "id_number", length = 50, columnDefinition = "nvarchar(50)")
    private String idNumber;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    @Column(name = "address", length = 500, columnDefinition = "nvarchar(500)")
    private String address;

    /** Valeur de la liste SCHOOL, ou null quand l'établissement est saisi librement ({@link #schoolLabel}). */
    @Column(name = "school_value_id")
    private Long schoolValueId;

    @Column(name = "school_label", length = 255, columnDefinition = "nvarchar(255)")
    private String schoolLabel;

    @Column(name = "specialty", nullable = false, length = 255, columnDefinition = "nvarchar(255)")
    private String specialty;

    @Column(name = "study_level_value_id", nullable = false)
    private Long studyLevelValueId;

    /** « 2026-2027 ». */
    @Column(name = "academic_year", nullable = false, length = 9, columnDefinition = "nvarchar(9)")
    private String academicYear;

    @Builder.Default
    @Column(name = "archived", nullable = false)
    private Boolean archived = false;

    @Column(name = "archived_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime archivedAt;

    @Column(name = "archived_by")
    private Long archivedBy;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "created_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime createdAt;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime updatedAt;

    @PrePersist
    void prePersist() { if (createdAt == null) createdAt = OffsetDateTime.now(); }

    public String fullName() { return (firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName); }
}
```

- [ ] **Step 3 : `domain/Internship.java`** — même style ; champs et colonnes de V156 :
  `id`, `internId` (`intern_id`), `reference` (nvarchar(20)), `typeValueId`, `subject` (nvarchar(500)), `departmentId`,
  `supervisorUserId`, `startDate`, `endDate`, `actualEndDate` (`LocalDate`), `stipendAmount` (`BigDecimal`,
  `@Column(precision = 18, scale = 3)`), `stipendCurrency` (nvarchar(3)), `comment` (nvarchar(2000)),
  `manualStatus` (`@Enumerated(EnumType.STRING)`, `InternshipManualStatus`, length 20), `manualStatusReason` (nvarchar(1000)),
  `manualStatusBy`, `manualStatusAt`, `closed` (`Boolean`, `@Builder.Default false`), `closedBy`, `closedAt`,
  `hrAppraisal` (nvarchar(4000)), `hrAppraisalBy`, `hrAppraisalAt`, `supervisorAppraisal` (nvarchar(4000)),
  `supervisorAppraisalBy`, `supervisorAppraisalAt`, `createdBy`, `createdAt`, `updatedBy`, `updatedAt` ; `@PrePersist`
  comme `Intern`. Méthode :

```java
    /** Date de fin qui compte pour le statut et les indicateurs (§4.5) : effective si saisie, sinon prévue. */
    public LocalDate effectiveEndDate() { return actualEndDate != null ? actualEndDate : endDate; }
```

- [ ] **Step 4 : `domain/InternDocument.java`** — table `intern_documents` : `id`, `internId`, `internshipId`, `typeValueId`,
  `fileName` (nvarchar(255)), `contentType` (nvarchar(150)), `sizeBytes` (`Long`), `storagePath` (nvarchar(500)),
  `uploadedBy`, `uploadedAt` (`@PrePersist` si null), `deleted` (`Boolean`, défaut false), `deletedBy`, `deletedAt`.

- [ ] **Step 5 : `domain/InternshipHistory.java`** — table `internship_history` : `id`, `internId`, `internshipId`,
  `event` (`@Enumerated(EnumType.STRING)`, `InternshipEvent`, length 40), `details` (nvarchar(2000)), `actorUserId`,
  `createdAt` (`@PrePersist`).

- [ ] **Step 6 : `domain/HrSetting.java`**

```java
package com.daf360.rh.domain;

import jakarta.persistence.*;
import lombok.*;

import java.time.OffsetDateTime;

/** [dbo].[hr_settings] (V156) — paramètres RH globaux, clé / valeur. */
@Entity
@Table(name = "hr_settings")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class HrSetting {
    public static final String INTERNSHIP_UPCOMING_DAYS = "INTERNSHIP_UPCOMING_DAYS";

    @Id
    @Column(name = "setting_key", length = 100, columnDefinition = "nvarchar(100)")
    private String key;

    @Column(name = "setting_value", nullable = false, length = 500, columnDefinition = "nvarchar(500)")
    private String value;

    @Column(name = "description", length = 500, columnDefinition = "nvarchar(500)")
    private String description;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "updated_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime updatedAt;

    @PrePersist @PreUpdate
    void touch() { updatedAt = OffsetDateTime.now(); }
}
```

- [ ] **Step 7 : Repositories**

```java
public interface InternRepository extends JpaRepository<Intern, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Intern i WHERE i.id = :id")
    Optional<Intern> findByIdForUpdate(@Param("id") Long id);
}

public interface InternshipRepository extends JpaRepository<Internship, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Internship s WHERE s.id = :id")
    Optional<Internship> findByIdForUpdate(@Param("id") Long id);

    List<Internship> findByInternIdOrderByStartDateDescIdDesc(Long internId);

    /** Self-Service encadrant : tous ses stages, le plus récent d'abord. */
    List<Internship> findBySupervisorUserIdOrderByStartDateDescIdDesc(Long supervisorUserId);

    /** Stages non annulés du stagiaire qui chevauchent [from, to] (décision 7). */
    @Query("""
            SELECT s FROM Internship s
            WHERE s.internId = :internId AND s.id <> :excludeId
              AND (s.manualStatus IS NULL OR s.manualStatus <> com.daf360.rh.domain.enums.InternshipManualStatus.CANCELLED)
              AND s.startDate <= :to
              AND COALESCE(s.actualEndDate, s.endDate) >= :from
            """)
    List<Internship> findOverlapping(@Param("internId") Long internId, @Param("from") LocalDate from,
                                     @Param("to") LocalDate to, @Param("excludeId") Long excludeId);

    long NO_EXCLUSION = -1L;
}

public interface InternDocumentRepository extends JpaRepository<InternDocument, Long> {
    List<InternDocument> findByInternIdAndDeletedFalseOrderByUploadedAtDesc(Long internId);
}

public interface InternshipHistoryRepository extends JpaRepository<InternshipHistory, Long> {
    List<InternshipHistory> findByInternIdOrderByCreatedAtDescIdDesc(Long internId);
}

public interface HrSettingRepository extends JpaRepository<HrSetting, String> {}
```
(`long NO_EXCLUSION` dans une interface est une constante implicite `public static final`, comme `MissionRepository.NO_EXCLUSION`.)

- [ ] **Step 8 : Compiler et commit**

```bash
cd /c/Temp/rh-stg && ./mvnw -q -DskipTests compile
git add src/main/java/com/daf360/rh/domain/enums/InternshipStatus.java src/main/java/com/daf360/rh/domain/enums/InternshipManualStatus.java \
  src/main/java/com/daf360/rh/domain/enums/InternshipEvent.java src/main/java/com/daf360/rh/domain/Intern.java \
  src/main/java/com/daf360/rh/domain/Internship.java src/main/java/com/daf360/rh/domain/InternDocument.java \
  src/main/java/com/daf360/rh/domain/InternshipHistory.java src/main/java/com/daf360/rh/domain/HrSetting.java \
  src/main/java/com/daf360/rh/repository/InternRepository.java src/main/java/com/daf360/rh/repository/InternshipRepository.java \
  src/main/java/com/daf360/rh/repository/InternDocumentRepository.java src/main/java/com/daf360/rh/repository/InternshipHistoryRepository.java \
  src/main/java/com/daf360/rh/repository/HrSettingRepository.java
git commit -m "feat(internships): entites et repositories du module stages (V156)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
Expected : compilation OK.

---

## Task 2 : statut calculé, horloge par pays, séquences — TDD

**Files:** Create `internship/InternshipStatusCalculator.java`, `internship/InternshipClock.java`, `internship/InternSequenceService.java` ;
Tests `InternshipStatusCalculatorTest`, `InternshipClockTest`, `InternSequenceServiceTest`.

- [ ] **Step 1 : Tests du statut** (`src/test/java/com/daf360/rh/internship/InternshipStatusCalculatorTest.java`)

```java
package com.daf360.rh.internship;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.daf360.rh.domain.enums.InternshipManualStatus.*;
import static com.daf360.rh.domain.enums.InternshipStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class InternshipStatusCalculatorTest {
    static final LocalDate START = LocalDate.of(2026, 7, 1), END = LocalDate.of(2026, 8, 31);
    static LocalDate d(int m, int day) { return LocalDate.of(2026, m, day); }

    @Test void beforeStart_isPreparation() { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, d(6, 30))).isEqualTo(PREPARATION); }
    @Test void onStartDay_isInProgress()  { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, START)).isEqualTo(IN_PROGRESS); }
    @Test void onEndDay_isInProgress()    { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, END)).isEqualTo(IN_PROGRESS); }
    @Test void afterEnd_isCompleted()     { assertThat(InternshipStatusCalculator.of(null, false, START, END, null, d(9, 1))).isEqualTo(COMPLETED); }
    @Test void closed_isCompletedEvenBeforeEnd() { assertThat(InternshipStatusCalculator.of(null, true, START, END, null, d(7, 15))).isEqualTo(COMPLETED); }
    @Test void actualEnd_replacesPlannedEnd() {
        assertThat(InternshipStatusCalculator.of(null, false, START, END, d(7, 20), d(7, 21))).isEqualTo(COMPLETED);
        assertThat(InternshipStatusCalculator.of(null, false, START, END, d(9, 15), d(9, 10))).isEqualTo(IN_PROGRESS);
    }
    @Test void suspended_winsOverDates()  { assertThat(InternshipStatusCalculator.of(SUSPENDED, false, START, END, null, d(12, 1))).isEqualTo(SUSPENDED); }
    @Test void cancelled_winsOverEverything() { assertThat(InternshipStatusCalculator.of(CANCELLED, true, START, END, null, d(7, 2))).isEqualTo(CANCELLED); }

    @Test void sqlCase_followsTheSameOrder() {
        String sql = InternshipStatusCalculator.sqlCase("t", "d.today");
        assertThat(sql).startsWith("CASE WHEN t.manual_status = 'CANCELLED' THEN 'CANCELLED'");
        assertThat(sql.indexOf("'SUSPENDED'")).isLessThan(sql.indexOf("'COMPLETED'"));
        assertThat(sql.indexOf("'COMPLETED'")).isLessThan(sql.indexOf("'PREPARATION'"));
        assertThat(sql).contains("t.closed = 1 OR d.today > COALESCE(t.actual_end_date, t.end_date)")
                       .endsWith("ELSE 'IN_PROGRESS' END");
    }
}
```

- [ ] **Step 2 : Run** `./mvnw -q test -Dtest=InternshipStatusCalculatorTest` → FAIL (classe absente).

- [ ] **Step 3 : Implémentation**

```java
package com.daf360.rh.internship;

import com.daf360.rh.domain.Internship;
import com.daf360.rh.domain.enums.InternshipManualStatus;
import com.daf360.rh.domain.enums.InternshipStatus;

import java.time.LocalDate;

/**
 * Statut d'un stage (spécification §5, décisions 2 et 3) — la SEULE règle, en Java et en T-SQL :
 * <pre>
 *  statut manuel ANNULÉ   → Annulé
 *  statut manuel SUSPENDU → Suspendu
 *  clôturé, ou aujourd'hui > fin (effective si saisie, sinon prévue) → Terminé
 *  aujourd'hui < début    → En préparation
 *  sinon                  → En cours
 * </pre>
 * « Aujourd'hui » est la date du jour dans le fuseau du pays du stagiaire (InternshipClock).
 * Toute modification se fait ici ET dans {@link #sqlCase} (liste, planning, tableau de bord).
 */
public final class InternshipStatusCalculator {

    private InternshipStatusCalculator() {}

    public static InternshipStatus of(InternshipManualStatus manual, boolean closed, LocalDate start,
                                      LocalDate plannedEnd, LocalDate actualEnd, LocalDate today) {
        if (manual == InternshipManualStatus.CANCELLED) return InternshipStatus.CANCELLED;
        if (manual == InternshipManualStatus.SUSPENDED) return InternshipStatus.SUSPENDED;
        LocalDate end = actualEnd != null ? actualEnd : plannedEnd;
        if (closed || (end != null && today.isAfter(end))) return InternshipStatus.COMPLETED;
        if (start != null && today.isBefore(start)) return InternshipStatus.PREPARATION;
        return InternshipStatus.IN_PROGRESS;
    }

    public static InternshipStatus of(Internship s, LocalDate today) {
        return of(s.getManualStatus(), Boolean.TRUE.equals(s.getClosed()), s.getStartDate(), s.getEndDate(),
                s.getActualEndDate(), today);
    }

    /** Same rule in T-SQL. {@code t} = alias of dbo.internships, {@code today} = a DATE expression. */
    public static String sqlCase(String t, String today) {
        return "CASE WHEN " + t + ".manual_status = 'CANCELLED' THEN 'CANCELLED'"
                + " WHEN " + t + ".manual_status = 'SUSPENDED' THEN 'SUSPENDED'"
                + " WHEN " + t + ".closed = 1 OR " + today + " > COALESCE(" + t + ".actual_end_date, " + t + ".end_date) THEN 'COMPLETED'"
                + " WHEN " + today + " < " + t + ".start_date THEN 'PREPARATION'"
                + " ELSE 'IN_PROGRESS' END";
    }
}
```

- [ ] **Step 4 : Tests de l'horloge** (`InternshipClockTest`) : `PaysTimezoneService` mocké (`zoneFor(179L)` → `Africa/Tunis`,
  `zoneFor(53L)` → `Africa/Cairo`, `zoneFor(999L)` → null) ; horloge fixe `Clock.fixed(Instant.parse("2026-12-31T22:30:00Z"), UTC)` :
  - `today(179L)` = 2026-12-31 (Tunis = UTC+1 → 23:30), `today(53L)` = 2027-01-01 (Caire = UTC+2 → 00:30), `today(999L)` = 2026-12-31 (UTC) ;
  - `todayTable(List.of(179L, 53L))` = `"(VALUES (CAST(179 AS bigint), CAST('2026-12-31' AS date)), (CAST(53 AS bigint), CAST('2027-01-01' AS date))) AS d(pays_id, today)"` ;
  - `todayTable(List.of())` = `"(VALUES (CAST(-1 AS bigint), CAST('2026-12-31' AS date))) AS d(pays_id, today)"`.

- [ ] **Step 5 : Implémentation de l'horloge**

```java
package com.daf360.rh.internship;

import com.daf360.rh.service.PaysTimezoneService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * « Aujourd'hui » d'un stage = la date du jour dans le fuseau du pays du stagiaire (design §5) ; UTC si le
 * pays n'a pas de fuseau. {@link #todayTable} donne la même date au SQL : une table dérivée
 * (pays_id, today) construite uniquement à partir d'identifiants Long et de dates ISO, rien du client.
 */
@Component
@RequiredArgsConstructor
public class InternshipClock {

    private final PaysTimezoneService timezones;
    private Clock clock = Clock.systemUTC();

    /** Tests only. */
    void setClock(Clock clock) { this.clock = clock; }

    public LocalDate today(Long paysId) {
        ZoneId zone = paysId == null ? null : timezones.zoneFor(paysId);
        return LocalDate.now(clock.withZone(zone != null ? zone : ZoneOffset.UTC));
    }

    public String todayTable(Collection<Long> paysIds) {
        List<Long> ids = paysIds == null ? List.of() : paysIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return "(VALUES (CAST(-1 AS bigint), CAST('" + today(null) + "' AS date))) AS d(pays_id, today)";
        }
        return ids.stream()
                .map(id -> "(CAST(" + id + " AS bigint), CAST('" + today(id) + "' AS date))")
                .collect(Collectors.joining(", ", "(VALUES ", ") AS d(pays_id, today)"));
    }
}
```

- [ ] **Step 6 : Tests des séquences** (`InternSequenceServiceTest`)

```java
class InternSequenceServiceTest {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternSequenceService seq = new InternSequenceService(jdbc);

    @Test void intern_isFormattedStgYearFourDigits() {
        when(jdbc.queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class),
                eq("INTERN"), eq(2026), eq("INTERN"), eq(2026), eq("INTERN"), eq(2026))).thenReturn(7);
        assertThat(seq.next(InternSequenceService.Kind.INTERN, 2026)).isEqualTo("STG-2026-0007");
    }
    @Test void internship_usesStPrefix() {
        when(jdbc.queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class),
                eq("INTERNSHIP"), eq(2027), eq("INTERNSHIP"), eq(2027), eq("INTERNSHIP"), eq(2027))).thenReturn(1);
        assertThat(seq.next(InternSequenceService.Kind.INTERNSHIP, 2027)).isEqualTo("ST-2027-0001");
    }
    @Test void beyond9999_isNotTruncated() {
        assertThat(InternSequenceService.format(InternSequenceService.Kind.INTERN, 2026, 12345)).isEqualTo("STG-2026-12345");
    }
    @Test void noValue_isAnInternalError() {
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
    @Test void sql_locksTheRowUntilCommit() {
        assertThat(InternSequenceService.NEXT_SQL).contains("WITH (UPDLOCK, HOLDLOCK)").contains("OUTPUT inserted.last_value");
    }
}
```

- [ ] **Step 7 : Implémentation des séquences**

```java
package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Matricule stagiaire STG-AAAA-NNNN et identifiant de stage ST-AAAA-NNNN (§4.2, RG2, décision 4) :
 * séquences annuelles globales dans dbo.intern_sequences. La ligne (kind, year) est verrouillée
 * (UPDLOCK, HOLDLOCK) jusqu'au commit de la transaction appelante : deux créations simultanées
 * n'obtiennent jamais le même numéro. Un numéro n'est perdu ou réattribué que si la création qui
 * l'a pris est annulée — il n'a alors été porté par aucun stagiaire. L'année est celle du jour
 * dans le fuseau du pays du stagiaire.
 */
@Component
@RequiredArgsConstructor
public class InternSequenceService {

    public enum Kind {
        INTERN("STG"), INTERNSHIP("ST");
        final String prefix;
        Kind(String prefix) { this.prefix = prefix; }
    }

    static final String NEXT_SQL = """
            SET NOCOUNT ON;
            IF NOT EXISTS (SELECT 1 FROM dbo.intern_sequences WITH (UPDLOCK, HOLDLOCK) WHERE kind = ? AND [year] = ?)
                INSERT INTO dbo.intern_sequences (kind, [year], last_value) VALUES (?, ?, 0);
            UPDATE dbo.intern_sequences SET last_value = last_value + 1
            OUTPUT inserted.last_value
            WHERE kind = ? AND [year] = ?;
            """;

    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(Kind kind, int year) {
        Integer value = jdbc.queryForObject(NEXT_SQL, Integer.class,
                kind.name(), year, kind.name(), year, kind.name(), year);
        if (value == null) throw new AppException(ErrorCode.INTERNAL_ERROR, "Séquence " + kind + " indisponible");
        return format(kind, year, value);
    }

    static String format(Kind kind, int year, int value) {
        return String.format("%s-%d-%04d", kind.prefix, year, value);
    }
}
```

- [ ] **Step 8 : Run** `./mvnw -q test -Dtest='InternshipStatusCalculatorTest,InternshipClockTest,InternSequenceServiceTest'` → PASS.

- [ ] **Step 9 : Commit**

```bash
git add src/main/java/com/daf360/rh/internship/InternshipStatusCalculator.java src/main/java/com/daf360/rh/internship/InternshipClock.java \
  src/main/java/com/daf360/rh/internship/InternSequenceService.java src/test/java/com/daf360/rh/internship/InternshipStatusCalculatorTest.java \
  src/test/java/com/daf360/rh/internship/InternshipClockTest.java src/test/java/com/daf360/rh/internship/InternSequenceServiceTest.java
git commit -m "feat(internships): statut calcule (Java + SQL), date du jour par pays, sequences STG/ST annuelles

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 3 : permissions, codes d'erreur, accès / périmètre — TDD

**Files:** Modify `common/PermissionCatalog.java`, `common/PermissionDescriptions.java`, `exception/ErrorCode.java` ; Create `internship/InternAccess.java` ; Test `InternAccessTest`.

- [ ] **Step 1 : `PermissionCatalog`** — après le bloc Missions :

```java
    // ── Stages (V156) ─────────────────────────────────────────────────────────
    /** Consulter les stagiaires, stages, documents, planning et tableau de bord du périmètre pays du rôle. */
    public static final String RH_VIEW_INTERNS              = "RH_VIEW_INTERNS";
    /** Créer / modifier les dossiers et les stages, statuts manuels, clôture, appréciation RH, archivage, documents. */
    public static final String RH_MANAGE_INTERNS            = "RH_MANAGE_INTERNS";
    /** Supprimer un document d'un dossier stagiaire (§4.3 « selon les droits »). */
    public static final String RH_DELETE_INTERN_DOCUMENTS   = "RH_DELETE_INTERN_DOCUMENTS";
    /** Saisir la date effective de fin d'un stage (§4.5 : RH ou Responsable RH). */
    public static final String RH_SET_INTERNSHIP_END_DATE   = "RH_SET_INTERNSHIP_END_DATE";
```
et dans `GROUPS`, après « Missions » :
```java
        new PermGroup("Stages",              List.of(RH_VIEW_INTERNS, RH_MANAGE_INTERNS,
                                                     RH_DELETE_INTERN_DOCUMENTS, RH_SET_INTERNSHIP_END_DATE)),
```

- [ ] **Step 2 : `PermissionDescriptions`** (fichier « généré » mais édité à la main comme pour les missions v3 ; le registre
  daf360-permissions-review n'est pas disponible localement — le signaler) : 4 entrées, ordre alphabétique de la map :

```java
        Map.entry("RH_DELETE_INTERN_DOCUMENTS", new Info("Supprimer un document stagiaire", "Stages : supprimer une pièce d'un dossier stagiaire de son périmètre pays (le fichier est effacé).")),
        Map.entry("RH_MANAGE_INTERNS", new Info("Gérer les stagiaires et les stages", "Stages : créer et modifier les dossiers et les stages, suspendre / annuler / reprendre, clôturer, saisir l'appréciation RH, ajouter des documents, archiver.")),
        Map.entry("RH_SET_INTERNSHIP_END_DATE", new Info("Saisir la date effective de fin de stage", "Stages : saisir ou effacer la date effective de fin ; elle remplace la date prévue pour le statut et les indicateurs.")),
        Map.entry("RH_VIEW_INTERNS", new Info("Consulter les stagiaires", "Stages : liste, dossiers, documents, planning et tableau de bord des stagiaires de son périmètre pays.")),
```

- [ ] **Step 3 : `ErrorCode`** — avant `FORBIDDEN` :

```java
    INTERN_NOT_FOUND                (HttpStatus.NOT_FOUND,                "Stagiaire introuvable"),
    INTERNSHIP_NOT_FOUND            (HttpStatus.NOT_FOUND,                "Stage introuvable"),
    INTERN_DOCUMENT_NOT_FOUND       (HttpStatus.NOT_FOUND,                "Document introuvable"),
    INTERN_INVALID                  (HttpStatus.BAD_REQUEST,              "Données du dossier stagiaire invalides"),
    INTERNSHIP_INVALID_PERIOD       (HttpStatus.BAD_REQUEST,              "Période de stage invalide"),
    INTERNSHIP_OVERLAP              (HttpStatus.CONFLICT,                 "Ce stagiaire a déjà un stage sur cette période"),
    INTERNSHIP_INVALID_TRANSITION   (HttpStatus.UNPROCESSABLE_CONTENT,    "Action impossible au statut actuel du stage"),
    INTERN_ARCHIVED                 (HttpStatus.CONFLICT,                 "Dossier archivé : lecture seule"),
    INTERN_SUPERVISOR_INVALID       (HttpStatus.UNPROCESSABLE_CONTENT,    "L'encadrant doit être un collaborateur actif"),
    INTERN_DOCUMENT_INVALID         (HttpStatus.BAD_REQUEST,              "Document invalide"),
    INTERNSHIP_CURRENCY_MISSING     (HttpStatus.UNPROCESSABLE_CONTENT,    "Devise du pays non paramétrée"),
```

- [ ] **Step 4 : Test `InternAccessTest`**

```java
package com.daf360.rh.internship;

class InternAccessTest {
    static final long TN = 179L, EG = 53L;
    TenantService tenant = mock(TenantService.class);
    InternAccess access = new InternAccess(tenant);

    @BeforeEach void scope() {
        when(tenant.allows(TN)).thenReturn(true);
        when(tenant.allows(EG)).thenReturn(false);
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); }
    static void as(String... a) { SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", null, a)); }
    static Intern intern(long pays, boolean archived) { return Intern.builder().id(5L).paysId(pays).archived(archived).build(); }

    @Test void read_anyOfTheFourCodes() {
        as("RH_SET_INTERNSHIP_END_DATE");
        assertThatCode(() -> access.requireRead(intern(TN, false))).doesNotThrowAnyException();
    }
    @Test void read_withoutCode_is403() {
        as("RH_VIEW_MISSIONS");
        assertThatThrownBy(() -> access.requireRead(intern(TN, false)))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }
    @Test void outOfCountryScope_is404_evenWithTheCode() {
        as("RH_MANAGE_INTERNS");
        assertThatThrownBy(() -> access.require(intern(EG, false), InternAccess.MANAGE))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_NOT_FOUND);
    }
    @Test void inScope_withoutActionCode_is403() {
        as("RH_VIEW_INTERNS");
        assertThatThrownBy(() -> access.require(intern(TN, false), InternAccess.MANAGE))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.FORBIDDEN);
    }
    @Test void archived_isReadOnly() {
        assertThatThrownBy(() -> access.requireWritable(intern(TN, true)))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_ARCHIVED);
    }
}
```
(imports : `Intern`, `AppException`, `ErrorCode`, `TenantService`, JUnit, Mockito, AssertJ, `TestingAuthenticationToken`, `SecurityContextHolder`.)

- [ ] **Step 5 : Run** `./mvnw -q test -Dtest=InternAccessTest` → FAIL.

- [ ] **Step 6 : Implémentation**

```java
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
 * Lecture = l'un des quatre codes. Encadrant (Self-Service) : voir SupervisorInternService, aucun code.
 */
@Component
@RequiredArgsConstructor
public class InternAccess {

    public static final String VIEW        = PermissionCatalog.RH_VIEW_INTERNS;
    public static final String MANAGE      = PermissionCatalog.RH_MANAGE_INTERNS;
    public static final String DELETE_DOCS = PermissionCatalog.RH_DELETE_INTERN_DOCUMENTS;
    public static final String END_DATE    = PermissionCatalog.RH_SET_INTERNSHIP_END_DATE;
    public static final List<String> READ_CODES = List.of(VIEW, MANAGE, DELETE_DOCS, END_DATE);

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

    private static AppException forbidden() {
        return new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");
    }
}
```

- [ ] **Step 7 : Run** → PASS. Vérifier aussi qu'aucun test existant ne compare la taille de `ALL_CODES` :
  `grep -rn "ALL_CODES\|GROUPS.size" src/test` → si un test compte les groupes, mettre à jour le nombre attendu.

- [ ] **Step 8 : Commit**

```bash
git add src/main/java/com/daf360/rh/common/PermissionCatalog.java src/main/java/com/daf360/rh/common/PermissionDescriptions.java \
  src/main/java/com/daf360/rh/exception/ErrorCode.java src/main/java/com/daf360/rh/internship/InternAccess.java \
  src/test/java/com/daf360/rh/internship/InternAccessTest.java
git commit -m "feat(internships): 4 permissions stages, codes d'erreur, acces (perimetre pays 404 / droit 403 / archive lecture seule)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 4 : règles de saisie, devise, lookups, historique, mapper, `InternshipService` — TDD

**Files:** Create `internship/InternRules.java`, `internship/InternshipCurrency.java`, `internship/InternLookups.java`,
`internship/InternHistoryWriter.java`, `internship/InternMapper.java`, `service/InternshipService.java`, DTO ;
Tests `InternRulesTest`, `InternshipCurrencyTest`, `InternshipServiceTest`.

- [ ] **Step 1 : DTO** (`dto/internship/`, records Java ; pas d'annotations de validation)

```java
public record InternIdentityRequest(Long paysId, String lastName, String firstName, String phone, String email,
        String idNumber, LocalDate birthDate, String address, Long schoolValueId, String schoolLabel,
        String specialty, Long studyLevelId, String academicYear) {}

public record InternshipRequest(Long typeId, String subject, Long departmentId, Long supervisorUserId,
        LocalDate startDate, LocalDate endDate, BigDecimal stipendAmount, String comment) {}

public record CreateInternRequest(InternIdentityRequest intern, InternshipRequest internship) {}
public record ReasonRequest(String reason) {}
public record DateRequest(LocalDate date) {}
public record TextRequest(String text) {}
public record InternshipSettingsDto(int upcomingDays) {}
public record SupervisorOptionDto(Long id, String fullName, String email, Long paysId) {}
/** Pays proposable à la création, avec la devise de la gratification (InternshipCurrency, null si aucune). */
public record PaysOptionDto(Long id, String label, String currency) {}
public record CountDto(Long id, String label, long count) {}

public record InternshipDto(Long id, Long internId, String reference, Long typeId, String typeLabel, String subject,
        Long departmentId, String departmentLabel, Long supervisorUserId, String supervisorName,
        LocalDate startDate, LocalDate endDate, LocalDate actualEndDate, LocalDate effectiveEndDate,
        BigDecimal stipendAmount, String stipendCurrency, String comment,
        InternshipStatus status, InternshipManualStatus manualStatus, String manualStatusReason,
        String manualStatusByName, OffsetDateTime manualStatusAt,
        boolean closed, String closedByName, OffsetDateTime closedAt,
        String hrAppraisal, String hrAppraisalByName, OffsetDateTime hrAppraisalAt,
        String supervisorAppraisal, String supervisorAppraisalByName, OffsetDateTime supervisorAppraisalAt,
        String createdByName, OffsetDateTime createdAt) {}

public record InternDocumentDto(Long id, Long internId, String internMatricule, String internName,
        Long internshipId, String internshipReference, Long typeId, String typeLabel, String fileName,
        String contentType, long sizeBytes, String uploadedByName, OffsetDateTime uploadedAt) {}

public record InternHistoryEntryDto(Long id, Long internshipId, String internshipReference, InternshipEvent event,
        String details, Long actorUserId, String actorName, OffsetDateTime createdAt) {}

public record InternDossierDto(Long id, String matricule, Long paysId, String paysName, String paysCurrency,
        String lastName, String firstName, String phone, String email, String idNumber, LocalDate birthDate,
        String address, Long schoolValueId, String schoolLabel, String schoolName, String specialty,
        Long studyLevelId, String studyLevelLabel, String academicYear,
        boolean archived, OffsetDateTime archivedAt, String archivedByName,
        String createdByName, OffsetDateTime createdAt, String updatedByName, OffsetDateTime updatedAt,
        List<InternshipDto> internships, List<InternDocumentDto> documents, List<InternHistoryEntryDto> history) {}
```
`schoolName` = libellé à afficher (valeur de liste sinon saisie libre) ; `paysCurrency` = devise de la gratification
(`InternshipCurrency`), affichée en lecture seule dans le formulaire ; `internships` : le plus récent d'abord.

- [ ] **Step 2 : Tests `InternRulesTest`** — `InternRules(listTypeRepo, listValueRepo, departmentRepo, jdbc, tenantService, currency)`,
  tous mockés sauf l'entité cible. Cas (chacun vérifie `ErrorCode` ET un fragment du message) :
  1. identité : nom, prénom, téléphone, email, spécialité, niveau, année obligatoires (`INTERN_INVALID`, « Nom obligatoire »…) ;
  2. email invalide « abc@ » → `INTERN_INVALID` « Email invalide » ;
  3. établissement : ni valeur ni libellé → « Établissement obligatoire » ; valeur d'une autre liste → « Établissement inconnu » ;
     valeur donnée → `schoolLabel` mis à null ; libellé seul → `schoolValueId` null, libellé rogné ;
  4. année universitaire « 2026-2028 » ou « 26-27 » → « Année universitaire au format AAAA-AAAA (ex. 2026-2027) » ;
  5. date de naissance future → « Date de naissance invalide » ;
  6. stage : fin = début → `INTERNSHIP_INVALID_PERIOD` « La date de fin doit être postérieure à la date de début » ;
     début ou fin absente → même code, « La période du stage est obligatoire » ;
  7. département d'un autre pays que le stagiaire, ou inactif → `INTERN_INVALID` « Département inconnu pour ce pays » ;
  8. encadrant inactif / hors périmètre (requête `SELECT COUNT(*)` renvoie 0) → `INTERN_SUPERVISOR_INVALID` ;
     même encadrant inchangé en modification → accepté sans requête ;
  9. type désactivé : refusé en création, accepté s'il est inchangé en modification ;
  10. gratification négative → `INTERN_INVALID` ; montant avec devise introuvable (`currency.of(paysId)` → null) →
      `INTERNSHIP_CURRENCY_MISSING` ; montant null → devise null ;
  11. `applyInternship` sur un stage existant renvoie la liste des changements lisibles
      (« Sujet : A → B », « Encadrant : #20 → #21 » — noms résolus plus tard par le service).

- [ ] **Step 3 : Run** `./mvnw -q test -Dtest=InternRulesTest` → FAIL.

- [ ] **Step 4 : Implémenter `InternRules`**

```java
package com.daf360.rh.internship;

/**
 * Contrôles de saisie du dossier (§4.2) et application aux entités. Les messages sont ceux affichés
 * tels quels par les écrans (ProblemDetail.detail). Les valeurs de liste et le département déjà
 * portés par la ligne restent acceptés même désactivés (on ne bloque pas une correction).
 */
@Component
@RequiredArgsConstructor
public class InternRules {

    static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$");
    static final Pattern ACADEMIC_YEAR = Pattern.compile("^(\\d{4})-(\\d{4})$");
    public static final int MAX_TEXT = 4000;

    private final ConfigurableListTypeRepository listTypeRepo;
    private final ConfigurableListValueRepository listValueRepo;
    private final HrDepartmentRepository departmentRepo;
    private final JdbcTemplate jdbc;
    private final TenantService tenantService;
    private final InternshipCurrency currency;

    /** Blocs A + B. Le pays n'est pas modifié ici (fixé à la création). */
    public List<String> applyIdentity(Intern target, InternIdentityRequest r) {
        if (r == null) throw invalid("Informations personnelles et académiques obligatoires");
        List<String> changes = new ArrayList<>();
        set(changes, "Nom", target.getLastName(), required(r.lastName(), "Nom", 100), target::setLastName);
        set(changes, "Prénom", target.getFirstName(), required(r.firstName(), "Prénom", 100), target::setFirstName);
        set(changes, "Téléphone", target.getPhone(), required(r.phone(), "Téléphone", 30), target::setPhone);
        String email = required(r.email(), "Email", 255);
        if (!EMAIL.matcher(email).matches()) throw invalid("Email invalide");
        set(changes, "Email", target.getEmail(), email, target::setEmail);
        set(changes, "CIN / Passeport", target.getIdNumber(), optional(r.idNumber(), "CIN / Passeport", 50), target::setIdNumber);
        if (r.birthDate() != null && !r.birthDate().isBefore(LocalDate.now())) throw invalid("Date de naissance invalide");
        set(changes, "Date de naissance", target.getBirthDate(), r.birthDate(), target::setBirthDate);
        set(changes, "Adresse", target.getAddress(), optional(r.address(), "Adresse", 500), target::setAddress);
        // Établissement : une valeur de la liste SCHOOL, sinon une saisie libre.
        if (r.schoolValueId() != null) {
            listValue("SCHOOL", r.schoolValueId(), target.getSchoolValueId(), "Établissement");
            set(changes, "Établissement", target.getSchoolValueId(), r.schoolValueId(), target::setSchoolValueId);
            target.setSchoolLabel(null);
        } else {
            String label = optional(r.schoolLabel(), "Établissement", 255);
            if (label == null) throw invalid("Établissement obligatoire");
            set(changes, "Établissement", target.getSchoolLabel(), label, target::setSchoolLabel);
            target.setSchoolValueId(null);
        }
        set(changes, "Spécialité", target.getSpecialty(), required(r.specialty(), "Spécialité", 255), target::setSpecialty);
        if (r.studyLevelId() == null) throw invalid("Niveau d'études obligatoire");
        listValue("STUDY_LEVEL", r.studyLevelId(), target.getStudyLevelValueId(), "Niveau d'études");
        set(changes, "Niveau d'études", target.getStudyLevelValueId(), r.studyLevelId(), target::setStudyLevelValueId);
        set(changes, "Année universitaire", target.getAcademicYear(), academicYear(r.academicYear()), target::setAcademicYear);
        return changes;
    }

    /** Bloc C, pour un stagiaire du pays {@code paysId}. */
    public List<String> applyInternship(Internship target, InternshipRequest r, Long paysId) {
        if (r == null) throw invalid("Informations du stage obligatoires");
        List<String> changes = new ArrayList<>();
        if (r.typeId() == null) throw invalid("Type de stage obligatoire");
        listValue("INTERNSHIP_TYPE", r.typeId(), target.getTypeValueId(), "Type de stage");
        set(changes, "Type de stage", target.getTypeValueId(), r.typeId(), target::setTypeValueId);
        set(changes, "Sujet", target.getSubject(), required(r.subject(), "Sujet du stage", 500), target::setSubject);
        if (r.departmentId() == null) throw invalid("Département obligatoire");   // RG3
        if (!Objects.equals(r.departmentId(), target.getDepartmentId())) {
            HrDepartment d = departmentRepo.findById(r.departmentId())
                    .filter(x -> Objects.equals(x.getPaysId(), paysId) && Boolean.TRUE.equals(x.getIsActive()))
                    .orElseThrow(() -> invalid("Département inconnu pour ce pays"));
            changes.add("Département : #" + target.getDepartmentId() + " → #" + d.getId());
            target.setDepartmentId(d.getId());
        }
        if (r.supervisorUserId() == null) throw invalid("Encadrant obligatoire");     // RG4
        if (!Objects.equals(r.supervisorUserId(), target.getSupervisorUserId())) {
            assertActiveEmployee(r.supervisorUserId());
            if (target.getSupervisorUserId() != null) {
                changes.add("Encadrant : #" + target.getSupervisorUserId() + " → #" + r.supervisorUserId());
            }
            target.setSupervisorUserId(r.supervisorUserId());
        }
        if (r.startDate() == null || r.endDate() == null) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "La période du stage est obligatoire");
        }
        if (!r.endDate().isAfter(r.startDate())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD, "La date de fin doit être postérieure à la date de début");
        }
        if (target.getActualEndDate() != null && target.getActualEndDate().isBefore(r.startDate())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD,
                    "La date effective de fin saisie est antérieure au nouveau début : effacez-la d'abord");
        }
        set(changes, "Date de début", target.getStartDate(), r.startDate(), target::setStartDate);
        set(changes, "Date de fin prévue", target.getEndDate(), r.endDate(), target::setEndDate);
        BigDecimal amount = r.stipendAmount();
        if (amount != null && amount.signum() < 0) throw invalid("La gratification ne peut pas être négative");
        String cur = null;
        if (amount != null) {
            cur = currency.of(paysId);
            if (cur == null) {
                throw new AppException(ErrorCode.INTERNSHIP_CURRENCY_MISSING,
                        "Devise du pays non paramétrée : renseignez le paramètre DEVISE (Administration › Paramètres) avant de saisir une gratification");
            }
            amount = amount.setScale(3, RoundingMode.HALF_UP);
        }
        set(changes, "Gratification", target.getStipendAmount(), amount, target::setStipendAmount);
        target.setStipendCurrency(cur);
        set(changes, "Commentaire", target.getComment(), optional(r.comment(), "Commentaire", 2000), target::setComment);
        return target.getId() == null ? List.of() : changes;
    }

    /** Texte d'appréciation : null si vide, 4000 caractères maximum. */
    public static String appraisal(String text) {
        String t = text == null || text.isBlank() ? null : text.trim();
        if (t != null && t.length() > MAX_TEXT) throw invalid("Appréciation trop longue (" + MAX_TEXT + " caractères maximum)");
        return t;
    }

    /** Motif d'un statut manuel : obligatoire, 900 caractères maximum (tient dans la note d'historique). */
    public static String reason(String text) {
        if (text == null || text.isBlank()) throw invalid("Motif obligatoire");
        String t = text.trim();
        if (t.length() > 900) throw invalid("Motif trop long (900 caractères maximum)");
        return t;
    }

    /** Collaborateur actif d'un pays du périmètre — même règle que MissionService.eligibleEmployees. */
    void assertActiveEmployee(Long userId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM Users u WHERE u.id = ? AND u.isActive = 1 AND u.is_employee = 1"
                + HistorySupport.paysFilter(tenantService.getPaysScope(), "u.pays_id"), Integer.class, userId);
        if (n == null || n == 0) {
            throw new AppException(ErrorCode.INTERN_SUPERVISOR_INVALID,
                    "L'encadrant doit être un collaborateur actif de votre périmètre pays");
        }
    }

    private void listValue(String typeCode, Long valueId, Long current, String label) {
        Long typeId = listTypeRepo.findByCode(typeCode).map(ConfigurableListType::getId)
                .orElseThrow(() -> new AppException(ErrorCode.INTERNAL_ERROR, "Liste " + typeCode + " absente (V156 non appliquée)"));
        ConfigurableListValue v = listValueRepo.findById(valueId)
                .filter(x -> typeId.equals(x.getListTypeId()))
                .orElseThrow(() -> invalid(label + " inconnu"));
        if (!Boolean.TRUE.equals(v.getIsActive()) && !Objects.equals(valueId, current)) throw invalid(label + " désactivé");
    }

    static String academicYear(String value) {
        String v = value == null ? "" : value.trim();
        Matcher m = ACADEMIC_YEAR.matcher(v);
        if (!m.matches() || Integer.parseInt(m.group(2)) != Integer.parseInt(m.group(1)) + 1) {
            throw invalid("Année universitaire au format AAAA-AAAA (ex. 2026-2027)");
        }
        return v;
    }

    private static String required(String v, String label, int max) {
        String t = optional(v, label, max);
        if (t == null) throw invalid(label + " obligatoire");
        return t;
    }

    private static String optional(String v, String label, int max) {
        if (v == null || v.isBlank()) return null;
        String t = v.trim();
        if (t.length() > max) throw invalid(label + " : " + max + " caractères maximum");
        return t;
    }

    private static <T> void set(List<String> changes, String label, T before, T after, Consumer<T> setter) {
        if (Objects.equals(before, after)) return;
        if (before != null || after != null) changes.add(label + " : " + display(before) + " → " + display(after));
        setter.accept(after);
    }

    private static String display(Object v) { return v == null ? "—" : String.valueOf(v); }

    static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_INVALID, message); }
}
```
(Dans `set`, la comparaison `BigDecimal` passe par `Objects.equals` : 100.000 vs 100.0 diffèrent ; c'est pourquoi le montant est
remis à l'échelle 3 avant `set` — la colonne est decimal(18,3).)

- [ ] **Step 5 : `InternshipCurrency` + test** (`InternshipCurrencyTest` : DEVISE présent → « EUR » ; absent, ISO TN → « TND » ;
  absent, ISO EG → « USD » ; ISO FR sans DEVISE → null ; pays null → null)

```java
package com.daf360.rh.internship;

/**
 * Devise de la gratification = devise de référence du pays (design décision 8). rh-service n'a pas de
 * colonne devise par pays : le paramètre DEVISE du pays (parameter_sets, Administration › Paramètres)
 * prime ; sinon repli sur les devises de paie de référence (DAF360_PAYROLL.payroll_countries :
 * Tunisie TND, Égypte USD). Aucune devise → null (le service refuse alors un montant).
 */
@Component
@RequiredArgsConstructor
public class InternshipCurrency {

    /** Mirror of payroll_countries.currency_code for the active payroll countries (2026-12-18). */
    static final Map<String, String> PAYROLL_REFERENCE = Map.of("TN", "TND", "EG", "USD");

    private final JdbcTemplate jdbc;

    public String of(Long paysId) {
        if (paysId == null) return null;
        List<String> devise = jdbc.queryForList(
                "SELECT TOP 1 valeur FROM parameter_sets WHERE pays_id = ? AND cle = 'DEVISE'", String.class, paysId);
        if (!devise.isEmpty() && devise.get(0) != null && !devise.get(0).isBlank()) {
            return devise.get(0).trim().toUpperCase();
        }
        List<String> iso = jdbc.queryForList("SELECT iso_code FROM pays WHERE id = ?", String.class, paysId);
        return iso.isEmpty() || iso.get(0) == null ? null : PAYROLL_REFERENCE.get(iso.get(0).trim().toUpperCase());
    }
}
```

- [ ] **Step 6 : `InternLookups`** (chunks de 1000 comme `MissionLookups`) — méthodes :
  `Map<Long,String> userNames(Collection<Long>)` (`COALESCE(fullName, username, email)` sur `Users`),
  `Map<Long,String> listLabels(Collection<Long>)` (`SELECT id, label_fr FROM configurable_list_values WHERE id IN (…)`),
  `Map<Long,String> departmentLabels(Collection<Long>)` (`SELECT id, label_fr FROM departments WHERE id IN (…)`),
  `Map<Long,String> paysNames(Collection<Long>)` (`SELECT id, french_label FROM pays WHERE id IN (…)`).
  Copier `chunks` / `placeholders` de `MissionLookups` (ne pas dépendre du paquet mission).

- [ ] **Step 7 : `InternHistoryWriter`**

```java
@Component
@RequiredArgsConstructor
public class InternHistoryWriter {
    static final int MAX_DETAILS = 2000;
    private final InternshipHistoryRepository repo;

    public void write(Long internId, Long internshipId, InternshipEvent event, String details, Long actorId) {
        String d = details == null ? null : (details.length() > MAX_DETAILS ? details.substring(0, MAX_DETAILS - 1) + "…" : details);
        repo.save(InternshipHistory.builder().internId(internId).internshipId(internshipId)
                .event(event).details(d).actorUserId(actorId).build());
    }
}
```

- [ ] **Step 8 : `InternMapper`** (`@Component`, dépend de `InternRepository`, `InternshipRepository`, `InternDocumentRepository`,
  `InternshipHistoryRepository`, `InternLookups`, `InternshipClock`, `InternshipCurrency`) :
  - `InternshipDto internship(Internship s, LocalDate today, Map<Long,String> users, Map<Long,String> lists, Map<Long,String> depts)` —
    `status = InternshipStatusCalculator.of(s, today)`, `effectiveEndDate = s.effectiveEndDate()` ;
  - `InternDossierDto dossier(Long internId)` — charge le stagiaire, ses stages (`findByInternIdOrderByStartDateDescIdDesc`),
    documents non supprimés, historique ; collecte tous les ids (utilisateurs : created/updated/archived/manual/closed/
    hrAppraisal/supervisor/supervisorAppraisal/uploadedBy/actor ; valeurs de liste : école, niveau, types, types de document ;
    départements ; pays) puis UN appel par lookup ; `today = clock.today(intern.paysId)` ;
    `schoolName = schoolValueId != null ? lists.get(schoolValueId) : schoolLabel` ; `paysCurrency = currency.of(paysId)` ;
    `internshipReference` de l'historique/document = map id → référence des stages chargés ;
  - `InternDocumentDto document(InternDocument d, Intern i, Map<Long,String> refs, Map<Long,String> lists, Map<Long,String> users)`.
  - `List<MyInternDto> myInterns(List<Internship> list)` est ajouté à la Task 7 (stagiaires chargés par `internRepo.findAllById`,
    libellés et départements en lots, `status` = `InternshipStatusCalculator.of(s, clock.today(intern.paysId))`,
    `appraisalEditable = !intern.archived`).

- [ ] **Step 9 : Tests `InternshipServiceTest`** — constructeur
  `InternshipService(internRepo, internshipRepo, rules, access, sequences, clock, history, mapper, lookups, currency, tenantService, jdbc)` ;
  `access` = vrai `InternAccess(tenantService)` (TN autorisé, EG non) ; `history` = vrai `InternHistoryWriter(historyRepo)` ;
  `rules`, `sequences`, `mapper` mockés (`mapper.dossier(any())` renvoie un DTO minimal), `clock.today(any())` = 2026-12-18 ;
  `internRepo.save` / `internshipRepo.save` renvoient l'argument avec un id posé. Cas :
  1. `create` : pays absent → pays de `TenantContext` (poser `TenantContext.set(179L)` dans le test, `clear()` après) ;
     matricule `STG-2026-0001` et référence `ST-2026-0001` venant de `sequences.next(INTERN/INTERNSHIP, 2026)` ;
     historique `CREATED` avec intern et stage ; créateur = appelant ;
  2. `create` dans un pays hors périmètre (EG) → `FORBIDDEN` « Ce pays est hors de votre périmètre », rien d'enregistré ;
  3. `create` sans RH_MANAGE_INTERNS est bloqué par le contrôleur ; ici, vérifier que `requireManage` lève `FORBIDDEN` ;
  4. `updateIntern` d'un archivé → `INTERN_ARCHIVED` ; d'un autre pays → `INTERN_NOT_FOUND` ; modification → `INTERN_UPDATED`
     avec les changements de `rules.applyIdentity` dans `details`, aucun événement si aucun changement ;
  5. `addInternship` : référence `ST-2026-0002`, événement `INTERNSHIP_CREATED`, chevauchement avec un stage non annulé
     (`findOverlapping` non vide) → `INTERNSHIP_OVERLAP` avec la référence et les dates du stage en conflit ;
  6. `updateInternship` : contrôle de chevauchement en excluant le stage lui-même ; événement `UPDATED` ;
  7. `suspend` : En cours → `SUSPENDED`, motif obligatoire (`rules.reason`), `STATUS_MANUAL` « Suspendu — motif » ;
     sur Terminé → `INTERNSHIP_INVALID_TRANSITION` ;
  8. `cancel` : depuis Suspendu → `CANCELLED` ; depuis Annulé → transition invalide ;
  9. `resume` : retire le statut manuel (raison / auteur / date remis à null), `STATUS_MANUAL_REMOVED` ; sans statut manuel → invalide ;
  10. `close` : `closed = true`, `closedBy`, `CLOSED` ; avec statut manuel → invalide ; déjà clôturé → invalide ;
      `reopen` : `closed = false`, `REOPENED` ; non clôturé → invalide ;
  11. `setActualEndDate` : sans RH_SET_INTERNSHIP_END_DATE → `FORBIDDEN` ; date < début → `INTERNSHIP_INVALID_PERIOD` ;
      date posée → `END_DATE_SET` « Date effective de fin : 15/08/2026 » ; null → `END_DATE_SET` « Date effective de fin effacée » ;
  12. `setHrAppraisal` : texte rogné, `hrAppraisalBy/At`, `HR_APPRAISAL` ; vide → null ;
  13. `archive` / `unarchive` : `ARCHIVED` / `UNARCHIVED`, archivé → `archivedAt/By` ; archiver un archivé → invalide ;
      désarchiver un non archivé → invalide ; toute écriture sur un stage d'un dossier archivé → `INTERN_ARCHIVED`.

- [ ] **Step 10 : Run** `./mvnw -q test -Dtest=InternshipServiceTest` → FAIL.

- [ ] **Step 11 : Implémenter `InternshipService`** (`@Service @Transactional @RequiredArgsConstructor`)

```java
    private static final DateTimeFormatter DATE_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** Blocs A + B + C → stagiaire + 1er stage (§4.2). */
    public InternDossierDto create(CreateInternRequest req, Long callerId) {
        requireManage();
        if (req == null || req.intern() == null || req.internship() == null) {
            throw InternRules.invalid("Les trois blocs (personnel, académique, stage) sont obligatoires");
        }
        Long paysId = req.intern().paysId() != null ? req.intern().paysId() : TenantContext.get();
        if (paysId == null || !tenantService.allows(paysId)) {
            throw new AppException(ErrorCode.FORBIDDEN, "Ce pays est hors de votre périmètre");
        }
        int year = clock.today(paysId).getYear();
        Intern intern = Intern.builder().paysId(paysId).createdBy(callerId).archived(false).build();
        rules.applyIdentity(intern, req.intern());
        Internship s = Internship.builder().createdBy(callerId).closed(false).build();
        rules.applyInternship(s, req.internship(), paysId);
        intern.setMatricule(sequences.next(InternSequenceService.Kind.INTERN, year));
        intern = internRepo.save(intern);
        s.setInternId(intern.getId());
        s.setReference(sequences.next(InternSequenceService.Kind.INTERNSHIP, year));
        s = internshipRepo.save(s);
        history.write(intern.getId(), s.getId(), InternshipEvent.CREATED,
                "Dossier " + intern.getMatricule() + " créé avec le stage " + s.getReference(), callerId);
        return mapper.dossier(intern.getId());
    }

    public InternDossierDto updateIntern(Long internId, InternIdentityRequest req, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        access.requireWritable(intern);
        List<String> changes = rules.applyIdentity(intern, req);
        if (!changes.isEmpty()) {
            intern.setUpdatedBy(callerId);
            intern.setUpdatedAt(OffsetDateTime.now());
            internRepo.save(intern);
            history.write(internId, null, InternshipEvent.INTERN_UPDATED, String.join(" ; ", changes), callerId);
        }
        return mapper.dossier(internId);
    }

    /** Nouveau stage pour un stagiaire existant (RG1). */
    public InternDossierDto addInternship(Long internId, InternshipRequest req, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        access.requireWritable(intern);
        Internship s = Internship.builder().internId(internId).createdBy(callerId).closed(false).build();
        rules.applyInternship(s, req, intern.getPaysId());
        assertNoOverlap(s, InternshipRepository.NO_EXCLUSION);
        s.setReference(sequences.next(InternSequenceService.Kind.INTERNSHIP, clock.today(intern.getPaysId()).getYear()));
        s = internshipRepo.save(s);
        history.write(internId, s.getId(), InternshipEvent.INTERNSHIP_CREATED, "Stage " + s.getReference() + " créé", callerId);
        return mapper.dossier(internId);
    }

    public InternDossierDto updateInternship(Long internshipId, InternshipRequest req, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        List<String> changes = rules.applyInternship(c.s(), req, c.intern().getPaysId());
        assertNoOverlap(c.s(), c.s().getId());
        if (!changes.isEmpty()) {
            touch(c.s(), callerId);
            history.write(c.intern().getId(), c.s().getId(), InternshipEvent.UPDATED, withNames(changes), callerId);
        }
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto suspend(Long internshipId, String reason, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        InternshipStatus st = c.status();
        if (st != InternshipStatus.PREPARATION && st != InternshipStatus.IN_PROGRESS) throw transition("suspendre", st);
        return setManual(c, InternshipManualStatus.SUSPENDED, InternRules.reason(reason), "Suspendu", callerId);
    }

    public InternDossierDto cancel(Long internshipId, String reason, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        InternshipStatus st = c.status();
        if (st != InternshipStatus.PREPARATION && st != InternshipStatus.IN_PROGRESS && st != InternshipStatus.SUSPENDED) {
            throw transition("annuler", st);
        }
        return setManual(c, InternshipManualStatus.CANCELLED, InternRules.reason(reason), "Annulé", callerId);
    }

    /** Seul le RH retire un statut manuel (§5). */
    public InternDossierDto resume(Long internshipId, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        InternshipManualStatus previous = c.s().getManualStatus();
        if (previous == null) throw transition("reprendre", c.status());
        c.s().setManualStatus(null);
        c.s().setManualStatusReason(null);
        c.s().setManualStatusBy(null);
        c.s().setManualStatusAt(null);
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.STATUS_MANUAL_REMOVED,
                (previous == InternshipManualStatus.SUSPENDED ? "Suspension" : "Annulation") + " levée", callerId);
        return mapper.dossier(c.intern().getId());
    }

    /** §4.5 « passer le stage au statut Terminé ». */
    public InternDossierDto close(Long internshipId, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        if (c.s().getManualStatus() != null || Boolean.TRUE.equals(c.s().getClosed())) throw transition("clôturer", c.status());
        c.s().setClosed(true);
        c.s().setClosedBy(callerId);
        c.s().setClosedAt(OffsetDateTime.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.CLOSED, "Stage clôturé (Terminé)", callerId);
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto reopen(Long internshipId, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        if (!Boolean.TRUE.equals(c.s().getClosed())) throw transition("rouvrir", c.status());
        c.s().setClosed(false);
        c.s().setClosedBy(null);
        c.s().setClosedAt(null);
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.REOPENED, "Clôture annulée", callerId);
        return mapper.dossier(c.intern().getId());
    }

    /** Date effective de fin (§4.5, décision 3) ; null efface. */
    public InternDossierDto setActualEndDate(Long internshipId, LocalDate date, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.END_DATE);
        if (date != null && date.isBefore(c.s().getStartDate())) {
            throw new AppException(ErrorCode.INTERNSHIP_INVALID_PERIOD,
                    "La date effective de fin ne peut pas précéder le début du stage (" + c.s().getStartDate().format(DATE_FR) + ")");
        }
        if (Objects.equals(date, c.s().getActualEndDate())) return mapper.dossier(c.intern().getId());
        c.s().setActualEndDate(date);
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.END_DATE_SET,
                date == null ? "Date effective de fin effacée" : "Date effective de fin : " + date.format(DATE_FR), callerId);
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto setHrAppraisal(Long internshipId, String text, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        String t = InternRules.appraisal(text);
        c.s().setHrAppraisal(t);
        c.s().setHrAppraisalBy(t == null ? null : callerId);
        c.s().setHrAppraisalAt(t == null ? null : OffsetDateTime.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.HR_APPRAISAL,
                t == null ? "Appréciation RH effacée" : "Appréciation RH saisie", callerId);
        return mapper.dossier(c.intern().getId());
    }

    public InternDossierDto archive(Long internId, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        if (Boolean.TRUE.equals(intern.getArchived())) throw new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Dossier déjà archivé");
        intern.setArchived(true);
        intern.setArchivedAt(OffsetDateTime.now());
        intern.setArchivedBy(callerId);
        internRepo.save(intern);
        history.write(internId, null, InternshipEvent.ARCHIVED, "Dossier archivé", callerId);
        return mapper.dossier(internId);
    }

    public InternDossierDto unarchive(Long internId, Long callerId) {
        Intern intern = lockIntern(internId);
        access.require(intern, InternAccess.MANAGE);
        if (!Boolean.TRUE.equals(intern.getArchived())) throw new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Dossier non archivé");
        intern.setArchived(false);
        intern.setArchivedAt(null);
        intern.setArchivedBy(null);
        internRepo.save(intern);
        history.write(internId, null, InternshipEvent.UNARCHIVED, "Dossier désarchivé", callerId);
        return mapper.dossier(internId);
    }

    @Transactional(readOnly = true)
    public InternDossierDto dossier(Long internId) {
        Intern intern = internRepo.findById(internId).orElseThrow(() -> InternAccess.notFound(internId));
        access.requireRead(intern);
        return mapper.dossier(internId);
    }

    /** Collaborateurs actifs du périmètre (même requête que MissionService.eligibleEmployees, appelant inclus). */
    @Transactional(readOnly = true)
    public List<SupervisorOptionDto> supervisors() {
        return jdbc.query("""
                SELECT u.id, u.fullName, COALESCE(u.email, u.username) AS email, u.pays_id
                FROM Users u WHERE u.isActive = 1 AND u.is_employee = 1""" +
                HistorySupport.paysFilter(tenantService.getPaysScope(), "u.pays_id") + " ORDER BY u.fullName",
                (rs, n) -> new SupervisorOptionDto(rs.getLong("id"), rs.getString("fullName"),
                        rs.getString("email"), rs.getObject("pays_id", Long.class)));
    }

    /** Pays proposés à la création : ceux du périmètre qui ont au moins un département actif. */
    @Transactional(readOnly = true)
    public List<PaysOptionDto> paysOptions() {
        return jdbc.query("""
                SELECT p.id, p.french_label FROM pays p
                WHERE ISNULL(p.deleted, 0) = 0
                  AND EXISTS (SELECT 1 FROM departments d WHERE d.pays_id = p.id AND d.is_active = 1)""" +
                HistorySupport.paysFilter(tenantService.getPaysScope(), "p.id") + " ORDER BY p.french_label",
                (rs, n) -> new PaysOptionDto(rs.getLong("id"), rs.getString("french_label"), null))
                .stream().map(p -> new PaysOptionDto(p.id(), p.label(), currency.of(p.id()))).toList();
    }

    // ── Internals ─────────────────────────────────────────────────────────────
    private record Ctx(Intern intern, Internship s, LocalDate today) {
        InternshipStatus status() { return InternshipStatusCalculator.of(s, today); }
    }

    /** Stage verrouillé + son stagiaire verrouillé, périmètre, droit, dossier non archivé. */
    private Ctx lockForWrite(Long internshipId, String code) {
        Internship s = internshipRepo.findByIdForUpdate(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = lockIntern(s.getInternId());
        if (!access.inScope(intern.getPaysId())) throw internshipNotFound(internshipId);
        access.require(intern, code);
        access.requireWritable(intern);
        return new Ctx(intern, s, clock.today(intern.getPaysId()));
    }

    private InternDossierDto setManual(Ctx c, InternshipManualStatus st, String reason, String label, Long callerId) {
        c.s().setManualStatus(st);
        c.s().setManualStatusReason(reason);
        c.s().setManualStatusBy(callerId);
        c.s().setManualStatusAt(OffsetDateTime.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.STATUS_MANUAL, label + " — " + reason, callerId);
        return mapper.dossier(c.intern().getId());
    }

    private void assertNoOverlap(Internship s, Long excludeId) {
        List<Internship> clashes = internshipRepo.findOverlapping(s.getInternId(), s.getStartDate(), s.effectiveEndDate(), excludeId);
        if (clashes != null && !clashes.isEmpty()) {
            Internship o = clashes.get(0);
            throw new AppException(ErrorCode.INTERNSHIP_OVERLAP, "Ce stagiaire a déjà le stage " + o.getReference()
                    + " du " + o.getStartDate().format(DATE_FR) + " au " + o.effectiveEndDate().format(DATE_FR));
        }
    }

    private static final Pattern ID_REF = Pattern.compile("#(\\d+)");

    /** « Encadrant : #20 → #21 », « Département : #3 → #4 », « Type de stage : 7 → 8 »… → libellés lisibles. */
    private String withNames(List<String> changes) {
        Set<Long> users = new HashSet<>(), depts = new HashSet<>(), values = new HashSet<>();
        for (String c : changes) {
            Set<Long> target = c.startsWith("Encadrant") ? users : c.startsWith("Département") ? depts
                    : (c.startsWith("Type de stage") || c.startsWith("Établissement") || c.startsWith("Niveau d'études")) ? values : null;
            if (target == null) continue;
            Matcher m = ID_REF.matcher(c.replaceAll("(?<=: |→ )(\\d+)", "#$1"));
            while (m.find()) target.add(Long.valueOf(m.group(1)));
        }
        Map<Long, String> u = lookups.userNames(users), d = lookups.departmentLabels(depts), v = lookups.listLabels(values);
        List<String> out = new ArrayList<>();
        for (String c : changes) {
            Map<Long, String> names = c.startsWith("Encadrant") ? u : c.startsWith("Département") ? d
                    : (c.startsWith("Type de stage") || c.startsWith("Établissement") || c.startsWith("Niveau d'études")) ? v : null;
            if (names == null) { out.add(c); continue; }
            Matcher m = ID_REF.matcher(c.replaceAll("(?<=: |→ )(\\d+)", "#$1"));
            StringBuilder sb = new StringBuilder();
            while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(
                    names.getOrDefault(Long.valueOf(m.group(1)), "#" + m.group(1))));
            m.appendTail(sb);
            out.add(sb.toString());
        }
        return String.join(" ; ", out);
    }

    private void touch(Internship s, Long callerId) {
        s.setUpdatedBy(callerId);
        s.setUpdatedAt(OffsetDateTime.now());
        internshipRepo.save(s);
    }

    private Intern lockIntern(Long id) { return internRepo.findByIdForUpdate(id).orElseThrow(() -> InternAccess.notFound(id)); }
    private void requireManage() { if (!access.has(InternAccess.MANAGE)) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle"); }
    private static AppException internshipNotFound(Long id) { return new AppException(ErrorCode.INTERNSHIP_NOT_FOUND, "Stage introuvable : id=" + id); }
    private static AppException transition(String action, InternshipStatus st) {
        return new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, "Impossible de " + action + " un stage au statut " + label(st));
    }
    private static String label(InternshipStatus st) {
        return switch (st) { case PREPARATION -> "En préparation"; case IN_PROGRESS -> "En cours"; case COMPLETED -> "Terminé";
                             case SUSPENDED -> "Suspendu"; case CANCELLED -> "Annulé"; };
    }
```
`updateIntern` passe aussi par `withNames(changes)` (lignes « Établissement » / « Niveau d'études » dont les valeurs sont des
ids de liste ; un libellé libre d'établissement n'est pas numérique et reste tel quel). Ajouter `InternshipCurrency currency` aux
dépendances du service (utilisé par `paysOptions`).

- [ ] **Step 12 : Run** `./mvnw -q test -Dtest='InternRulesTest,InternshipCurrencyTest,InternshipServiceTest'` → PASS.

- [ ] **Step 13 : Commit**

```bash
git add src/main/java/com/daf360/rh/internship/InternRules.java src/main/java/com/daf360/rh/internship/InternshipCurrency.java \
  src/main/java/com/daf360/rh/internship/InternLookups.java src/main/java/com/daf360/rh/internship/InternHistoryWriter.java \
  src/main/java/com/daf360/rh/internship/InternMapper.java src/main/java/com/daf360/rh/service/InternshipService.java \
  src/main/java/com/daf360/rh/dto/internship src/test/java/com/daf360/rh/internship/InternRulesTest.java \
  src/test/java/com/daf360/rh/internship/InternshipCurrencyTest.java src/test/java/com/daf360/rh/internship/InternshipServiceTest.java
git commit -m "feat(internships): dossier stagiaire et stages - creation A+B+C, nouveau stage, statuts manuels, cloture, date effective, appreciation RH, archivage, historique

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 5 : documents (stockage local + service) — TDD

**Files:** Create `internship/InternDocumentStore.java`, `service/InternDocumentService.java`, `dto/internship/DocumentFilter.java` ;
Tests `InternDocumentStoreTest`, `InternDocumentServiceTest`.

- [ ] **Step 1 : Tests du stockage** (`@TempDir` pour la racine, posée par `ReflectionTestUtils.setField(store, "storagePath", dir.toString())`) :
  1. PDF (`%PDF-1.7…`) nommé `cv.pdf`, content-type `application/pdf` → enregistré sous `interns/5/<uuid>.pdf`, nom conservé ;
  2. DOCX (`PK\u0003\u0004…`) nommé `convention.docx`, content-type `application/octet-stream` → accepté (type déduit de l'extension),
     `contentType` stocké = `application/vnd.openxmlformats-officedocument.wordprocessingml.document` ;
  3. DOC (`D0 CF 11 E0 A1 B1 1A E1`) `.doc` → accepté, `application/msword` ;
  4. `.exe` → `INTERN_DOCUMENT_INVALID` « Formats acceptés : PDF, JPG, PNG, DOC, DOCX » ;
  5. `.pdf` dont le contenu commence par `PK` → `INTERN_DOCUMENT_INVALID` « Le contenu du fichier ne correspond pas à son type » ;
  6. 10 Mo + 1 octet → « 10 Mo maximum » ; fichier vide → « Aucun fichier reçu » ;
  7. `read` d'un chemin absent → `INTERN_DOCUMENT_NOT_FOUND` ; chemin `../x` → `FORBIDDEN` ;
  8. `delete` hors transaction → fichier supprimé immédiatement.

- [ ] **Step 2 : Run** → FAIL.

- [ ] **Step 3 : Implémentation** — reprendre la structure de `MissionAttachmentStore` (racine `@Value("${app.storage-path:./uploads/hr}")`,
  suppression après commit, retrait du fichier si rollback, `resolve` anti-« ../ »), avec :

```java
    static final long MAX_BYTES = 10L * 1024 * 1024;
    /** extension → content type stocké. Le type annoncé par le navigateur n'est pas fiable pour .doc/.docx. */
    static final Map<String, String> TYPES = Map.of(
            "pdf",  "application/pdf",
            "jpg",  "image/jpeg",
            "jpeg", "image/jpeg",
            "png",  "image/png",
            "doc",  "application/msword",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");

    public record Stored(String relativePath, String name, String contentType, long size) {}
    public record Payload(byte[] bytes, String name, String contentType) {}

    public Stored save(Long internId, MultipartFile file) {
        if (file == null || file.isEmpty()) throw invalid("Aucun fichier reçu");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        String type = TYPES.get(ext);
        if (type == null) throw invalid("Formats acceptés : PDF, JPG, PNG, DOC, DOCX");
        if (file.getSize() > MAX_BYTES) throw invalid("Document : 10 Mo maximum");
        byte[] bytes = readBytes(file);
        if (!contentMatches(ext, bytes)) throw invalid("Le contenu du fichier ne correspond pas à son type (" + ext.toUpperCase() + " attendu)");
        String relative = "interns/" + internId + "/" + UUID.randomUUID() + "." + ("jpeg".equals(ext) ? "jpg" : ext);
        Path target = resolve(relative);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException e) {
            log.error("Intern {}: document not stored: {}", internId, e.getMessage());
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Document non enregistré");
        }
        removeIfRolledBack(target);
        if (name.length() > 255) name = name.substring(name.length() - 255);
        return new Stored(relative, name, type, bytes.length);
    }

    static boolean contentMatches(String ext, byte[] b) {
        return switch (ext) {
            case "pdf" -> startsWith(b, 0x25, 0x50, 0x44, 0x46);                          // %PDF
            case "png" -> startsWith(b, 0x89, 0x50, 0x4E, 0x47);
            case "jpg", "jpeg" -> startsWith(b, 0xFF, 0xD8, 0xFF);
            case "doc" -> startsWith(b, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1);  // OLE2
            case "docx" -> startsWith(b, 0x50, 0x4B, 0x03, 0x04);                         // ZIP
            default -> false;
        };
    }
```
Erreurs : `INTERN_DOCUMENT_INVALID` (format/taille/contenu), `INTERN_DOCUMENT_NOT_FOUND` (fichier absent), `INTERNAL_ERROR` (écriture).

- [ ] **Step 4 : Tests du service** (`InternDocumentService(docRepo, internRepo, internshipRepo, store, access, listTypeRepo, listValueRepo, history, mapper, lookups)`) :
  1. `upload` : sans MANAGE → `FORBIDDEN` ; dossier archivé → `INTERN_ARCHIVED` ; type absent ou d'une autre liste →
     `INTERN_DOCUMENT_INVALID` « Type de document inconnu » ; `internshipId` d'un autre stagiaire → « Ce stage n'appartient pas à ce stagiaire » ;
     succès → ligne enregistrée (taille, type, auteur), `DOCUMENT_ADDED` « CV — cv.pdf » avec `internshipId` ;
  2. `delete` : sans `RH_DELETE_INTERN_DOCUMENTS` (même avec MANAGE) → `FORBIDDEN` ; déjà supprimé → `INTERN_DOCUMENT_NOT_FOUND` ;
     succès → `deleted = true`, `deletedBy/At`, `store.delete(path)` appelé, `DOCUMENT_DELETED` ;
  3. `download` : document d'un autre pays → `INTERN_NOT_FOUND` (404) ; supprimé → `INTERN_DOCUMENT_NOT_FOUND`.

- [ ] **Step 5 : Implémentation du service** (`@Service @Transactional @RequiredArgsConstructor`) — méthodes
  `InternDocumentDto upload(Long internId, Long typeId, Long internshipId, MultipartFile file, Long callerId)`
  (stagiaire verrouillé `findByIdForUpdate`, `access.require(MANAGE)`, `requireWritable`, type actif de `INTERN_DOCUMENT_TYPE`,
  stage du même stagiaire, `store.save`, enregistrement, historique, DTO) ;
  `void delete(Long docId, Long callerId)` (`access.require(intern, DELETE_DOCS)`, `requireWritable`) ;
  `InternDocumentStore.Payload download(Long docId)` (`@Transactional(readOnly = true)`, `access.requireRead`).
  La liste de l'écran « Documents et conventions » est dans `InternshipQueryService` (Task 6).

- [ ] **Step 6 : Run** `./mvnw -q test -Dtest='InternDocumentStoreTest,InternDocumentServiceTest'` → PASS.

- [ ] **Step 7 : Commit**

```bash
git add src/main/java/com/daf360/rh/internship/InternDocumentStore.java src/main/java/com/daf360/rh/service/InternDocumentService.java \
  src/main/java/com/daf360/rh/dto/internship/DocumentFilter.java src/test/java/com/daf360/rh/internship/InternDocumentStoreTest.java \
  src/test/java/com/daf360/rh/internship/InternDocumentServiceTest.java
git commit -m "feat(internships): documents du dossier stagiaire - stockage local pdf/jpg/png/doc/docx 10 Mo avec signature, suppression selon le droit

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 6 : liste, planning, tableau de bord, documents (requêtes SQL), paramètre d'horizon — TDD

**Files:** Create `service/InternshipQueryService.java`, `service/HrSettingService.java`, DTO `InternFilter`, `InternListRowDto`,
`PlanningFilter`, `PlanningItemDto`, `DashboardDto` ; Tests `InternshipQueryServiceTest`, `HrSettingServiceTest`.

- [ ] **Step 1 : DTO**

```java
public record InternFilter(String q, Long typeId, Long departmentId, Long supervisorId, List<InternshipStatus> status,
                           LocalDate from, LocalDate to, boolean archived, List<Long> paysId) {}

public record InternListRowDto(Long internId, String matricule, String lastName, String firstName, Long paysId,
        String paysName, String schoolName, boolean archived, int internshipCount,
        Long internshipId, String reference, Long typeId, String typeLabel, Long departmentId, String departmentLabel,
        Long supervisorUserId, String supervisorName, LocalDate startDate, LocalDate endDate,
        LocalDate actualEndDate, InternshipStatus status) {}

public record PlanningFilter(LocalDate from, LocalDate to, Long typeId, Long departmentId, Long supervisorId,
                             List<InternshipStatus> status, boolean archived, List<Long> paysId) {}

public record PlanningItemDto(Long internshipId, String reference, Long internId, String matricule, String internName,
        String typeLabel, String departmentLabel, String supervisorName, LocalDate startDate, LocalDate endDate,
        LocalDate actualEndDate, LocalDate effectiveEndDate, InternshipStatus status, boolean archived) {}

public record DashboardDto(long total, Map<InternshipStatus, Long> byStatus, long inProgress, long upcoming, long completed,
        List<CountDto> byDepartment, List<CountDto> byType, List<PlanningItemDto> startingSoon,
        List<PlanningItemDto> endingSoon, int upcomingDays) {}

public record DocumentFilter(Long typeId, Long internId, Long internshipId, String q, List<Long> paysId) {}
```

- [ ] **Step 2 : Tests `InternshipQueryServiceTest`** — `JdbcTemplate` mocké, capture du SQL (`ArgumentCaptor<String>`) et des
  paramètres (`ArgumentCaptor<Object[]>`, via `jdbc.query(sql.capture(), any(RowMapper.class), params.capture())`) :
  1. `list` sans filtre, scope TN : le SQL contient `ROW_NUMBER() OVER (PARTITION BY t.intern_id ORDER BY t.start_date DESC, t.id DESC)`,
     `s.rn = 1`, `i.archived = 0`, `i.pays_id IN (179)`, et `InternshipStatusCalculator.sqlCase("t", "d.today")` ;
  2. `q = "ben_a%"` → paramètre `%ben\_a\%%` et clause `ESCAPE '\'` sur nom, prénom, matricule et « prénom nom » ;
  3. `status = [IN_PROGRESS, SUSPENDED]` → `s.status IN (?, ?)` ; `from/to` → `s.start_date <= ?` et `s.effective_end >= ?` ;
  4. `archived = true` → pas de clause `archived` ;
  5. `paysId=[53]` demandé hors périmètre : `tenantService.resolvePaysList([53])` renvoie `[179]` → c'est 179 qui part en SQL ;
  6. scope non filtré (`resolvePaysList` → null) → pas de clause pays ; la table d'aujourd'hui couvre `SELECT DISTINCT pays_id FROM dbo.interns` ;
  7. `from > to` → `INTERNSHIP_INVALID_PERIOD` « Période invalide » ;
  8. `planning(from, to)` : pas de `rn`, fenêtre de chevauchement, `i.archived = 0` par défaut ; sans fenêtre → pas de clause de dates ;
  9. `dashboard` : horizon lu dans `HrSettingService` (mock 20) → `DATEADD(day, 20, s.today)` dans les requêtes « prochainement » ;
     `byStatus` contient les 5 statuts (0 par défaut) ; `inProgress/upcoming/completed` = IN_PROGRESS / PREPARATION / COMPLETED ;
  10. sans aucun des 4 codes → `FORBIDDEN` (toutes les méthodes).

- [ ] **Step 3 : Run** → FAIL.

- [ ] **Step 4 : Implémentation** (`@Service @Transactional(readOnly = true) @RequiredArgsConstructor` ; dépendances `JdbcTemplate`,
  `TenantService`, `InternshipClock`, `InternAccess`, `HrSettingService`, `InternLookups`)

```java
    /**
     * Base commune : chaque stage du périmètre avec son statut calculé en SQL (même règle que
     * InternshipStatusCalculator), sa fin effective et le « aujourd'hui » de son pays.
     */
    private String base(Collection<Long> paysIds) {
        return "WITH d AS (SELECT pays_id, today FROM " + clock.todayTable(paysIds) + "),\n"
             + "s AS (\n"
             + "  SELECT t.*, i.pays_id AS intern_pays_id, d.today,\n"
             + "         COALESCE(t.actual_end_date, t.end_date) AS effective_end,\n"
             + "         ROW_NUMBER() OVER (PARTITION BY t.intern_id ORDER BY t.start_date DESC, t.id DESC) AS rn,\n"
             + "         COUNT(*) OVER (PARTITION BY t.intern_id) AS internship_count,\n"
             + "         " + InternshipStatusCalculator.sqlCase("t", "d.today") + " AS status\n"
             + "  FROM dbo.internships t\n"
             + "  JOIN dbo.interns i ON i.id = t.intern_id\n"
             + "  JOIN d ON d.pays_id = i.pays_id\n"
             + ")\n";
    }

    /** Pays effectivement lus : drapeaux bornés au périmètre ; null = aucun filtre (rôle « Tous les pays »). */
    private List<Long> pays(List<Long> requested) { return tenantService.resolvePaysList(requested); }

    /** Pays pour lesquels calculer « aujourd'hui » quand il n'y a pas de filtre. */
    private Collection<Long> todayPays(List<Long> paysIds) {
        return paysIds != null ? paysIds : jdbc.queryForList("SELECT DISTINCT pays_id FROM dbo.interns", Long.class);
    }

    public List<InternListRowDto> list(InternFilter f) {
        requireRead();
        assertWindow(f.from(), f.to());
        List<Long> paysIds = pays(f.paysId());
        List<Object> p = new ArrayList<>();
        StringBuilder sql = new StringBuilder(base(todayPays(paysIds))).append("""
                SELECT i.id AS intern_id, i.matricule, i.last_name, i.first_name, i.pays_id, i.archived,
                       i.school_value_id, i.school_label, s.internship_count,
                       s.id AS internship_id, s.reference, s.type_value_id, s.department_id, s.supervisor_user_id,
                       s.start_date, s.end_date, s.actual_end_date, s.status
                FROM dbo.interns i
                JOIN s ON s.intern_id = i.id AND s.rn = 1
                WHERE 1 = 1""");
        if (paysIds != null) sql.append(" AND i.pays_id IN (").append(joinIds(paysIds)).append(")");
        if (!f.archived()) sql.append(" AND i.archived = 0");
        if (f.q() != null && !f.q().isBlank()) {
            String like = "%" + escapeLike(f.q().trim()) + "%";
            sql.append(" AND (i.last_name LIKE ? ESCAPE '\\' OR i.first_name LIKE ? ESCAPE '\\' OR i.matricule LIKE ? ESCAPE '\\'"
                     + " OR CONCAT(i.first_name, ' ', i.last_name) LIKE ? ESCAPE '\\')");
            Collections.addAll(p, like, like, like, like);
        }
        if (f.typeId() != null)       { sql.append(" AND s.type_value_id = ?");      p.add(f.typeId()); }
        if (f.departmentId() != null) { sql.append(" AND s.department_id = ?");      p.add(f.departmentId()); }
        if (f.supervisorId() != null) { sql.append(" AND s.supervisor_user_id = ?"); p.add(f.supervisorId()); }
        appendStatus(sql, p, f.status());
        if (f.to() != null)   { sql.append(" AND s.start_date <= ?");   p.add(f.to()); }
        if (f.from() != null) { sql.append(" AND s.effective_end >= ?"); p.add(f.from()); }
        sql.append(" ORDER BY s.start_date DESC, i.id DESC");
        List<Row> rows = jdbc.query(sql.toString(), (rs, n) -> Row.of(rs), p.toArray());
        return toListRows(rows);   // résout pays, établissement, type, département, encadrant en lots (InternLookups)
    }
```
`requireRead()` : `if (!access.canRead()) throw new AppException(ErrorCode.FORBIDDEN, "Action non autorisée pour votre rôle");`
(appelé en tête de `list`, `planning`, `dashboard`, `documents`) ; `joinIds` n'écrit que des `Long` (pas d'entrée client brute) ; `escapeLike` échappe `\`, `%`, `_`, `[` ; `appendStatus` ajoute
`s.status IN (?, …)` avec `status.name()` ; `assertWindow` lève `INTERNSHIP_INVALID_PERIOD` « Période invalide : « du » est après « au » ».

`planning(PlanningFilter f)` : même base, `SELECT … FROM s JOIN dbo.interns i ON i.id = s.intern_id WHERE 1 = 1` + pays, archivés
(`i.archived = 0` sauf `archived = true`), type / département / encadrant / statuts, fenêtre `s.start_date <= :to AND s.effective_end >= :from`
quand fournie ; tri `s.start_date, s.id` ; DTO `PlanningItemDto` (`internName` = « Prénom Nom »).

`dashboard(List<Long> paysId)` : `int n = settings.upcomingDays()` ;
```sql
-- par statut
<base> SELECT s.status, COUNT(*) n FROM s WHERE 1 = 1 [AND s.intern_pays_id IN (…)] GROUP BY s.status
-- par département / par type (libellés résolus en lots)
<base> SELECT s.department_id AS id, COUNT(*) n FROM s WHERE … GROUP BY s.department_id
<base> SELECT s.type_value_id AS id, COUNT(*) n FROM s WHERE … GROUP BY s.type_value_id
-- commencent prochainement / se terminent prochainement (dossiers non archivés)
<base> SELECT … FROM s JOIN dbo.interns i ON i.id = s.intern_id
       WHERE i.archived = 0 AND s.status = 'PREPARATION' AND s.start_date BETWEEN s.today AND DATEADD(day, n, s.today) …
       ORDER BY s.start_date
<base> SELECT … WHERE i.archived = 0 AND s.status = 'IN_PROGRESS' AND s.effective_end BETWEEN s.today AND DATEADD(day, n, s.today)
       ORDER BY s.effective_end
```
(`<base>` = `base(todayPays(paysIds))` ; partout, `WHERE …` = `WHERE 1 = 1` + la clause pays `AND s.intern_pays_id IN (…)` quand
`paysIds != null` ; `SELECT …` des deux listes = les colonnes de `PlanningItemDto` comme dans `planning`. `n` est un `int` validé
1..365 par `HrSettingService`, concaténé comme littéral ; `total` = somme de `byStatus`.)

`documents(DocumentFilter f)` : `SELECT doc.*, i.matricule, i.first_name, i.last_name, t.reference FROM dbo.intern_documents doc
JOIN dbo.interns i ON i.id = doc.intern_id LEFT JOIN dbo.internships t ON t.id = doc.internship_id WHERE doc.deleted = 0`
+ pays + `typeId` / `internId` / `internshipId` / `q` (nom, prénom, matricule, nom de fichier ; LIKE échappé) ; tri `doc.uploaded_at DESC` ;
libellés de type et noms d'auteurs en lots. Les documents des dossiers archivés restent listés (RG5).

- [ ] **Step 5 : `HrSettingService` + test** (`HrSettingServiceTest` : absent → 15 ; valeur « abc » → 15 ; « 30 » → 30 ;
  `setUpcomingDays(0)` / `366` → `INTERN_INVALID` « Horizon : entre 1 et 365 jours » ; `setUpcomingDays(20)` enregistre « 20 » et `updatedBy`)

```java
@Service
@RequiredArgsConstructor
public class HrSettingService {
    public static final int DEFAULT_UPCOMING_DAYS = 15;
    private final HrSettingRepository repo;

    @Transactional(readOnly = true)
    public int upcomingDays() {
        return repo.findById(HrSetting.INTERNSHIP_UPCOMING_DAYS).map(HrSetting::getValue).map(v -> {
            try { int n = Integer.parseInt(v.trim()); return n >= 1 && n <= 365 ? n : DEFAULT_UPCOMING_DAYS; }
            catch (NumberFormatException e) { return DEFAULT_UPCOMING_DAYS; }
        }).orElse(DEFAULT_UPCOMING_DAYS);
    }

    @Transactional
    public int setUpcomingDays(int days, Long callerId) {
        if (days < 1 || days > 365) throw new AppException(ErrorCode.INTERN_INVALID, "Horizon : entre 1 et 365 jours");
        HrSetting s = repo.findById(HrSetting.INTERNSHIP_UPCOMING_DAYS).orElseGet(() -> HrSetting.builder()
                .key(HrSetting.INTERNSHIP_UPCOMING_DAYS)
                .description("Stages — horizon « prochainement » du tableau de bord, en jours").build());
        s.setValue(String.valueOf(days));
        s.setUpdatedBy(callerId);
        repo.save(s);
        return days;
    }
}
```

- [ ] **Step 6 : Run** `./mvnw -q test -Dtest='InternshipQueryServiceTest,HrSettingServiceTest'` → PASS.

- [ ] **Step 7 : Commit**

```bash
git add src/main/java/com/daf360/rh/service/InternshipQueryService.java src/main/java/com/daf360/rh/service/HrSettingService.java \
  src/main/java/com/daf360/rh/dto/internship src/test/java/com/daf360/rh/internship/InternshipQueryServiceTest.java \
  src/test/java/com/daf360/rh/internship/HrSettingServiceTest.java
git commit -m "feat(internships): liste (stage le plus recent), planning, tableau de bord et documents en SQL avec statut calcule, horizon parametrable

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 7 : encadrant (Self-Service) — TDD

**Files:** Create `service/SupervisorInternService.java`, `dto/internship/MyInternDto.java` ; Test `SupervisorInternServiceTest`.

- [ ] **Step 1 : DTO**

```java
/** Ce que voit l'encadrant (§2) : jamais l'appréciation RH, ni les coordonnées, ni l'historique. */
public record MyInternDto(Long internshipId, String reference, Long internId, String internName, String matricule,
        String schoolName, String specialty, String studyLevelLabel, String typeLabel, String subject,
        String departmentLabel, LocalDate startDate, LocalDate endDate, LocalDate actualEndDate,
        InternshipStatus status, String supervisorAppraisal, OffsetDateTime supervisorAppraisalAt,
        boolean archived, boolean appraisalEditable) {}
```

- [ ] **Step 2 : Tests** :
  1. `list(caller)` → seulement `findBySupervisorUserIdOrderByStartDateDescIdDesc(caller)` ; aucun contrôle de permission ni de pays ;
     le DTO ne porte pas `hrAppraisal` (vérifier par réflexion : `MyInternDto.class.getRecordComponents()` sans « hr ») ;
  2. `detail(id, caller)` d'un stage encadré par un autre → `INTERNSHIP_NOT_FOUND` ;
  3. `saveAppraisal` : encadrant → texte rogné, `supervisorAppraisalBy = caller`, `At`, historique `SUPERVISOR_APPRAISAL`
     « Appréciation encadrant saisie » ; non-encadrant → `INTERNSHIP_NOT_FOUND` ; dossier archivé → `INTERN_ARCHIVED` ;
     5000 caractères → `INTERN_INVALID` ;
  4. `appraisalEditable` = dossier non archivé.

- [ ] **Step 3 : Run** → FAIL. **Step 4 : Implémenter** (`@Service @Transactional @RequiredArgsConstructor` ; dépendances
  `InternshipRepository`, `InternRepository`, `InternHistoryWriter`, `InternMapper`, `InternshipClock`) :

```java
    @Transactional(readOnly = true)
    public List<MyInternDto> list(Long callerId) {
        List<Internship> mine = internshipRepo.findBySupervisorUserIdOrderByStartDateDescIdDesc(callerId);
        return mapper.myInterns(mine);   // charge les stagiaires et libellés en lots, statut Java par pays
    }

    @Transactional(readOnly = true)
    public MyInternDto detail(Long internshipId, Long callerId) {
        Internship s = internshipRepo.findById(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> notFound(internshipId));
        return mapper.myInterns(List.of(s)).get(0);
    }

    public MyInternDto saveAppraisal(Long internshipId, String text, Long callerId) {
        Internship s = internshipRepo.findByIdForUpdate(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> notFound(internshipId));
        Intern intern = internRepo.findById(s.getInternId()).orElseThrow(() -> notFound(internshipId));
        if (Boolean.TRUE.equals(intern.getArchived())) {
            throw new AppException(ErrorCode.INTERN_ARCHIVED, "Dossier archivé : l'appréciation n'est plus modifiable");
        }
        String t = InternRules.appraisal(text);
        s.setSupervisorAppraisal(t);
        s.setSupervisorAppraisalBy(t == null ? null : callerId);
        s.setSupervisorAppraisalAt(t == null ? null : OffsetDateTime.now());
        s.setUpdatedBy(callerId);
        s.setUpdatedAt(OffsetDateTime.now());
        internshipRepo.save(s);
        history.write(intern.getId(), s.getId(), InternshipEvent.SUPERVISOR_APPRAISAL,
                t == null ? "Appréciation encadrant effacée" : "Appréciation encadrant saisie", callerId);
        return mapper.myInterns(List.of(s)).get(0);
    }
```

- [ ] **Step 5 : Run** `./mvnw -q test -Dtest=SupervisorInternServiceTest` → PASS. **Step 6 : Commit**

```bash
git add src/main/java/com/daf360/rh/service/SupervisorInternService.java src/main/java/com/daf360/rh/dto/internship/MyInternDto.java \
  src/main/java/com/daf360/rh/internship/InternMapper.java src/test/java/com/daf360/rh/internship/SupervisorInternServiceTest.java
git commit -m "feat(internships): Self-Service encadrant - ses stagiaires en lecture seule et appreciation encadrant

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 8 : contrôleur, protection des valeurs de liste, suite complète

**Files:** Create `controller/InternshipController.java`, `internship/InternListUsage.java` ; Modify `lists/ConfigurableListService.java`,
`src/test/java/com/daf360/rh/lists/ConfigurableListServiceTest.java`.

- [ ] **Step 1 : Contrôleur** (même `actorId(auth)` que `MissionController`, sans repli)

```java
@RestController
@RequestMapping("/api/hr/internships")
@RequiredArgsConstructor
public class InternshipController {

    private static final String READ   = "hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS','RH_SET_INTERNSHIP_END_DATE')";
    private static final String MANAGE = "hasAuthority('RH_MANAGE_INTERNS')";

    private final InternshipService service;
    private final InternDocumentService documents;
    private final InternshipQueryService queries;
    private final SupervisorInternService supervisor;
    private final HrSettingService settings;

    // ── Liste et dossier ──
    @GetMapping("/interns") @PreAuthorize(READ)
    public List<InternListRowDto> list(@RequestParam(required = false) String q, @RequestParam(required = false) Long typeId,
            @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long supervisorId,
            @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.list(new InternFilter(q, typeId, departmentId, supervisorId, status, from, to, archived, paysId));
    }

    @GetMapping("/interns/{id}") @PreAuthorize(READ)
    public InternDossierDto dossier(@PathVariable Long id) { return service.dossier(id); }

    @PostMapping("/interns") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDossierDto create(@RequestBody CreateInternRequest req, Authentication auth) { return service.create(req, actorId(auth)); }

    @PutMapping("/interns/{id}") @PreAuthorize(MANAGE)
    public InternDossierDto updateIntern(@PathVariable Long id, @RequestBody InternIdentityRequest req, Authentication auth) {
        return service.updateIntern(id, req, actorId(auth));
    }

    @PostMapping("/interns/{id}/internships") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDossierDto addInternship(@PathVariable Long id, @RequestBody InternshipRequest req, Authentication auth) {
        return service.addInternship(id, req, actorId(auth));
    }

    @PostMapping("/interns/{id}/archive") @PreAuthorize(MANAGE)
    public InternDossierDto archive(@PathVariable Long id, Authentication auth) { return service.archive(id, actorId(auth)); }

    @PostMapping("/interns/{id}/unarchive") @PreAuthorize(MANAGE)
    public InternDossierDto unarchive(@PathVariable Long id, Authentication auth) { return service.unarchive(id, actorId(auth)); }

    // ── Stage ──
    @PutMapping("/internships/{id}") @PreAuthorize(MANAGE)
    public InternDossierDto updateInternship(@PathVariable Long id, @RequestBody InternshipRequest req, Authentication auth) {
        return service.updateInternship(id, req, actorId(auth));
    }

    @PostMapping("/internships/{id}/suspend") @PreAuthorize(MANAGE)
    public InternDossierDto suspend(@PathVariable Long id, @RequestBody(required = false) ReasonRequest r, Authentication auth) {
        return service.suspend(id, r == null ? null : r.reason(), actorId(auth));
    }

    @PostMapping("/internships/{id}/cancel") @PreAuthorize(MANAGE)
    public InternDossierDto cancel(@PathVariable Long id, @RequestBody(required = false) ReasonRequest r, Authentication auth) {
        return service.cancel(id, r == null ? null : r.reason(), actorId(auth));
    }

    @PostMapping("/internships/{id}/resume") @PreAuthorize(MANAGE)
    public InternDossierDto resume(@PathVariable Long id, Authentication auth) { return service.resume(id, actorId(auth)); }

    @PostMapping("/internships/{id}/close") @PreAuthorize(MANAGE)
    public InternDossierDto close(@PathVariable Long id, Authentication auth) { return service.close(id, actorId(auth)); }

    @PostMapping("/internships/{id}/reopen") @PreAuthorize(MANAGE)
    public InternDossierDto reopen(@PathVariable Long id, Authentication auth) { return service.reopen(id, actorId(auth)); }

    @PutMapping("/internships/{id}/actual-end-date") @PreAuthorize("hasAuthority('RH_SET_INTERNSHIP_END_DATE')")
    public InternDossierDto actualEndDate(@PathVariable Long id, @RequestBody(required = false) DateRequest r, Authentication auth) {
        return service.setActualEndDate(id, r == null ? null : r.date(), actorId(auth));
    }

    @PutMapping("/internships/{id}/hr-appraisal") @PreAuthorize(MANAGE)
    public InternDossierDto hrAppraisal(@PathVariable Long id, @RequestBody(required = false) TextRequest r, Authentication auth) {
        return service.setHrAppraisal(id, r == null ? null : r.text(), actorId(auth));
    }

    // ── Documents ──
    @GetMapping("/documents") @PreAuthorize(READ)
    public List<InternDocumentDto> documents(@RequestParam(required = false) Long typeId, @RequestParam(required = false) Long internId,
            @RequestParam(required = false) Long internshipId, @RequestParam(required = false) String q,
            @RequestParam(required = false) List<Long> paysId) {
        return queries.documents(new DocumentFilter(typeId, internId, internshipId, q, paysId));
    }

    @PostMapping(value = "/interns/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(MANAGE)
    public InternDocumentDto upload(@PathVariable Long id, @RequestPart("file") MultipartFile file,
                                    @RequestParam Long typeId, @RequestParam(required = false) Long internshipId, Authentication auth) {
        return documents.upload(id, typeId, internshipId, file, actorId(auth));
    }

    /** Consultation (inline) ou téléchargement (?download=true). */
    @GetMapping("/documents/{docId}") @PreAuthorize(READ)
    public ResponseEntity<byte[]> download(@PathVariable Long docId, @RequestParam(defaultValue = "false") boolean download) {
        InternDocumentStore.Payload p = documents.download(docId);
        ContentDisposition cd = (download ? ContentDisposition.attachment() : ContentDisposition.inline())
                .filename(p.name(), StandardCharsets.UTF_8).build();
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(p.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString()).body(p.bytes());
    }

    @DeleteMapping("/documents/{docId}") @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('RH_DELETE_INTERN_DOCUMENTS')")
    public void deleteDocument(@PathVariable Long docId, Authentication auth) { documents.delete(docId, actorId(auth)); }

    // ── Planning, tableau de bord, référentiels ──
    @GetMapping("/planning") @PreAuthorize(READ)
    public List<PlanningItemDto> planning(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long typeId, @RequestParam(required = false) Long departmentId,
            @RequestParam(required = false) Long supervisorId, @RequestParam(required = false) List<InternshipStatus> status,
            @RequestParam(defaultValue = "false") boolean archived, @RequestParam(required = false) List<Long> paysId) {
        return queries.planning(new PlanningFilter(from, to, typeId, departmentId, supervisorId, status, archived, paysId));
    }

    @GetMapping("/dashboard") @PreAuthorize(READ)
    public DashboardDto dashboard(@RequestParam(required = false) List<Long> paysId) { return queries.dashboard(paysId); }

    @GetMapping("/supervisors") @PreAuthorize(READ)
    public List<SupervisorOptionDto> supervisors() { return service.supervisors(); }

    @GetMapping("/pays-options") @PreAuthorize(MANAGE)
    public List<PaysOptionDto> paysOptions() { return service.paysOptions(); }

    @GetMapping("/settings")
    @PreAuthorize("hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS','RH_SET_INTERNSHIP_END_DATE','ADMIN_LISTS')")
    public InternshipSettingsDto getSettings() { return new InternshipSettingsDto(settings.upcomingDays()); }

    @PutMapping("/settings") @PreAuthorize("hasAuthority('ADMIN_LISTS')")
    public InternshipSettingsDto putSettings(@RequestBody InternshipSettingsDto dto, Authentication auth) {
        return new InternshipSettingsDto(settings.setUpcomingDays(dto == null ? 0 : dto.upcomingDays(), actorId(auth)));
    }

    // ── Encadrant (aucune permission : l'affectation suffit) ──
    @GetMapping("/my-interns")
    public List<MyInternDto> myInterns(Authentication auth) { return supervisor.list(actorId(auth)); }

    @GetMapping("/my-interns/{internshipId}")
    public MyInternDto myIntern(@PathVariable Long internshipId, Authentication auth) { return supervisor.detail(internshipId, actorId(auth)); }

    @PutMapping("/my-interns/{internshipId}/appraisal")
    public MyInternDto myAppraisal(@PathVariable Long internshipId, @RequestBody TextRequest r, Authentication auth) {
        return supervisor.saveAppraisal(internshipId, r == null ? null : r.text(), actorId(auth));
    }

    /** JWT subject, WITHOUT a fallback (same as MissionController): the id decides who acts and who supervises. */
    private Long actorId(Authentication auth) {
        if (auth == null || auth.getPrincipal() == null) {
            throw new org.springframework.security.access.AccessDeniedException("Utilisateur non authentifié");
        }
        try {
            return Long.valueOf(auth.getPrincipal().toString());
        } catch (NumberFormatException e) {
            throw new org.springframework.security.access.AccessDeniedException("Identité utilisateur illisible");
        }
    }
}
```

- [ ] **Step 2 : Valeurs de liste utilisées** — `internship/InternListUsage.java` :

```java
@Component
@RequiredArgsConstructor
public class InternListUsage {
    private final JdbcTemplate jdbc;

    /** Valeur de liste portée par un stagiaire, un stage ou un document (clés étrangères de V156). */
    public boolean isUsed(Long valueId) {
        Integer n = jdbc.queryForObject("""
                SELECT CASE WHEN EXISTS (SELECT 1 FROM dbo.interns WHERE school_value_id = ? OR study_level_value_id = ?)
                              OR EXISTS (SELECT 1 FROM dbo.internships WHERE type_value_id = ?)
                              OR EXISTS (SELECT 1 FROM dbo.intern_documents WHERE type_value_id = ?)
                            THEN 1 ELSE 0 END""", Integer.class, valueId, valueId, valueId, valueId);
        return n != null && n == 1;
    }
}
```
Dans `ConfigurableListService` : nouveau champ `private final com.daf360.rh.internship.InternListUsage internListUsage;` et, dans
`deleteListValue`, après le contrôle `contract_type` :
```java
        if (internListUsage.isUsed(id)) {
            throw new AppException(ErrorCode.LIST_VALUE_IN_USE,
                    "Valeur utilisée par des stagiaires, des stages ou des documents — désactivez-la plutôt que de la supprimer");
        }
```
Dans `ConfigurableListServiceTest` : `@Mock com.daf360.rh.internship.InternListUsage internListUsage;` + un test
`delete_valueUsedByInterns_isRefused` (`when(internListUsage.isUsed(42L)).thenReturn(true)` → `LIST_VALUE_IN_USE`, `valueRepo.delete` jamais appelé).

- [ ] **Step 3 : Compiler, tests du module, suite complète**

```bash
cd /c/Temp/rh-stg
./mvnw -q -DskipTests compile
./mvnw -q test -Dtest='Intern*Test,Internship*Test,HrSettingServiceTest,SupervisorInternServiceTest,ConfigurableListServiceTest'
./mvnw test 2>&1 | tail -40 > /c/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad/stg-full.txt
grep -E "Tests run:|FAIL" /c/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad/stg-full.txt | tail -5
```
Expected : tests stages verts ; suite complète = les 18 échecs préexistants seulement. Pour comparer les classes en échec à
la base : `git worktree add C:/Temp/rh-base 9473d5c`, même `./mvnw test` dedans, comparer les deux listes de classes en échec,
puis `git worktree remove C:/Temp/rh-base` (jamais `rm -rf` sur un worktree).

- [ ] **Step 4 : Commit**

```bash
git add src/main/java/com/daf360/rh/controller/InternshipController.java src/main/java/com/daf360/rh/internship/InternListUsage.java \
  src/main/java/com/daf360/rh/lists/ConfigurableListService.java src/test/java/com/daf360/rh/lists/ConfigurableListServiceTest.java
git commit -m "feat(internships): API /api/hr/internships (dossiers, stages, documents, planning, tableau de bord, parametres, encadrant) + valeurs de liste protegees

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 9 : rh-frontend — modèle, service, accès, affichage, menu, routes, i18n

**Files:** Create `modules/internships/{internship.model.ts, internship.service.ts, internship-access.ts, internship-display.ts,
internship-display.spec.ts, internships.routes.ts}` ; Modify `app.routes.ts`, `layout/hr-shell.component.ts`,
`shared/permission-labels.const.ts`, `public/assets/i18n/fr.json`, `en.json`.

- [ ] **Step 1 : `internship.model.ts`** (miroir exact des DTO Java)

```ts
export type InternshipStatus = 'PREPARATION' | 'IN_PROGRESS' | 'COMPLETED' | 'SUSPENDED' | 'CANCELLED';
export const INTERNSHIP_STATUSES: InternshipStatus[] = ['PREPARATION', 'IN_PROGRESS', 'COMPLETED', 'SUSPENDED', 'CANCELLED'];
export type InternshipManualStatus = 'SUSPENDED' | 'CANCELLED';
export type InternshipEvent =
  | 'CREATED' | 'INTERN_UPDATED' | 'INTERNSHIP_CREATED' | 'UPDATED' | 'STATUS_MANUAL' | 'STATUS_MANUAL_REMOVED'
  | 'CLOSED' | 'REOPENED' | 'END_DATE_SET' | 'HR_APPRAISAL' | 'SUPERVISOR_APPRAISAL' | 'ARCHIVED' | 'UNARCHIVED'
  | 'DOCUMENT_ADDED' | 'DOCUMENT_DELETED';

export interface InternIdentityPayload {
  paysId: number | null; lastName: string; firstName: string; phone: string; email: string;
  idNumber: string | null; birthDate: string | null; address: string | null;
  schoolValueId: number | null; schoolLabel: string | null; specialty: string;
  studyLevelId: number | null; academicYear: string;
}
export interface InternshipPayload {
  typeId: number | null; subject: string; departmentId: number | null; supervisorUserId: number | null;
  startDate: string | null; endDate: string | null; stipendAmount: number | null; comment: string | null;
}
export interface CreateInternPayload { intern: InternIdentityPayload; internship: InternshipPayload; }

export interface Internship {
  id: number; internId: number; reference: string; typeId: number; typeLabel: string | null; subject: string;
  departmentId: number; departmentLabel: string | null; supervisorUserId: number; supervisorName: string | null;
  startDate: string; endDate: string; actualEndDate: string | null; effectiveEndDate: string;
  stipendAmount: number | null; stipendCurrency: string | null; comment: string | null;
  status: InternshipStatus; manualStatus: InternshipManualStatus | null; manualStatusReason: string | null;
  manualStatusByName: string | null; manualStatusAt: string | null;
  closed: boolean; closedByName: string | null; closedAt: string | null;
  hrAppraisal: string | null; hrAppraisalByName: string | null; hrAppraisalAt: string | null;
  supervisorAppraisal: string | null; supervisorAppraisalByName: string | null; supervisorAppraisalAt: string | null;
  createdByName: string | null; createdAt: string;
}
export interface InternDocument {
  id: number; internId: number; internMatricule: string; internName: string; internshipId: number | null;
  internshipReference: string | null; typeId: number; typeLabel: string | null; fileName: string;
  contentType: string; sizeBytes: number; uploadedByName: string | null; uploadedAt: string;
}
export interface InternHistoryEntry {
  id: number; internshipId: number | null; internshipReference: string | null; event: InternshipEvent;
  details: string | null; actorUserId: number | null; actorName: string | null; createdAt: string;
}
export interface InternDossier {
  id: number; matricule: string; paysId: number; paysName: string | null; paysCurrency: string | null;
  lastName: string; firstName: string; phone: string; email: string; idNumber: string | null; birthDate: string | null;
  address: string | null; schoolValueId: number | null; schoolLabel: string | null; schoolName: string | null;
  specialty: string; studyLevelId: number; studyLevelLabel: string | null; academicYear: string;
  archived: boolean; archivedAt: string | null; archivedByName: string | null;
  createdByName: string | null; createdAt: string; updatedByName: string | null; updatedAt: string | null;
  internships: Internship[]; documents: InternDocument[]; history: InternHistoryEntry[];
}
export interface InternListRow {
  internId: number; matricule: string; lastName: string; firstName: string; paysId: number; paysName: string | null;
  schoolName: string | null; archived: boolean; internshipCount: number; internshipId: number; reference: string;
  typeId: number; typeLabel: string | null; departmentId: number; departmentLabel: string | null;
  supervisorUserId: number; supervisorName: string | null; startDate: string; endDate: string;
  actualEndDate: string | null; status: InternshipStatus;
}
export interface InternFilter {
  q?: string; typeId?: number; departmentId?: number; supervisorId?: number; status?: InternshipStatus[];
  from?: string; to?: string; archived?: boolean; paysId?: string;
}
export interface PlanningItem {
  internshipId: number; reference: string; internId: number; matricule: string; internName: string;
  typeLabel: string | null; departmentLabel: string | null; supervisorName: string | null;
  startDate: string; endDate: string; actualEndDate: string | null; effectiveEndDate: string;
  status: InternshipStatus; archived: boolean;
}
export interface PlanningFilter extends Omit<InternFilter, 'q'> {}
export interface CountItem { id: number; label: string | null; count: number; }
export interface InternshipDashboard {
  total: number; byStatus: Record<InternshipStatus, number>; inProgress: number; upcoming: number; completed: number;
  byDepartment: CountItem[]; byType: CountItem[]; startingSoon: PlanningItem[]; endingSoon: PlanningItem[]; upcomingDays: number;
}
export interface DocumentFilter { typeId?: number; internId?: number; internshipId?: number; q?: string; paysId?: string; }
export interface SupervisorOption { id: number; fullName: string; email: string | null; paysId: number | null; }
export interface PaysOption { id: number; label: string; currency: string | null; }
export interface InternshipSettings { upcomingDays: number; }
```

- [ ] **Step 2 : `internship.service.ts`** — `base = ${environment.hrApiUrl}/api/hr/internships`. Méthodes :
  `list(f)`, `get(id)`, `create(p)`, `updateIntern(id, p)`, `addInternship(internId, p)`, `updateInternship(id, p)`,
  `suspend(id, reason)`, `cancel(id, reason)`, `resume(id)`, `close(id)`, `reopen(id)`, `setActualEndDate(id, date: string | null)`,
  `setHrAppraisal(id, text)`, `archive(id)`, `unarchive(id)`, `documents(f)`, `upload(internId, file, typeId, internshipId?)`
  (FormData `file`, `typeId`, `internshipId`), `documentBlob(docId, download: boolean)` (`responseType: 'blob'` — le jeton passe
  par l'intercepteur ; ouverture via `URL.createObjectURL`, révoquée après 60 s), `deleteDocument(docId)`, `planning(f)`,
  `dashboard(pays?)`, `supervisors()`, `paysOptions()`, `settings()`, `saveSettings(s)`. Helper `toParams(f)` : valeurs vides
  ignorées, `status` et `paysId` répétés (comme `mission.service.ts#toParams`), `archived` envoyé seulement si `true`.

- [ ] **Step 3 : `internship-access.ts`**

```ts
import { Internship, InternshipStatus } from './internship.model';

export const INTERN_PERMS = {
  VIEW: 'RH_VIEW_INTERNS',
  MANAGE: 'RH_MANAGE_INTERNS',
  DELETE_DOCS: 'RH_DELETE_INTERN_DOCUMENTS',
  END_DATE: 'RH_SET_INTERNSHIP_END_DATE',
} as const;

/** Toutes les pages « Stages » s'ouvrent avec l'un des quatre codes (lecture). */
export const INTERNS_PAGE: string[] = Object.values(INTERN_PERMS);
export const INTERNS_MANAGE: string[] = [INTERN_PERMS.MANAGE];
/** Carte d'administration « Stages » (horizon) — même droit que les listes. */
export const INTERNS_ADMIN: string[] = ['ADMIN_LISTS'];

export interface InternshipActions {
  edit: boolean; suspend: boolean; cancel: boolean; resume: boolean; close: boolean; reopen: boolean;
  endDate: boolean; hrAppraisal: boolean;
}

/** Même règle que InternshipService (décision 9) ; le serveur revérifie tout. */
export function internshipActions(s: Pick<Internship, 'status' | 'manualStatus' | 'closed'>, archived: boolean,
                                  has: (code: string) => boolean): InternshipActions {
  const manage = !archived && has(INTERN_PERMS.MANAGE);
  const active: InternshipStatus[] = ['PREPARATION', 'IN_PROGRESS'];
  return {
    edit: manage,
    suspend: manage && active.includes(s.status),
    cancel: manage && [...active, 'SUSPENDED'].includes(s.status),
    resume: manage && !!s.manualStatus,
    close: manage && !s.manualStatus && !s.closed,
    reopen: manage && s.closed,
    endDate: !archived && has(INTERN_PERMS.END_DATE),
    hrAppraisal: manage,
  };
}
```

- [ ] **Step 4 : `internship-display.ts` + spec** — `STATUS_VARIANTS: Record<InternshipStatus, BadgeVariant>` = `{ PREPARATION: 'info',
  IN_PROGRESS: 'success', COMPLETED: 'neutral', SUSPENDED: 'warning', CANCELLED: 'danger' }` ; `statusKey(s)` →
  `INTERNSHIPS.STATUS.${s}` ; `eventKey(e)` → `INTERNSHIPS.EVENT.${e}` ; `STATUS_COLORS` (classes Tailwind de barre :
  `bg-info`, `bg-success`, `bg-outline`, `bg-warning`, `bg-danger`) ; `fullName(first, last)` ; `formatSize(bytes)` (« 1,2 Mo ») ;
  ré-exporter `errorMessage`, `blobErrorMessage`, `parseIsoDate`, `toIsoDay`, `localeDate`, `localeOf`, `formatAmount` depuis
  `../missions/mission-display` (pas de copie). Spec : variantes des 5 statuts, `internshipActions` (archivé → tout faux ;
  SUSPENDED → resume + cancel, pas suspend ; clôturé → reopen seul parmi close/reopen ; END_DATE sans MANAGE → endDate seul).

- [ ] **Step 5 : `internships.routes.ts`**

```ts
export const INTERNSHIPS_ROUTES: Routes = [
  { path: '', pathMatch: 'full', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./dashboard/internships-dashboard.component').then(m => m.InternshipsDashboardComponent) },
  { path: 'stagiaires', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./list/interns-list.component').then(m => m.InternsListComponent) },
  { path: 'stagiaires/nouveau', canActivate: [permissionGuard], data: { permissions: INTERNS_MANAGE },
    loadComponent: () => import('./form/intern-new-page.component').then(m => m.InternNewPageComponent) },
  { path: 'stagiaires/:id', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./dossier/intern-dossier.component').then(m => m.InternDossierComponent) },
  { path: 'documents', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./documents/intern-documents-page.component').then(m => m.InternDocumentsPageComponent) },
  { path: 'planning', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./planning/internships-planning.component').then(m => m.InternshipsPlanningComponent) },
];
```
`app.routes.ts`, après le bloc `missions` :
```ts
      // « Stages » (V1) : tableau de bord, liste, nouveau dossier, dossier, documents, planning. Droits et
      // périmètre pays dans rh-service (InternAccess).
      {
        path: 'stages',
        canActivate: [permissionGuard],
        data: { permissions: [...INTERNS_PAGE] },
        loadChildren: () => import('./modules/internships/internships.routes').then(m => m.INTERNSHIPS_ROUTES),
      },
```

- [ ] **Step 6 : Menu** — `hr-shell.component.ts`, dans `APP_NAV_DEFS` juste après le groupe `missions` :

```ts
  // « Stages » (spécification §3) : les cinq écrans du menu RH. Le groupe porte l'union des codes ;
  // « Nouveau dossier stagiaire » n'apparaît qu'avec RH_MANAGE_INTERNS.
  {
    id: 'internships',
    labelKey: 'NAV.INTERNSHIPS_GROUP',
    icon: 'school',
    permissions: [...INTERNS_PAGE],
    children: [
      { id: 'internships-dashboard', labelKey: 'NAV.INTERNSHIPS_DASHBOARD', icon: 'dashboard', route: 'stages', permissions: [...INTERNS_PAGE] },
      { id: 'internships-list', labelKey: 'NAV.INTERNSHIPS_LIST', icon: 'groups', route: 'stages/stagiaires',
        permissions: [...INTERNS_PAGE], activeOn: ['stages/stagiaires/'] },
      { id: 'internships-new', labelKey: 'NAV.INTERNSHIPS_NEW', icon: 'person_add', route: 'stages/stagiaires/nouveau', permissions: [...INTERNS_MANAGE] },
      { id: 'internships-documents', labelKey: 'NAV.INTERNSHIPS_DOCUMENTS', icon: 'folder_open', route: 'stages/documents', permissions: [...INTERNS_PAGE] },
      { id: 'internships-planning', labelKey: 'NAV.INTERNSHIPS_PLANNING', icon: 'view_timeline', route: 'stages/planning', permissions: [...INTERNS_PAGE] },
    ],
  },
```
(Vérifier la sémantique réelle de `activeOn` dans le fichier — préfixes — et l'ajuster pour que `stages/stagiaires/12` allume
« Liste des stagiaires » mais pas `stages/stagiaires/nouveau` ; si impossible, retirer `activeOn`.)

- [ ] **Step 7 : `permission-labels.const.ts`** — après les missions :
```ts
  RH_VIEW_INTERNS:            'Consulter les stagiaires',
  RH_MANAGE_INTERNS:          'Gérer les stagiaires et les stages',
  RH_DELETE_INTERN_DOCUMENTS: 'Supprimer un document stagiaire',
  RH_SET_INTERNSHIP_END_DATE: 'Saisir la date effective de fin de stage',
```

- [ ] **Step 8 : i18n** (`public/assets/i18n/fr.json` et `en.json`, mêmes clés) : `NAV.INTERNSHIPS_GROUP` (« Stages » / « Internships »),
  `NAV.INTERNSHIPS_DASHBOARD` (« Tableau de bord »), `NAV.INTERNSHIPS_LIST` (« Liste des stagiaires »), `NAV.INTERNSHIPS_NEW`
  (« Nouveau dossier stagiaire »), `NAV.INTERNSHIPS_DOCUMENTS` (« Documents et conventions »), `NAV.INTERNSHIPS_PLANNING`
  (« Planning des stages ») ; bloc `INTERNSHIPS` : `STATUS.*` (En préparation, En cours, Terminé, Suspendu, Annulé),
  `EVENT.*` (15 libellés), `COMMON.*` (CLOSE, CANCEL, SAVE, CONFIRM, LOADING, EMPTY, ERROR, ERROR_403, ERROR_404, SELECT, ALL,
  ARCHIVED_BADGE), `LIST.*`, `FORM.*` (libellés des 19 champs §4.2, blocs A/B/C, aides : « Saisie libre si l'établissement n'est
  pas dans la liste », « Montant en {{currency}} », messages de contrôle côté écran identiques au serveur), `DOSSIER.*`, `ACTIONS.*`
  (Modifier, Suspendre, Annuler le stage, Reprendre, Clôturer, Rouvrir, Date effective de fin, Appréciation RH, Nouveau stage,
  Archiver, Désarchiver, avertissement d'archivage), `DOCUMENTS.*`, `PLANNING.*` (vues « Par statut » / « Frise mensuelle »,
  Mois précédent / suivant / Aujourd'hui), `DASHBOARD.*`, `ADMIN.*` ; `ADMIN.shell.tabs.internships` (« Stages »). `ar.json` :
  ne rien ajouter (repli anglais, comme les missions v3).

- [ ] **Step 9 : Tests unitaires et commit**

```bash
cd /c/Temp/rhf-stg
npx ng test --watch=false --include='src/app/modules/internships/**/*.spec.ts' 2>&1 | tail -15
git add src/app/modules/internships/internship.model.ts src/app/modules/internships/internship.service.ts \
  src/app/modules/internships/internship-access.ts src/app/modules/internships/internship-display.ts \
  src/app/modules/internships/internship-display.spec.ts src/app/modules/internships/internships.routes.ts \
  src/app/app.routes.ts src/app/layout/hr-shell.component.ts src/app/shared/permission-labels.const.ts \
  public/assets/i18n/fr.json public/assets/i18n/en.json
```
(`git add` seulement : le commit du front est unique, à la fin de la Task 12, quand tous les composants des routes existent.)
Les specs, elles, doivent passer ici.

---

## Task 10 : rh-frontend — liste des stagiaires et nouveau dossier

**Files:** `list/interns-list.component.{ts,html}`, `form/intern-identity-fields.component.ts`, `form/internship-fields.component.ts`,
`form/intern-new-page.component.ts`, `form/intern-edit-modal.component.ts`, `form/internship-modal.component.ts`.

- [ ] **Step 1 : Champs A + B** — `rh-intern-identity-fields` (standalone, OnPush) : `input value: InternIdentityPayload`,
  `input paysOptions: PaysOption[]`, `input paysLocked: boolean`, `output valueChange`. Composants daf : `daf-form-field`,
  `daf-select`, `daf-multi-date-picker` (date de naissance seule) — mêmes motifs que `mission-form-modal`. Bloc A : Nom*, Prénom*,
  Téléphone*, Email* (type email), CIN / Passeport, Date de naissance, Adresse. Bloc B : Établissement* = `daf-select` searchable
  sur `ConfigurableListService.getListValues('SCHOOL')` + option « Autre (saisie libre) » qui affiche un `daf-form-field`
  (`schoolLabel`) ; Spécialité* ; Niveau d'études* (`STUDY_LEVEL`) ; Année universitaire* (`daf-select` des années
  « AAAA-AAAA » de l'année courante − 1 à + 2, valeur par défaut = année universitaire en cours : septembre bascule) ;
  Pays de rattachement (select `paysOptions`, désactivé si `paysLocked`). Expose `errors(): string[]` (contrôles §4.2 côté écran :
  obligatoires, email `^[^\s@]+@[^\s@]+\.[^\s@]{2,}$`, année).

- [ ] **Step 2 : Champs C** — `rh-internship-fields` : `input value: InternshipPayload`, `input paysId: number | null`,
  `input currency: string | null`, `input supervisors: SupervisorOption[]`, `output valueChange`. Type* (`INTERNSHIP_TYPE`), Sujet*,
  Département* (`GET /api/hr/ref/departments?paysId=` rechargé quand `paysId` change ; valeur effacée si elle n'appartient plus au
  pays), Encadrant* (select searchable sur `supervisors`), Date de début*, Date de fin* (`daf-multi-date-picker` en mode simple,
  aide « postérieure à la date de début »), Gratification (nombre ≥ 0, suffixe `currency` ; si `currency` null : champ désactivé
  avec l'aide « Devise du pays non paramétrée »), Commentaire. `errors()` : obligatoires, fin > début.

- [ ] **Step 3 : Page « Nouveau dossier stagiaire »** — route `stages/stagiaires/nouveau`, `daf-page` + `daf-page-header`
  (titre, sous-titre « Trois blocs : informations personnelles, académiques et du stage ») ; trois `rh-section-card`
  (A, B, C) ; charge `paysOptions()` (défaut = pays de l'utilisateur `UserStore.currentUser().paysId` s'il est dans la liste,
  sinon le premier) et `supervisors()` ; la devise affichée dans le bloc C est `currency` de l'option de pays choisie
  (`PaysOptionDto.currency`). Bouton « Créer le dossier » : bloque si `errors()` non vide
  (liste des erreurs en tête), sinon `create()` → toast « Dossier STG-… créé » → navigation `stages/stagiaires/{id}`. Erreur serveur :
  bandeau `errorMessage(err)`.

- [ ] **Step 4 : Liste** — `interns-list.component` (motif de `missions-list`) : `daf-page`, en-tête avec bouton « Ajouter un
  stagiaire » (si MANAGE) → route nouveau ; 4 `daf-metric-card` (En préparation, En cours, Terminés, Suspendus/Annulés) calculés sur
  la liste reçue ; `daf-search-toolbar` : recherche (nom/prénom/matricule, debounce 300, envoyée en `q`), `filterFields` :
  Type (liste), Département (départements des pays de la liste), Encadrant (`supervisors()`), Statut (multi), Période
  (`daf-multi-date-picker` en plage, « du / au »), case « Afficher les archivés » ; tous les filtres partent au serveur
  (`service.list({...})`) avec les drapeaux de la barre (`injectHeaderPays`) ; vues cartes / tableau (`ToolbarToggleOption`,
  mémorisées par `rememberPageState` comme les missions). Colonnes §4.1 dans l'ordre : Matricule, Nom et prénom, Établissement,
  Type de stage, Département, Encadrant, Date de début, Date de fin (prévue ; si `actualEndDate`, info-bulle « fin effective le … »),
  Statut (badge) + badge « Archivé ». Actions par ligne : Consulter (navigation dossier), Modifier (`rh-intern-edit-modal`),
  Archiver / Désarchiver (confirmation intégrée à la ligne, avertissement si le stage courant est en préparation, en cours ou
  suspendu) — Modifier / Archiver seulement avec MANAGE. Pagination client 10/20/50/100.

- [ ] **Step 5 : Modales** — `rh-intern-edit-modal` (`app-daf-modal`, blocs A + B, pays verrouillé, `updateIntern`) ;
  `rh-internship-modal` (`app-daf-modal`, bloc C, `input mode: 'new' | 'edit'`, `input internship`, `input dossier`
  → `addInternship` ou `updateInternship`). Les deux émettent `saved(InternDossier)`.

- [ ] **Step 6 : Build partiel (pas de commit)** — les routes `stages` chargent des composants écrits aux Tasks 11 et 12
  (dashboard, dossier, documents, planning) : le module ne compile entièrement qu'à la fin de la Task 12, où se fait le commit
  unique du front (Tasks 9 à 12). Ici seulement :

```bash
npx ng build --configuration development 2>&1 | grep -E "ERROR|error TS" | grep -v "internships-dashboard\|intern-dossier\|intern-documents-page\|internships-planning" | head
```
Expected : aucune erreur hors des 4 composants manquants.

---

## Task 11 : rh-frontend — dossier stagiaire (stages, actions, documents, historique)

**Files:** `dossier/intern-dossier.component.{ts,html}`, `dossier/internship-card.component.ts`,
`dossier/internship-action-dialog.component.ts`, `dossier/intern-documents-panel.component.ts`.

- [ ] **Step 1 : Page dossier** — route `stages/stagiaires/:id` ; `service.get(id)` ; `daf-page-header` : « Prénom Nom »,
  sous-titre « Matricule STG-… · pays », badges : statut du stage courant (le premier de `internships`), « Archivé » ; actions
  d'en-tête (MANAGE, dossier non archivé) : « Modifier le dossier » (modale A+B), « Nouveau stage » (modale C, mode new),
  « Archiver » ; dossier archivé : bandeau « Dossier archivé le … par … — lecture seule » + bouton « Désarchiver » (MANAGE).
  Sections (`rh-section-card` + `rh-profile-field` stacked, comme le drawer mission) : **Informations personnelles** (A),
  **Informations académiques** (B : établissement = `schoolName`, spécialité, niveau, année), **Stages** (une
  `rh-internship-card` par stage, courant en tête, les autres repliés « Historique des stages (n) »), **Documents**
  (`rh-intern-documents-panel`), **Historique des actions** (`rh-history-table` : `HistoryEntry` = `{ id: String(h.id),
  category: h.internshipId ? 'INTERNSHIP' : 'INTERN', eventType: h.event, performedAt: h.createdAt, userId: h.actorUserId,
  userName: h.actorName, reference: h.internshipReference, comment: h.details, changes: [] }`, libellés via `eventKey`).
  Après chaque action : remplacer le dossier par la réponse (toutes les actions renvoient `InternDossier`).

- [ ] **Step 2 : Carte de stage** — `rh-internship-card` : `input internship`, `input archived`, `input actions: InternshipActions`,
  `output act(kind)`. Affiche : référence, badge statut, type, sujet, département, encadrant, période prévue, date effective de fin
  (si saisie, « remplace la date prévue pour le statut »), gratification (`formatAmount(amount, currency)`), commentaire, statut
  manuel (motif, par, le), clôture (par, le), **Appréciation RH** (texte, par, le), **Appréciation encadrant** (lecture seule,
  « Saisie par l'encadrant dans son Self-Service », par, le). Boutons selon `actions` : Modifier, Suspendre, Annuler le stage,
  Reprendre, Clôturer, Rouvrir, Date effective de fin, Appréciation RH. Clôturer / Reprendre / Rouvrir : confirmation intégrée
  (« Confirmer ? Oui / Non », pas de `confirm()`).

- [ ] **Step 3 : Dialogue d'action** — `rh-internship-action-dialog` (`app-daf-modal`) : `input mode: 'suspend' | 'cancel' |
  'endDate' | 'hrAppraisal'`, `input internship` ; suspend / cancel : motif obligatoire (≤ 900) ; endDate : date-picker
  (≥ début, aide « Laisser vide pour effacer ») + bouton « Effacer » ; hrAppraisal : textarea (≤ 4000, compteur). Appelle le
  service, émet `done(InternDossier)`, affiche `errorMessage(err)`.

- [ ] **Step 4 : Panneau documents** — `rh-intern-documents-panel` : `input dossier`, `output changed(InternDossier | null)` ;
  tableau : Type, Fichier, Stage (référence ou « Dossier »), Taille, Ajouté par, le ; actions : Consulter (blob inline dans un
  nouvel onglet), Télécharger (blob, `download=true`, lien `<a download>` temporaire), Supprimer (si `RH_DELETE_INTERN_DOCUMENTS`
  et dossier non archivé ; confirmation intégrée) ; bouton « Ajouter un document » (MANAGE, non archivé) →
  `rh-document-upload-modal` avec le stagiaire figé. Après ajout / suppression : recharger le dossier (`changed`).

- [ ] **Step 5 : Build partiel** (comme Task 10 Step 6, en retirant `intern-dossier` des exclusions).

---

## Task 12 : rh-frontend — documents, planning, tableau de bord, administration, guide ; commit

**Files:** `documents/intern-documents-page.component.ts`, `documents/document-upload-modal.component.ts`,
`planning/{internships-planning.component.ts, planning-columns.component.ts, planning-timeline.component.ts, planning-timeline.ts,
planning-timeline.spec.ts}`, `dashboard/internships-dashboard.component.ts`, `modules/admin/internship-settings-admin.component.ts`,
`modules/admin/{admin.component.ts, admin-access.ts, models/admin.model.ts}`, `shared/guide/{guide-pages.ts, help-content.ts}`, i18n.

- [ ] **Step 1 : Modale d'ajout** — `rh-document-upload-modal` : `input intern: { id; label } | null` (null = choix du stagiaire :
  select searchable alimenté par `service.list({ archived: false })`, libellé « Matricule — Prénom Nom ») ; Stage (optionnel,
  stages du stagiaire choisi via `service.get(id)`, « Dossier (aucun stage précis) ») ; Type* (`INTERN_DOCUMENT_TYPE`) ; Fichier*
  (`accept=".pdf,.jpg,.jpeg,.png,.doc,.docx"`, refus côté écran > 10 Mo avec le même message que le serveur) ; `upload()` →
  `done(InternDocument)`.

- [ ] **Step 2 : Écran « Documents et conventions »** — `daf-page` ; filtres : Type, Stagiaire (select sur la liste), Stage
  (dépend du stagiaire), recherche (nom, matricule, nom de fichier → `q`) ; drapeaux de la barre ; tableau : Stagiaire (matricule +
  nom, lien vers le dossier), Stage, Type, Fichier, Taille, Ajouté par, le, actions Consulter / Télécharger / Supprimer (droit) ;
  bouton « Ajouter un document » (MANAGE) → modale avec choix du stagiaire. Un document d'un dossier archivé : suppression masquée.

- [ ] **Step 3 : Planning — logique pure + spec** (`planning-timeline.ts`)

```ts
import { PlanningItem } from '../internship.model';
import { parseIsoDate } from '../internship-display';

export interface TimelineBar { item: PlanningItem; startCol: number; endCol: number; startsBefore: boolean; endsAfter: boolean; }

/** Jours du mois (1..n) et une barre par stage qui chevauche le mois, coupée aux bords (1-based, fin incluse). */
export function monthTimeline(items: PlanningItem[], month: Date): { days: number; bars: TimelineBar[] } {
  const first = new Date(month.getFullYear(), month.getMonth(), 1);
  const last = new Date(month.getFullYear(), month.getMonth() + 1, 0);
  const bars: TimelineBar[] = [];
  for (const item of items) {
    const start = parseIsoDate(item.startDate);
    const end = parseIsoDate(item.effectiveEndDate);
    if (!start || !end || start > last || end < first) continue;
    const from = start < first ? first : start;
    const to = end > last ? last : end;
    bars.push({ item, startCol: from.getDate(), endCol: to.getDate(), startsBefore: start < first, endsAfter: end > last });
  }
  bars.sort((a, b) => a.startCol - b.startCol || a.item.internName.localeCompare(b.item.internName));
  return { days: last.getDate(), bars };
}
```
Spec : stage entièrement dans le mois ; stage qui commence le mois précédent (`startCol = 1`, `startsBefore`) ; qui finit après ;
hors mois → absent ; fin effective (`effectiveEndDate`) utilisée ; février bissextile (2028 → 29 jours).

- [ ] **Step 4 : Composants du planning** — `internships-planning.component` : `daf-page`, bascule de vue « Par statut » /
  « Frise mensuelle » (mémorisée), filtres Type, Département, Encadrant, Statut, « Afficher les archivés », drapeaux.
  Vue **Par statut** (§4.4) : `rh-planning-columns` — `service.planning({...filtres})` sans fenêtre ; 5 colonnes dans l'ordre
  En préparation, En cours, Suspendu, Terminé, Annulé, en-tête avec compteur, cartes (nom, référence, type, département,
  période, encadrant), clic → dossier. Vue **Frise mensuelle** : `rh-planning-timeline` — `service.planning({ from: 1er du mois,
  to: dernier jour })` ; grille CSS : colonne gauche (stagiaire + référence) puis `days` colonnes ; une ligne par barre,
  `grid-column: startCol / endCol + 1`, couleur `STATUS_COLORS[status]`, coins arrondis seulement aux vraies extrémités, info-bulle
  (nom, référence, dates complètes, statut), ligne verticale « aujourd'hui » si dans le mois ; boutons « ‹ Mois précédent »,
  « Mois suivant › », « Aujourd'hui » ; légende des 5 couleurs ; clic → `router.navigate(['/rh/stages/stagiaires', internId])`
  (vérifier le préfixe réel des routes RH dans `app.routes.ts` — utiliser une navigation relative au module si le shell monte
  le remote ailleurs).

- [ ] **Step 5 : Tableau de bord** — `internships-dashboard.component` : `service.dashboard(pays)` ; 4 `daf-metric-card` :
  **Total** (valeur `total`, sous-ligne ventilée « 3 en préparation · 5 en cours · 9 terminés · 1 suspendu · 0 annulé »),
  **En cours**, **À venir**, **Terminés** ; deux cartes « Répartition par département » et « Répartition par type » en barres
  horizontales CSS (largeur = count / max, libellé + valeur, palette neutre unique) ; deux listes « Commencent dans les
  {{n}} prochains jours » et « Se terminent dans les {{n}} prochains jours » (nom, référence, département, date ; clic → dossier ;
  vide → « Aucun stage »). Lien « Modifier l'horizon » vers `/rh/admin?tab=internships` si `ADMIN_LISTS`.

- [ ] **Step 6 : Administration** — `AdminTab` += `'internships'` ; `ADMIN_TAB_ACCESS.internships = ['ADMIN_LISTS']` (commentaire :
  « InternshipController PUT /settings ») ; `TABS` += `{ key: 'internships', category: 'career', labelKey: 'ADMIN.shell.tabs.internships',
  permission: ADMIN_TAB_ACCESS['internships'], icon: 'school', tone: 'teal' }` et `@if (activeTab() === 'internships') { <app-internship-settings-admin /> }` ;
  `internship-settings-admin.component` : champ numérique « Horizon “prochainement” (jours) » (1..365), Enregistrer →
  `saveSettings` + toast ; encart « Les listes Type de stage, Niveau d'études, Établissement et Type de document stagiaire se
  gèrent dans Listes configurables » avec lien `?tab=lists`.

- [ ] **Step 7 : Guide** — `guide-pages.ts` : entrées `internships-dashboard`, `internships-list`, `internships-new`,
  `internship-dossier` (`pattern: /\/stages\/stagiaires\/\d+$/`), `internships-documents`, `internships-planning`, avec les codes
  `INTERNS_PAGE` / `INTERNS_MANAGE` et `helpTab: 'internships'` pour les sous-pages ; `help-content.ts` : onglet « Stages » —
  FAQ : créer un dossier (3 blocs), nouveau stage pour un ancien stagiaire (RG1), statuts automatiques et manuels (priorité),
  clôturer, date effective de fin (droit dédié), deux appréciations (l'encadrant saisit la sienne dans Self-Service › Mes
  stagiaires), documents (formats, 10 Mo, suppression selon le droit), archivage / désarchivage, horizon du tableau de bord ;
  clés i18n FR/EN.

- [ ] **Step 8 : Build, tests, commit**

```bash
cd /c/Temp/rhf-stg
npx ng build --configuration development 2>&1 | tail -15           # Expected: build OK
npx ng test --watch=false --include='src/app/modules/internships/**/*.spec.ts' 2>&1 | tail -15
git add src/app/modules/internships src/app/modules/admin/internship-settings-admin.component.ts \
  src/app/modules/admin/admin.component.ts src/app/modules/admin/admin-access.ts src/app/modules/admin/models/admin.model.ts \
  src/app/app.routes.ts src/app/layout/hr-shell.component.ts src/app/shared/permission-labels.const.ts \
  src/app/shared/guide/guide-pages.ts src/app/shared/guide/help-content.ts public/assets/i18n/fr.json public/assets/i18n/en.json
git status --short
git commit -m "feat(internships): menu RH Stages - tableau de bord, liste des stagiaires, nouveau dossier, dossier (stages, actions, documents, historique), documents et conventions, planning (statuts + frise), horizon en administration

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
`git status --short` ne doit plus rien montrer sous `src/app` après le commit.

---

## Task 13 : shell — Self-Service « Mes stagiaires »

**Files:** Create `src/app/pages/self-service/my-interns.service.ts`, `components/my-interns-drawer.component.ts`,
`components/my-interns-history.component.ts` ; Modify `self-service.component.ts`, `public/assets/i18n/{fr,en,ar}.json`.

- [ ] **Step 1 : Service**

```ts
export type MyInternStatus = 'PREPARATION' | 'IN_PROGRESS' | 'COMPLETED' | 'SUSPENDED' | 'CANCELLED';
export interface MyIntern {
  internshipId: number; reference: string; internId: number; internName: string; matricule: string;
  schoolName: string | null; specialty: string | null; studyLevelLabel: string | null; typeLabel: string | null;
  subject: string; departmentLabel: string | null; startDate: string; endDate: string; actualEndDate: string | null;
  status: MyInternStatus; supervisorAppraisal: string | null; supervisorAppraisalAt: string | null;
  archived: boolean; appraisalEditable: boolean;
}

@Injectable({ providedIn: 'root' })
export class MyInternsService {
  private http = inject(HttpClient);
  private base = `${environment.rhApiUrl}/api/hr/internships/my-interns`;
  list(): Observable<MyIntern[]> { return this.http.get<MyIntern[]>(this.base, { withCredentials: true }); }
  get(id: number): Observable<MyIntern> { return this.http.get<MyIntern>(`${this.base}/${id}`, { withCredentials: true }); }
  saveAppraisal(id: number, text: string | null): Observable<MyIntern> {
    return this.http.put<MyIntern>(`${this.base}/${id}/appraisal`, { text }, { withCredentials: true });
  }
}

/** rh-service renvoie un ProblemDetail : le texte lisible est `detail`. */
export function problemDetail(err: unknown): string | null {
  const body = (err as { error?: { detail?: string; message?: string } } | null)?.error;
  return body?.detail || body?.message || null;
}
```

- [ ] **Step 2 : Drawer** — `app-my-interns-drawer` calqué sur `my-missions-drawer` (modal daf ouvert par un `effect` sur `open()`,
  `ModalClosedSentinelComponent`, badges `daf-badge`, Tailwind, `parseIsoDate`) : `open = input(false)`,
  `internshipId = input<number | null>(null)`, `closed = output<void>()`, `changed = output<void>()`. Mode liste (null) : une carte
  par stage (stagiaire, établissement, type, sujet, département, dates, badge statut avec `STATUS_VARIANTS` = `{ PREPARATION:'info',
  IN_PROGRESS:'success', COMPLETED:'neutral', SUSPENDED:'warning', CANCELLED:'danger' }`) ; clic → détail. Détail : les mêmes
  champs + niveau, spécialité, date effective de fin ; bloc **Mon appréciation** : textarea (≤ 4000, compteur) + « Enregistrer »
  si `appraisalEditable`, sinon texte en lecture seule et « Dossier archivé : appréciation non modifiable ». Jamais d'appréciation
  RH (le DTO ne la porte pas). Erreurs : `problemDetail(err) ?? translate('SELF_SERVICE.INTERNS.ERROR')`.

- [ ] **Step 3 : Historique** — `app-my-interns-history` calqué sur `my-missions-history` : `<app-history-section>` avec colonnes
  Stagiaire, Type, Sujet, Période, Statut (badge), KPI « En cours » / « Terminés », recherche sur stagiaire / sujet, `rowClick` →
  `open.emit(internshipId)`.

- [ ] **Step 4 : Intégration dans `self-service.component.ts`** (points relevés le 2026-12-18) :
  - constante `const INTERNS_SECTION = { sectionId: 'ss-sec-interns', icon: 'school', label: 'SELF_SERVICE.CATEGORY.INTERNS' } as const;`
    et entrée `{ ...INTERNS_SECTION, before: MANAGER_SECTION_BEFORE, kinds: ['interns'] }` dans `BESPOKE_SECTIONS` (après missions) ;
  - `BESPOKE_FOOTER.interns = 'SELF_SERVICE.INTERNS.CARD_FOOTER'` ;
  - les trois `switch` exhaustifs : `bespokeVisible('interns')` → `this.showInternsSection()`, `bespokeCardOptions('interns')` →
    `this.internsCardOptions()`, `openBespoke('interns')` → `this.openIntern(null)` ;
  - `readonly myInterns = signal<MyIntern[]>([])` chargé une fois (`ngOnInit` existant ou constructeur) via
    `MyInternsService.list().pipe(catchError(() => of([])))` ;
  - `showInternsSection = computed(() => this.myInterns().length > 0 && <même test de recherche que showMissionsSection sur
    SELF_SERVICE.INTERNS.CARD_TITLE / CARD_DESC / CATEGORY.INTERNS>)` — visible seulement si l'utilisateur encadre au moins un stage ;
  - `internsCardOptions` (icône `school`, `text-tertiary`, `bg-tertiary-container`, titre / description traduits) ;
  - `showInternsDrawer = signal(false)`, `selectedInternshipId = signal<number | null>(null)`,
    `openIntern(id) { this.selectedInternshipId.set(id); this.showInternsDrawer.set(true); }` ;
  - template : `<app-my-interns-drawer [open]="showInternsDrawer()" [internshipId]="selectedInternshipId()" (closed)="showInternsDrawer.set(false)" (changed)="reloadInterns()" />` ;
  - `historyTabs` : `if (this.showInternsSection()) tabs.push({ id: 'interns', label: t('SELF_SERVICE.INTERN_HISTORY.TITLE') });`
    et `@case ('interns') { <app-my-interns-history (open)="openIntern($event)" /> }` ;
  - `imports` : `MyInternsDrawerComponent`, `MyInternsHistoryComponent`.

- [ ] **Step 5 : i18n** — `SELF_SERVICE.CATEGORY.INTERNS` (« Mes stagiaires »), `SELF_SERVICE.INTERNS.*` (CARD_TITLE « Mes stagiaires »,
  CARD_DESC « Les stagiaires que vous encadrez et votre appréciation », CARD_FOOTER, DRAWER_TITLE, CLOSE, LOADING, EMPTY, ERROR,
  INTERN, SCHOOL, TYPE, SUBJECT, DEPARTMENT, START, END, ACTUAL_END, STATUS_LABEL, LEVEL, SPECIALTY, APPRAISAL, APPRAISAL_HINT
  « Distincte de l'appréciation RH », SAVE, SAVED, ARCHIVED_READONLY, STATUS.{5 statuts}, KPI_IN_PROGRESS, KPI_COMPLETED),
  `SELF_SERVICE.INTERN_HISTORY.*` (TITLE, SUBTITLE, SEARCH, EMPTY, ERROR, COL_INTERN, COL_TYPE, COL_SUBJECT, COL_PERIOD, COL_STATE),
  `SELF_SERVICE.HISTORY_KPI.INTERNS` ; mêmes clés en anglais dans `en.json` et `ar.json` (repli).

- [ ] **Step 6 : Build + commit**

```bash
cd /c/Temp/shell-stg && npx ng build --configuration development 2>&1 | tail -15    # Expected: build OK
git add src/app/pages/self-service/my-interns.service.ts src/app/pages/self-service/components/my-interns-drawer.component.ts \
  src/app/pages/self-service/components/my-interns-history.component.ts src/app/pages/self-service/self-service.component.ts \
  public/assets/i18n/fr.json public/assets/i18n/en.json public/assets/i18n/ar.json
git commit -m "feat(self-service): Mes stagiaires - stages encadres en lecture seule et appreciation encadrant

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 14 : vérification de bout en bout (local)

- [ ] **Step 1 : Image rh-service + rh-frontend depuis les worktrees.** Sauvegarder d'abord les fichiers du conteneur (pas de
  volume sur `/app/uploads`) :

```bash
S=C:/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad
MSYS_NO_PATHCONV=1 docker cp daf360-rh-backend:/app/uploads "$S/uploads-backup-stg"
cat > "$S/compose.internships.yml" <<'EOF'
# Local override: rh backend + rh frontend built from the internships worktrees.
services:
  daf360-rh-backend:
    build:
      context: C:/Temp/rh-stg
      dockerfile: Dockerfile
  daf360-rh-frontend:
    build:
      context: C:/Temp/rhf-stg
      dockerfile: Dockerfile.dev
EOF
cd /c/Users/ITEC2/OneDrive/Documents/projects
docker compose -f docker-compose.dev.yml -f "$S/compose.internships.yml" up -d --build daf360-rh-backend daf360-rh-frontend
MSYS_NO_PATHCONV=1 docker cp "$S/uploads-backup-stg/." daf360-rh-backend:/app/uploads
docker logs daf360-rh-backend 2>&1 | grep -iE "error|exception|Started" | head
```
(Vérifier les noms réels des conteneurs avec `docker ps --format '{{.Names}}'` avant les `docker cp`.) Expected : « Started »,
aucune erreur Hibernate.

- [ ] **Step 2 : Parcours API** — script `$S/stg_e2e.py` (même socle que `mis_e2e_v3.py` : `mint_jwt2.py PEM uid perms scope`,
  `q.sh` pour lire la base ; n'affiche que des ids, statuts et codes HTTP). Utilisateurs (pays 179 sauf mention ; choisir des ids
  réels : `SELECT TOP 5 id, pays_id FROM Users WHERE isActive=1 AND is_employee=1 AND pays_id IN (179,53)`) :
  R = RH avec les 4 codes ; M = RH avec VIEW + MANAGE seulement ; V = VIEW seul ; E = encadrant (collaborateur actif, aucun code) ;
  X = RH 4 codes scopé pays 53. Étapes et attendus :
  1. R `POST /interns` (A+B+C, établissement en saisie libre) → 201, matricule `STG-2026-NNNN`, stage `ST-2026-NNNN`, statut
     `PREPARATION` (début dans 10 jours) ; deux créations en parallèle (threads) → matricules distincts ;
  2. contrôles : fin = début → 400 « postérieure » ; email « abc@ » → 400 ; encadrant inactif → 422 ; département d'un autre pays →
     400 ; gratification avec pays sans devise → 422 (si un tel pays est dans le scope ; sinon noter « non testable ») ;
  3. V `POST /interns` → 403 ; X `GET /interns/{id}` (pays 179) → 404 ;
  4. R `POST /interns/{id}/internships` qui chevauche → 409 ; non chevauchant → 201, la liste montre le plus récent ;
  5. R `suspend` sans motif → 400 ; avec motif → `SUSPENDED` ; `close` → 422 ; `resume` → statut calculé ; `cancel` → `CANCELLED` ;
     `resume` → retour au calcul ; `close` → `COMPLETED` ; `reopen` → calcul ;
  6. M `PUT /internships/{id}/actual-end-date` → 403 ; R avec une date < début → 400 ; avec une date passée ≥ début →
     `COMPLETED` dans le dossier (Java) ET dans `GET /interns?status=COMPLETED` (SQL) — **parité Java/SQL** : pour chaque stage de
     test, comparer `status` du dossier et du planning ;
  7. R `hr-appraisal` → visible dans le dossier ; E `GET /my-interns` → le stage, sans champ `hrAppraisal` ; E `PUT /my-interns/{id}/appraisal`
     → 200 ; V (pas encadrant) même appel → 404 ; R voit l'appréciation encadrant dans le dossier et l'événement `SUPERVISOR_APPRAISAL` ;
  8. documents : R upload PDF + DOCX → 201, fichiers sous `/app/uploads/hr/interns/<id>/` (`docker exec … ls`) ; `.exe` → 400 ; PDF
     renommé `.docx` → 400 ; M `DELETE /documents/{id}` → 403 ; R → 204 et fichier absent du disque ; `GET /documents` liste le restant ;
  9. archivage : R `archive` → la liste par défaut ne le montre plus, `archived=true` oui ; `PUT /interns/{id}` → 409 ; upload → 409 ;
     E appréciation → 409 ; `unarchive` → modifiable ;
  10. `GET /dashboard` : `total` = nombre de stages du scope, `byStatus` cohérent avec le planning ; `PUT /settings {upcomingDays: 30}`
      par M → 403, par un rôle `ADMIN_LISTS` → 200, `startingSoon` contient le stage qui commence dans 10 jours ;
  11. `GET /planning?from=…&to=…` → seulement les stages qui chevauchent ; sans fenêtre → tous les non archivés ;
  12. suppression d'une valeur de liste utilisée (`DELETE /api/hr/lists/values/{typeId}` avec un jeton `ADMIN_LISTS`) → 409 ;
  13. `audit_trail` : `SELECT table_name, action, COUNT(*) FROM audit_trail WHERE table_name LIKE 'intern%' GROUP BY table_name, action` non vide.
  Sortie dans `$S/stg_e2e.out` ; tout doit être vert.

- [ ] **Step 3 : Builds Docker de production des fronts** (sans les lancer) :

```bash
cd /c/Temp/rhf-stg && docker build -f dockerfile -t rhf-stg-check . 2>&1 | tail -5
cd /c/Temp/shell-stg && docker build -f dockerfile -t shell-stg-check . 2>&1 | tail -5
docker image rm rhf-stg-check shell-stg-check
```
Expected : les deux builds aboutissent. Navigateur : **non vérifiable** (connexion Microsoft) — le dire dans le rapport. Le shell
n'est pas dans le compose dev : sa vérification = build de production.

- [ ] **Step 4 : Nettoyage** — script `$S/stg_e2e_cleanup.sql` (scratchpad, pas dans le dépôt) qui supprime dans l'ordre
  `internship_history`, `intern_documents`, `internships`, `interns` des ids créés par le parcours (liste écrite par le script
  dans `$S/stg_e2e_created.json`), remet `INTERNSHIP_UPCOMING_DAYS` à 15, puis `docker exec` pour effacer
  `/app/uploads/hr/interns/<ids>`. Les séquences ne sont PAS remises à zéro (identifiants jamais réutilisés).

---

## Self-review (couverture de la spécification et du design)

- §1 objectifs / §3 organisation des écrans (Tableau de bord, Liste, Nouveau dossier, Documents et conventions, Planning) →
  Tasks 9 à 12 (menu à 5 entrées + dossier).
- §2 profils : RH (4 permissions par rôle, périmètre pays, 404/403) → Tasks 0, 3, 8 ; Encadrant (Self-Service, affectation seule,
  appréciation encadrant, ne voit pas l'appréciation RH) → Tasks 7, 13 ; Administrateur (listes via le gestionnaire existant,
  horizon `ADMIN_LISTS`, droits via l'administration des rôles + libellés) → Tasks 0, 3, 6, 12. « La suppression d'un document
  dépend des droits » → `RH_DELETE_INTERN_DOCUMENTS`.
- §4.1 liste : une ligne par stagiaire (stage le plus récent, décision 1), 9 colonnes, filtres nom/prénom, type, département,
  encadrant, statut, période calendrier (décision 6), actions ajouter / consulter / modifier / archiver → Tasks 6, 10.
- §4.2 création en 3 blocs, 19 champs avec leur caractère obligatoire, établissement liste ou saisie libre, contrôles (fin > début,
  encadrant actif, période obligatoire, matricule automatique + identifiant de stage unique) → Tasks 0, 2, 4, 10.
- §4.3 documents rattachés au dossier (RG7), 7 types, ajouter / consulter / télécharger / supprimer selon les droits, attestation
  de fin = dépôt simple (décision 8) → Tasks 0, 5, 8, 11, 12.
- §4.4 suivi par statut → Task 12 (vue « Par statut ») ; décision utilisateur 7 (frise mensuelle) → Task 12.
- §4.5 clôture (Terminé manuel), date effective de fin réservée (droit dédié) qui remplace la date prévue pour statut et indicateurs
  en conservant la prévue, appréciation RH, dépôt de l'attestation, archivage ; appréciation encadrant distincte ; dossier terminé
  ou archivé consultable → Tasks 4, 6, 7, 11.
- §5 cycle de vie : 3 statuts automatiques, 2 manuels prioritaires, seul le RH les retire, calcul identique Java / SQL, date du jour
  par pays → Tasks 2, 4, 6 ; parité vérifiée en E2E (Task 14).
- §6 tableau de bord : Total ventilé par statut (décision 5), En cours, À venir, Terminés, répartition par département et par type,
  listes « commencent / se terminent prochainement », horizon paramétrable (décision 4) → Tasks 0, 6, 12.
- §7 RG1 (plusieurs stages, « Nouveau stage ») → Tasks 4, 11 ; RG2 (identifiant unique) → Tasks 0, 2 ; RG3 / RG4 (département et
  encadrant obligatoires) → Tasks 0, 4 ; RG5 (consultable, archivés filtrables) → Tasks 6, 10, 11 ; RG6 (seuls les autorisés
  modifient + historique des actions + audit) → Tasks 0, 3, 4, 11 ; RG7 → Tasks 0, 5.
- §8 périmètre V1 entièrement couvert ; hors périmètre V2 (présences, indemnités/paie, grille de compétences, workflow de demande,
  signature, génération automatique) : rien d'implémenté.
- §9 décisions 1 à 8 → respectivement Tasks 6/10, 2, 4, 6/12, 6/12, 6/10, 4/11/13, 5.
- Décisions utilisateur du design : référentiel séparé (1), Self-Service encadrant (2), droits par rôle dans le périmètre pays (3),
  identifiants STG/ST (4), stockage local (5), archivage filtrable et réversible (6), planning deux vues (7), gratification dans la
  devise du pays (8) → couverts ; points de conception tranchés par ce plan : section « Décisions de conception » (15 points).
- Placeholders : aucun `TBD` ; les `…` restants sont des listes d'identifiants SQL `IN (…)` construites par `joinIds`, des
  extraits de données de test, ou des répétitions de clauses définies dans la phrase qui les suit (tableau de bord).
- Cohérence des noms : `InternshipStatus` (5 codes) identique en Java, SQL (`sqlCase`), TS ; `InternshipEvent` = CHECK V156 =
  type TS ; codes de permission identiques en SQL, `PermissionCatalog`, `INTERN_PERMS`, libellés ; `PaysOptionDto(id, label,
  currency)` identique en Java (Task 4) et TS (Task 9).
