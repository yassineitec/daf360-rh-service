# Gestion des stages V1.1 — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Implémenter les évolutions V1.1 du design `docs/superpowers/specs/2026-12-18-internships-v1.1-design.md` par-dessus la V1
(branche `feature/internships`) : numérotation par pays (`STG-TN-2026-001` / `ST-TN-2026-001`), documents dès la création,
réunions de suivi encadrant synchronisées Teams/Outlook (planification RH, report et retour encadrant, relances, calendrier du
shell), questionnaires configurables (encadrant à la réunion de clôture, RH à la clôture), menu « Stages » réduit, stagiaires
« En cours » dans la page « Profils des employés ».

**Architecture:** rh-service : séquences par (type, pays, année) avec code ISO-2 ; nouveau domaine « réunions » (entités
`InternshipMeeting`, `InternshipMeetingPlan`, règles pures `MeetingSchedule` / `MeetingRules`, synchronisation Graph
`MeetingSync` hors transaction, notifications `MeetingNotifier`, service `InternMeetingService`, job de relances
`InternMeetingReminderJob`) ; nouveau domaine « questionnaires » (entités `InternQuestionSet` / `InternQuestion` /
`InternQuestionAnswer`, règles pures `QuestionnaireRules`, service `InternQuestionnaireService`) ; `InternshipService.close`
exige le questionnaire RH ; flux calendrier et liste « profils » dans `InternshipController`. Migration V157 (daf360-sql).
rh-frontend : bloc « Réunions de suivi », dialogue de clôture, questionnaires, administration des questionnaires, création avec
documents, menu réduit, section stagiaires dans Profils. shell : réunions dans « Mes stagiaires » (report, retour, questionnaire)
et dans le calendrier d'accueil.

**Tech Stack:** Spring Boot 4 / JPA / JdbcTemplate / SQL Server 2022 (rh-service), JUnit 5 + Mockito + AssertJ, Microsoft
Graph (service existant `GraphCalendarService`), Angular standalone + signals + `@khalilrebhiitec/daf360` (rh-frontend, shell),
vitest via `ng test`, ngx-translate, T-SQL (daf360-sql).

---

## Règles de travail (toutes les tâches)

- **Local uniquement** : jamais de `git push`. `git add` avec chemins explicites (jamais `git add .` / `-A` / un dossier
  entier qui contiendrait autre chose que les fichiers de la tâche). Messages de commit en français, terminés par la ligne
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Worktrees (branche `feature/internships` partout, empilée sur `feature/missions-spec-v3` non fusionnée — ne pas rebaser,
  ne pas fusionner) : `C:\Temp\rh-stg` (rh-service), `C:\Temp\rhf-stg` (rh-frontend), `C:\Temp\shell-stg` (shell),
  `C:\Temp\sql-stg` (daf360-sql).
- **shell-stg contient des modifications locales NON commitées qui ne doivent JAMAIS être commitées** : `proxy.conf.json`,
  `src/environments/environment.ts`, `src/environments/environment.development.ts` (réglages de dev). Ne jamais les ajouter,
  les restaurer ni les « nettoyer » ; `git status --short` doit les montrer encore modifiées après chaque commit du shell.
- Base : **locale seulement**. Lecture : `bash "$S/q.sh" DAF360_HR "SELECT …"` ; fichier : `bash "$S/qfile.sh" DAF360_HR C:/Temp/…`
  (chemin au format `C:/`), avec `S=C:/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad`.
  Ne jamais afficher de mot de passe ni de secret. Aucune écriture distante (.233 / .19).
- Tests rh-service : `cd /c/Temp/rh-stg && ./mvnw -q test -Dtest=<Classe>` ; suite complète : **18 échecs préexistants connus**
  (9 failures + 9 errors, missions v3 — dernière mesure V1 : `Tests run: 657, Failures: 9, Errors: 9`, fichier
  `$S/stg-full2.txt`) — comparer les classes en échec à cette liste, ne rien « réparer » hors périmètre.
- Fronts : jamais `ng build` dans un dépôt servi par `ng serve`. Les worktrees `C:\Temp\*-stg` ne sont pas servis :
  `npx ng build --configuration development` y est autorisé.
- Erreurs : rh-service renvoie un ProblemDetail ; les fronts lisent `error.detail` (`errorMessage` dans rh-frontend,
  `problemDetail` dans le shell).
- Contrôles de saisie **dans les services** avec des messages français explicites ; pas d'annotations jakarta.validation
  sur les DTO de requête (même règle que la V1).
- `ddl-auto: update` : chaque `@Column` reprend exactement le type de V157 (`nvarchar(n)`, `DATETIMEOFFSET(6)`, `time(0)`),
  sinon Hibernate tenterait d'altérer les tables.
- Pas de `TBD` : si un nom réel diffère de ce plan (colonne, composant de la lib, clé i18n existante), adapter au réel et le
  noter dans le rapport de tâche.

---

## Décisions de conception prises par ce plan (à confirmer par le contrôleur)

1. **Données existantes (écart avec le design)** : le design dit la table locale vide ; en réalité la base locale contient
   **2 dossiers créés le 2026-12-18 par l'utilisateur** (interns 7 et 8, pays 179, `STG-2026-0001/0002`, stages
   `ST-2026-0001/0002`, encadrant 10001) et `intern_sequences` a 2 lignes `(INTERN|INTERNSHIP, 2026, 2)`. V157 **renumérote**
   les identifiants au format V1 (`STG-AAAA-NNNN` / `ST-AAAA-NNNN`) vers le format pays (`STG-TN-2026-001`…) et réamorce les
   séquences par pays ; elle ne supprime aucun dossier. (V156 n'a jamais été déployée ailleurs qu'en local.) L'ancienne table
   `intern_sequences` est recréée (clé `kind, pays_id, year`) : ses compteurs V1 ne servent plus (format différent).
2. **Code pays** : `pays.iso_code` (varchar(3), toutes les lignes locales ont 2 lettres ; TN = 179, EG = 53). Exigé
   `^[A-Z]{2}$` après `UPPER(TRIM)` ; sinon 422 `INTERN_PAYS_CODE_MISSING` **avant** de consommer un numéro.
3. **Graph non configuré** : `GraphCalendarService.isConfigured()` devient `public` (seul changement de ce service, plus sa
   Javadoc « deux consommateurs ») ; sans configuration la réunion est `DISABLED` sans erreur. En local
   (`daf360-rh-backend-dev`) `MS_GRAPH_*` sont vides et `MAIL_ENABLED=false` : E2E en mode `DISABLED`, e-mails non envoyés
   (vérification par les notifications in-app et les journaux).
4. **Statut de synchronisation `PENDING`** ajouté à OK / FAILED / DISABLED : la réunion est enregistrée dans la transaction,
   puis poussée vers Graph **après le commit** (hors verrous) ; `PENDING` ne reste visible que si le serveur tombe entre les
   deux (le bouton « Réessayer la synchronisation » couvre ce cas). `GraphCalendarService` avale ses erreurs : `sync_error`
   porte un message générique (« Échec de la création de l'événement Teams — voir les journaux rh-service »).
5. **Écritures après commit** : `MeetingSync` écrit le résultat Graph (id d'événement, lien, statut) dans une transaction
   `PROPAGATION_REQUIRES_NEW` (`TransactionTemplate`), seule façon fiable d'écrire depuis un `afterCommit`. Les annulations
   Teams après commit n'écrivent rien. Les méthodes d'écriture des réunions ne renvoient rien d'utile : le contrôleur relit
   la liste après l'appel, pour montrer le statut de synchronisation réel.
6. **Organisateur Graph** : la boîte du RH qui planifie (`COALESCE(email, username)`, même convention que les entretiens),
   mémorisée dans `graph_organizer_email` (colonne ajoutée au design, comme `candidate_interviews`) pour mettre à jour /
   annuler même si l'adresse change. Invité : l'encadrant (le RH organisateur est propriétaire de l'événement, il n'est pas
   ré-invité). Une réunion ajoutée par un autre RH a cet autre RH pour organisateur.
7. **Heures** : l'API reçoit et renvoie des `OffsetDateTime` (le navigateur envoie l'instant choisi) ; la récurrence est
   calculée en heure **murale du pays du stagiaire** (`InternshipClock.zone`), donc une réunion hebdomadaire de 10 h reste à
   10 h après un changement d'heure.
8. **Fréquences** : WEEKLY (+7 j), BIWEEKLY (+14 j), MONTHLY (même jour du mois que la 1ʳᵉ, dernier jour si absent —
   calcul toujours depuis la 1ʳᵉ date, donc 31/01 → 28/02 → 31/03), CUSTOM (1 à 60 instants). Bornes : début ≥ date de
   début du stage, jour ≤ fin effective (prévue si pas de fin effective), instant > maintenant, au plus 60 réunions par
   planification, durée 15 à 480 min.
9. **Replanifier** = rappeler `POST /plan` quand des réunions existent : les réunions futures non commencées (PLANNED /
   POSTPONED) sont annulées (Teams compris) et remplacées ; les réunions commencées ou passées sont conservées (les
   nouvelles, dans le futur, viennent forcément après). Les numéros (`seq`) continuent (jamais réutilisés).
10. **Réunion de clôture** (`is_final`) = la dernière réunion non annulée, recalculée après chaque planification, ajout,
    annulation ; quand le drapeau change, le titre de l'événement Teams est mis à jour. **Annuler la réunion de clôture est
    refusé** (422) si la réunion précédente a déjà commencé (sinon le questionnaire encadrant ne serait jamais demandé) :
    ajouter d'abord une autre réunion. Le RH n'annule qu'une réunion pas encore commencée.
11. **Report** : borne du design (nouveau début > maintenant et < début de la réunion suivante non annulée ; dernière : jour
    ≤ fin du stage, borne exclusive = lendemain 00:00 heure du pays) ; durée conservée ; on peut reporter plusieurs fois
    (`postponed_from` = début précédent, chaque report dans l'historique). Seul le **début** est borné (le design ne borne
    pas la fin).
12. **Retour** : une seule fois par réunion (422 « Retour déjà donné » ; pas de modification), autorisé dès `end_at` passé (sans attendre le job) ; il passe
    la réunion à DONE. Dossier archivé → 409 ; réunion annulée → 422.
13. **Relances** : candidates = réunions terminées depuis ≥ 1 h sans retour, non annulées, stage non annulé, dossier non
    archivé ; 1ʳᵉ relance dès 1 h après la fin, puis au plus une par jour calendaire du pays, à partir de 9 h (ex. : relance
    à 23 h → suivante le lendemain 9 h). Chaque tentative est notée (`last_reminder_at`, `reminder_count`), livrée ou non.
    Cron par défaut `0 */15 * * * *`, surchargeable par `app.internships.reminder-cron` (E2E : chaque minute). Un stage
    **clôturé** continue d'être relancé (le retour reste dû).
14. **Effets sur les réunions** : annuler ou clôturer un stage annule ses réunions futures non commencées (Teams compris) ;
    changer l'encadrant met à jour les invitations des réunions futures ; suspendre ne change rien (le RH annule s'il veut).
15. **Questionnaires** : un jeu par (public, type, département), choix du plus spécifique (type+département > type >
    département > tous), un seul actif par combinaison et public (index unique filtré — SQL Server y traite NULL comme une
    valeur). Réponses : TEXT / CHOICE → `answer_text`, RATING_1_5 → `answer_number` 1..5, YES_NO → `answer_number` 1 / 0 ;
    libellé, type et ordre copiés ; réponse rattachée à la réunion (`meeting_id`) pour l'encadrant. Supprimer une question ou
    un jeu garde les réponses (`question_id` mis à NULL). Questionnaire RH : remplacé à chaque clôture (une réouverture puis
    une nouvelle clôture le redemandent).
16. **Droits** : `RH_MANAGE_INTERN_MEETINGS` (rôles qui ont `RH_MANAGE_INTERNS`) ouvre aussi la consultation (ajouté aux codes
    de lecture, comme les 4 codes V1). Questionnaires : administration `ADMIN_LISTS` ; questions RH applicables : MANAGE.
    Profils : n'importe quel code de lecture stages (pas seulement `RH_VIEW_INTERNS` : MANAGE implique la lecture).
17. **Profils des employés** : `GET /profiles/employees` sert aussi de sélecteur (congés, offboarding, paie) — on n'y mêle pas
    les stagiaires. Nouveau `GET /api/hr/internships/active-profiles?search&department&pays` (department = libellé, comme le
    filtre de la page) et une **section « Stagiaires en cours (n) »** au-dessus de la liste paginée (cartes, badge
    « Stagiaire », clic → dossier). Masquée quand un filtre sans objet pour un stagiaire est posé (statut, grade, contrat,
    période d'embauche) — même règle que le backend pour les utilisateurs sans profil.
18. **Notifications** : 4 événements, règle globale, destinataire `SUBJECT` in-app **et** e-mail (`email_routing_recipients`,
    leçon des missions). E-mail coché pour POSTPONED et FEEDBACK_REMINDER ; PLANNED et FEEDBACK_GIVEN en in-app seul
    (l'invitation Teams envoie déjà un e-mail ; l'admin peut cocher l'e-mail, les destinataires existent). Liens :
    encadrant → `/home/self-service?internship={id}` (le shell ouvre le détail), RH → `/rh/stages/stagiaires/{internId}`.
    `NotificationEntityType.INTERNSHIP` ajouté (le lien explicite prime).
19. **Menu** : « Liste des stagiaires » et « Documents et conventions » restent ; routes tableau de bord / planning retirées,
    `stages` redirige vers `stages/stagiaires` ; la route « nouveau » reste (bouton de la liste). Les composants front du
    tableau de bord et du planning **restent dans le dépôt, non routés** (réactivation = 2 lignes) ; l'horizon reste en
    administration (il ne sert qu'au tableau de bord masqué — signalé).
20. **Historique** : nouveaux événements `MEETINGS_PLANNED`, `MEETING_ADDED`, `MEETING_CANCELLED`, `MEETING_POSTPONED`,
    `MEETING_FEEDBACK`, `HR_QUESTIONNAIRE` (CHECK de V156 remplacé par V157). Déclencheurs d'audit sur les 5 nouvelles tables.
21. **Calendrier du shell** : type existant `reunion`, préfixe d'identifiant `stm-` ; `CalendarEvent` gagne `link?` et un clic
    sur une réunion de suivi ouvre le lien Teams (nouvel onglet). Flux = réunions non annulées où l'utilisateur est encadrant
    ou organisateur, dossiers non archivés.
22. **Lecture des réunions** : endpoint séparé `GET /internships/{id}/meetings` (le `InternDossierDto` V1 ne change pas) ; la
    carte de stage charge ses réunions. Le DTO des réunions est le même pour le RH et l'encadrant (l'encadrant ne voit que ses
    stages). Les règles de questionnaire et de report sont dupliquées en TypeScript dans rh-frontend et le shell (comme les
    helpers V1), le serveur faisant foi.

---

## Structure des fichiers

**daf360-sql (`C:\Temp\sql-stg`)**
- Create `db-rh/migration/V157__internships_v1_1.sql`

**rh-service (`C:\Temp\rh-stg`, racine `src/main/java/com/daf360/rh/`)**
- Create enums `domain/enums/MeetingStatus.java`, `MeetingFrequency.java`, `MeetingSyncStatus.java`, `QuestionAudience.java`,
  `QuestionKind.java` ; Modify `domain/enums/InternshipEvent.java`
- Create `domain/InternshipMeeting.java`, `domain/InternshipMeetingPlan.java`, `domain/InternQuestionSet.java`,
  `domain/InternQuestion.java`, `domain/InternQuestionAnswer.java` ; Modify `domain/Intern.java`, `domain/Internship.java`
  (longueur 30)
- Create `repository/InternshipMeetingRepository.java`, `InternshipMeetingPlanRepository.java`, `InternQuestionSetRepository.java`,
  `InternQuestionRepository.java`, `InternQuestionAnswerRepository.java`
- Create `internship/MeetingSchedule.java`, `internship/MeetingRules.java`, `internship/QuestionnaireRules.java`,
  `internship/MeetingSync.java`, `internship/MeetingNotifier.java`, `internship/MeetingMapper.java`,
  `internship/InternMeetingReminderJob.java`
- Modify `internship/InternSequenceService.java`, `internship/InternshipClock.java`, `internship/InternAccess.java`
- Create `service/InternMeetingService.java`, `service/InternQuestionnaireService.java`
- Modify `service/InternshipService.java`, `service/InternshipQueryService.java`, `service/calendar/GraphCalendarService.java`
  (visibilité de `isConfigured`), `controller/InternshipController.java`, `common/PermissionCatalog.java`,
  `common/PermissionDescriptions.java`, `exception/ErrorCode.java`, `notification/NotificationEntityType.java`
- Create DTO `dto/internship/` : `PlanMeetingsRequest`, `AddMeetingRequest`, `PostponeRequest`, `FeedbackRequest`,
  `AnswerRequest`, `CloseRequest`, `MeetingDto`, `MeetingCalendarItemDto`, `QuestionRequest`, `QuestionSetRequest`,
  `QuestionDto`, `QuestionSetDto`, `QuestionnaireDto`, `AnswerDto`, `InternshipQuestionnairesDto`, `InternProfileRowDto`
- Tests `src/test/java/com/daf360/rh/internship/` : Create `MeetingScheduleTest`, `MeetingRulesTest`, `QuestionnaireRulesTest`,
  `MeetingSyncTest`, `InternMeetingServiceTest`, `InternQuestionnaireServiceTest`, `InternMeetingReminderJobTest` ; Modify
  `InternSequenceServiceTest`, `InternshipClockTest`, `InternshipServiceTest`, `InternAccessTest`, `InternshipQueryServiceTest`

**rh-frontend (`C:\Temp\rhf-stg`, racine `src/app/`)**
- Create `modules/internships/meetings/meeting-schedule.ts`, `meeting-schedule.spec.ts`, `internship-meetings.component.ts`,
  `meeting-plan-modal.component.ts`
- Create `modules/internships/questionnaires/questionnaire-validation.ts`, `questionnaire-validation.spec.ts`,
  `questionnaire-form.component.ts`, `questionnaire-answers.component.ts`
- Create `modules/internships/dossier/close-internship-dialog.component.ts`
- Create `modules/internships/form/pending-documents.ts`, `pending-documents.spec.ts`, `pending-documents-block.component.ts`
- Create `modules/admin/intern-question-sets-admin.component.ts`
- Create `modules/profiles/sections/profiles-interns-section.component.ts`
- Modify `modules/internships/internship.model.ts`, `internship.service.ts`, `internship-access.ts`, `internships.routes.ts`,
  `form/intern-new-page.component.ts`, `dossier/internship-card.component.ts`, `dossier/intern-dossier.component.ts`,
  `dossier/intern-dossier.component.html`, `modules/admin/internship-settings-admin.component.ts`,
  `modules/profiles/profile-list.component.ts`, `modules/profiles/profile-list.component.html`, `layout/hr-shell.component.ts`,
  `shared/permission-labels.const.ts`, `shared/guide/guide-pages.ts`, `shared/guide/help-content.ts`,
  `public/assets/i18n/fr.json`, `public/assets/i18n/en.json`

**shell (`C:\Temp\shell-stg`, racine `src/app/`)**
- Create `pages/self-service/intern-meetings.ts`, `pages/self-service/intern-meetings.spec.ts`,
  `pages/self-service/components/my-intern-meetings.component.ts`
- Modify `pages/self-service/my-interns.service.ts`, `pages/self-service/components/my-interns-drawer.component.ts`,
  `pages/self-service/self-service.component.ts`, `core/events/event.model.ts`, `core/events/event.service.ts`,
  `pages/home/home.ts`, `pages/home/calendar/calendar.types.ts`, `public/assets/i18n/{fr,en,ar}.json`

---

## Task 0 : daf360-sql — V157

**Files:** Create `C:\Temp\sql-stg\db-rh\migration\V157__internships_v1_1.sql`

- [ ] **Step 1 : Vérifier l'état local avant d'écrire** (relevé le 2026-12-18 ; relancer pour la trace)

```bash
S=C:/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad
bash "$S/q.sh" DAF360_HR "SELECT id, iso_code, timezone FROM pays WHERE id IN (179,53)"
bash "$S/q.sh" DAF360_HR "SELECT COUNT(*) n FROM pays WHERE ISNULL(deleted,0)=0 AND LEN(LTRIM(RTRIM(iso_code)))<>2"
bash "$S/q.sh" DAF360_HR "SELECT i.id, i.pays_id, i.matricule, s.id sid, s.reference FROM interns i JOIN internships s ON s.intern_id=i.id"
bash "$S/q.sh" DAF360_HR "SELECT * FROM intern_sequences"
bash "$S/q.sh" DAF360_HR "SELECT COL_LENGTH('dbo.interns','matricule') m, COL_LENGTH('dbo.internships','reference') r"
```
Expected : TN/EG ; 0 pays sans code à 2 lettres ; 2 dossiers `STG-2026-0001/0002` (stages `ST-2026-0001/0002`) ; séquences
`INTERN|2026|2`, `INTERNSHIP|2026|2` ; longueurs 40 / 40 (octets = nvarchar(20)). Si l'état diffère (dossiers supprimés ou
ajoutés entre-temps), V157 reste correcte : seuls les compteurs affichés à l'étape 3 changent.

- [ ] **Step 2 : Écrire V157 (complet)**

```sql
-- =============================================================================
-- V157__internships_v1_1.sql
-- Gestion des stages V1.1 (design daf360-rh-service docs/superpowers/specs/2026-12-18-internships-v1.1-design.md).
--   1. numérotation par pays : intern_sequences (kind, pays_id, year), matricule / référence en NVARCHAR(30),
--      renumérotation des identifiants au format V1 (STG-AAAA-NNNN -> STG-TN-AAAA-NNN) ;
--   2. réunions de suivi encadrant : internship_meeting_plans, internship_meetings ;
--   3. questionnaires : intern_question_sets, intern_questions, intern_question_answers ;
--   4. historique : nouveaux événements (CHECK remplacé) ;
--   5. permission RH_MANAGE_INTERN_MEETINGS (rôles qui ont RH_MANAGE_INTERNS) ;
--   6. notifications INTERN_MEETING_PLANNED / _POSTPONED / _FEEDBACK_REMINDER / _FEEDBACK_GIVEN
--      (règles + destinataires in-app ET e-mail) ;
--   7. déclencheurs d'audit (audit_trail, mécanisme V126) sur les nouvelles tables.
-- Complète V156 (jamais déployée hors local). Re-exécutable. Appliquer AVANT rh-service.
-- Les utilisateurs doivent se reconnecter (nouvelle permission dans le JWT).
-- =============================================================================
SET NOCOUNT ON;
SET ANSI_NULLS ON;
SET QUOTED_IDENTIFIER ON;   -- index filtrés (relances, questionnaire actif unique)

-- ── 1. Numérotation par pays ─────────────────────────────────────────────────
-- Les compteurs V1 (kind, year) numérotaient un autre format : la table est recréée, puis réamorcée
-- plus bas à partir des identifiants existants.
IF OBJECT_ID('dbo.intern_sequences') IS NOT NULL AND COL_LENGTH('dbo.intern_sequences', 'pays_id') IS NULL
    DROP TABLE dbo.intern_sequences;
IF OBJECT_ID('dbo.intern_sequences') IS NULL
BEGIN
    CREATE TABLE dbo.intern_sequences (
        kind        NVARCHAR(20) NOT NULL,
        pays_id     BIGINT       NOT NULL,
        [year]      INT          NOT NULL,
        last_value  INT          NOT NULL,
        CONSTRAINT PK_intern_sequences PRIMARY KEY (kind, pays_id, [year]),
        CONSTRAINT FK_InternSequences_Pays FOREIGN KEY (pays_id) REFERENCES dbo.pays(id),
        CONSTRAINT CK_InternSequences_Kind CHECK (kind IN ('INTERN','INTERNSHIP'))
    );
END
GO

-- Élargissement (nvarchar(20) = 40 octets) ; la contrainte unique est reposée autour de l'ALTER.
IF COL_LENGTH('dbo.interns', 'matricule') < 60
BEGIN
    IF OBJECT_ID('dbo.UQ_Interns_Matricule', 'UQ') IS NOT NULL ALTER TABLE dbo.interns DROP CONSTRAINT UQ_Interns_Matricule;
    ALTER TABLE dbo.interns ALTER COLUMN matricule NVARCHAR(30) NOT NULL;
END
IF OBJECT_ID('dbo.UQ_Interns_Matricule', 'UQ') IS NULL
    ALTER TABLE dbo.interns ADD CONSTRAINT UQ_Interns_Matricule UNIQUE (matricule);
IF COL_LENGTH('dbo.internships', 'reference') < 60
BEGIN
    IF OBJECT_ID('dbo.UQ_Internships_Reference', 'UQ') IS NOT NULL ALTER TABLE dbo.internships DROP CONSTRAINT UQ_Internships_Reference;
    ALTER TABLE dbo.internships ALTER COLUMN reference NVARCHAR(30) NOT NULL;
END
IF OBJECT_ID('dbo.UQ_Internships_Reference', 'UQ') IS NULL
    ALTER TABLE dbo.internships ADD CONSTRAINT UQ_Internships_Reference UNIQUE (reference);
GO

-- Renumérotation des identifiants au format V1 (seulement ceux-là ; un pays sans code à 2 lettres est laissé tel quel).
;WITH legacy AS (
    SELECT i.id, i.pays_id, UPPER(LTRIM(RTRIM(p.iso_code))) AS cc, CAST(SUBSTRING(i.matricule, 5, 4) AS INT) AS yr,
           ROW_NUMBER() OVER (PARTITION BY i.pays_id, SUBSTRING(i.matricule, 5, 4) ORDER BY i.matricule, i.id) AS n
    FROM dbo.interns i
    JOIN dbo.pays p ON p.id = i.pays_id
    WHERE i.matricule LIKE 'STG-[0-9][0-9][0-9][0-9]-%'
      AND UPPER(LTRIM(RTRIM(p.iso_code))) LIKE '[A-Z][A-Z]'
)
UPDATE i SET matricule = CONCAT('STG-', l.cc, '-', l.yr, '-', FORMAT(l.n + ISNULL(q.last_value, 0), '000'))
FROM dbo.interns i
JOIN legacy l ON l.id = i.id
LEFT JOIN dbo.intern_sequences q ON q.kind = 'INTERN' AND q.pays_id = l.pays_id AND q.[year] = l.yr;
PRINT CONCAT('Matricules renumérotés : ', @@ROWCOUNT);

;WITH legacy AS (
    SELECT s.id, i.pays_id, UPPER(LTRIM(RTRIM(p.iso_code))) AS cc, CAST(SUBSTRING(s.reference, 4, 4) AS INT) AS yr,
           ROW_NUMBER() OVER (PARTITION BY i.pays_id, SUBSTRING(s.reference, 4, 4) ORDER BY s.reference, s.id) AS n
    FROM dbo.internships s
    JOIN dbo.interns i ON i.id = s.intern_id
    JOIN dbo.pays p ON p.id = i.pays_id
    WHERE s.reference LIKE 'ST-[0-9][0-9][0-9][0-9]-%'
      AND UPPER(LTRIM(RTRIM(p.iso_code))) LIKE '[A-Z][A-Z]'
)
UPDATE s SET reference = CONCAT('ST-', l.cc, '-', l.yr, '-', FORMAT(l.n + ISNULL(q.last_value, 0), '000'))
FROM dbo.internships s
JOIN legacy l ON l.id = s.id
LEFT JOIN dbo.intern_sequences q ON q.kind = 'INTERNSHIP' AND q.pays_id = l.pays_id AND q.[year] = l.yr;
PRINT CONCAT('Références de stage renumérotées : ', @@ROWCOUNT);
GO

-- Réamorçage : chaque séquence (kind, pays, année) >= plus grand numéro au format pays déjà attribué.
-- PARSENAME lit 'STG.TN.2026.001' de droite à gauche : 1 = numéro, 2 = année.
;WITH nums AS (
    SELECT 'INTERN' AS kind, i.pays_id,
           CAST(PARSENAME(REPLACE(i.matricule, '-', '.'), 2) AS INT) AS yr,
           CAST(PARSENAME(REPLACE(i.matricule, '-', '.'), 1) AS INT) AS n
    FROM dbo.interns i WHERE i.matricule LIKE 'STG-[A-Z][A-Z]-[0-9][0-9][0-9][0-9]-[0-9]%'
    UNION ALL
    SELECT 'INTERNSHIP', i.pays_id,
           CAST(PARSENAME(REPLACE(s.reference, '-', '.'), 2) AS INT),
           CAST(PARSENAME(REPLACE(s.reference, '-', '.'), 1) AS INT)
    FROM dbo.internships s JOIN dbo.interns i ON i.id = s.intern_id
    WHERE s.reference LIKE 'ST-[A-Z][A-Z]-[0-9][0-9][0-9][0-9]-[0-9]%'
)
MERGE dbo.intern_sequences AS t
USING (SELECT kind, pays_id, yr, MAX(n) AS mx FROM nums GROUP BY kind, pays_id, yr) AS src
   ON t.kind = src.kind AND t.pays_id = src.pays_id AND t.[year] = src.yr
WHEN MATCHED AND t.last_value < src.mx THEN UPDATE SET last_value = src.mx
WHEN NOT MATCHED THEN INSERT (kind, pays_id, [year], last_value) VALUES (src.kind, src.pays_id, src.yr, src.mx);
PRINT CONCAT('Séquences réamorcées : ', @@ROWCOUNT);
GO

-- ── 2. Réunions de suivi ─────────────────────────────────────────────────────
IF OBJECT_ID('dbo.internship_meeting_plans') IS NULL
BEGIN
    CREATE TABLE dbo.internship_meeting_plans (
        id                BIGINT IDENTITY(1,1) NOT NULL,
        internship_id     BIGINT              NOT NULL,
        frequency         NVARCHAR(10)        NOT NULL,
        first_start_at    DATETIMEOFFSET(6)   NOT NULL,
        duration_minutes  INT                 NOT NULL,
        custom_starts     NVARCHAR(MAX)       NULL,
        until_date        DATE                NOT NULL,
        time_zone         NVARCHAR(64)        NOT NULL,
        meetings_created  INT                 NOT NULL,
        meetings_replaced INT                 NOT NULL CONSTRAINT DF_InternshipMeetingPlans_Replaced DEFAULT 0,
        created_by        BIGINT              NOT NULL,
        created_at        DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_InternshipMeetingPlans_Created DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT PK_internship_meeting_plans PRIMARY KEY (id),
        CONSTRAINT FK_InternshipMeetingPlans_Internship FOREIGN KEY (internship_id) REFERENCES dbo.internships(id),
        CONSTRAINT CK_InternshipMeetingPlans_Frequency CHECK (frequency IN ('WEEKLY','BIWEEKLY','MONTHLY','CUSTOM')),
        CONSTRAINT CK_InternshipMeetingPlans_Duration CHECK (duration_minutes BETWEEN 15 AND 480),
        CONSTRAINT CK_InternshipMeetingPlans_Custom CHECK (frequency <> 'CUSTOM' OR custom_starts IS NOT NULL)
    );
END
GO

IF OBJECT_ID('dbo.internship_meetings') IS NULL
BEGIN
    CREATE TABLE dbo.internship_meetings (
        id                     BIGINT IDENTITY(1,1) NOT NULL,
        internship_id          BIGINT              NOT NULL,
        plan_id                BIGINT              NULL,
        seq                    INT                 NOT NULL,
        start_at               DATETIMEOFFSET(6)   NOT NULL,
        end_at                 DATETIMEOFFSET(6)   NOT NULL,
        is_final               BIT                 NOT NULL CONSTRAINT DF_InternshipMeetings_Final DEFAULT 0,
        status                 NVARCHAR(12)        NOT NULL,
        organizer_user_id      BIGINT              NOT NULL,
        graph_event_id         NVARCHAR(255)       NULL,
        graph_organizer_email  NVARCHAR(255)       NULL,
        join_url               NVARCHAR(1000)      NULL,
        sync_status            NVARCHAR(10)        NOT NULL CONSTRAINT DF_InternshipMeetings_Sync DEFAULT 'PENDING',
        sync_error             NVARCHAR(500)       NULL,
        postponed_from         DATETIMEOFFSET(6)   NULL,
        postpone_reason        NVARCHAR(1000)      NULL,
        postponed_by           BIGINT              NULL,
        postponed_at           DATETIMEOFFSET(6)   NULL,
        cancelled_by           BIGINT              NULL,
        cancelled_at           DATETIMEOFFSET(6)   NULL,
        cancel_reason          NVARCHAR(1000)      NULL,
        feedback_text          NVARCHAR(4000)      NULL,
        feedback_by            BIGINT              NULL,
        feedback_at            DATETIMEOFFSET(6)   NULL,
        last_reminder_at       DATETIMEOFFSET(6)   NULL,
        reminder_count         INT                 NOT NULL CONSTRAINT DF_InternshipMeetings_Reminders DEFAULT 0,
        created_by             BIGINT              NOT NULL,
        created_at             DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_InternshipMeetings_Created DEFAULT SYSDATETIMEOFFSET(),
        updated_by             BIGINT              NULL,
        updated_at             DATETIMEOFFSET(6)   NULL,
        CONSTRAINT PK_internship_meetings PRIMARY KEY (id),
        CONSTRAINT UQ_InternshipMeetings_Seq UNIQUE (internship_id, seq),
        CONSTRAINT FK_InternshipMeetings_Internship FOREIGN KEY (internship_id) REFERENCES dbo.internships(id),
        CONSTRAINT FK_InternshipMeetings_Plan FOREIGN KEY (plan_id) REFERENCES dbo.internship_meeting_plans(id),
        CONSTRAINT FK_InternshipMeetings_Organizer FOREIGN KEY (organizer_user_id) REFERENCES dbo.Users(id),
        CONSTRAINT CK_InternshipMeetings_Period CHECK (end_at > start_at),
        CONSTRAINT CK_InternshipMeetings_Status CHECK (status IN ('PLANNED','POSTPONED','DONE','CANCELLED')),
        CONSTRAINT CK_InternshipMeetings_Sync CHECK (sync_status IN ('PENDING','OK','FAILED','DISABLED')),
        CONSTRAINT CK_InternshipMeetings_Postponed CHECK (status <> 'POSTPONED' OR postponed_from IS NOT NULL),
        CONSTRAINT CK_InternshipMeetings_Feedback CHECK (feedback_at IS NULL OR NULLIF(LTRIM(RTRIM(feedback_text)), '') IS NOT NULL)
    );
END
GO

-- ── 3. Questionnaires ────────────────────────────────────────────────────────
IF OBJECT_ID('dbo.intern_question_sets') IS NULL
BEGIN
    CREATE TABLE dbo.intern_question_sets (
        id             BIGINT IDENTITY(1,1) NOT NULL,
        audience       NVARCHAR(12)        NOT NULL,
        type_value_id  BIGINT              NULL,
        department_id  BIGINT              NULL,
        label          NVARCHAR(255)       NOT NULL,
        active         BIT                 NOT NULL CONSTRAINT DF_InternQuestionSets_Active DEFAULT 1,
        created_by     BIGINT              NOT NULL,
        created_at     DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_InternQuestionSets_Created DEFAULT SYSDATETIMEOFFSET(),
        updated_by     BIGINT              NULL,
        updated_at     DATETIMEOFFSET(6)   NULL,
        CONSTRAINT PK_intern_question_sets PRIMARY KEY (id),
        CONSTRAINT FK_InternQuestionSets_Type FOREIGN KEY (type_value_id) REFERENCES dbo.configurable_list_values(id),
        CONSTRAINT FK_InternQuestionSets_Department FOREIGN KEY (department_id) REFERENCES dbo.departments(id),
        CONSTRAINT CK_InternQuestionSets_Audience CHECK (audience IN ('SUPERVISOR','HR'))
    );
END
GO

IF OBJECT_ID('dbo.intern_questions') IS NULL
BEGIN
    CREATE TABLE dbo.intern_questions (
        id          BIGINT IDENTITY(1,1) NOT NULL,
        set_id      BIGINT          NOT NULL,
        sort_order  INT             NOT NULL,
        label       NVARCHAR(500)   NOT NULL,
        kind        NVARCHAR(12)    NOT NULL,
        choices     NVARCHAR(2000)  NULL,
        required    BIT             NOT NULL CONSTRAINT DF_InternQuestions_Required DEFAULT 1,
        CONSTRAINT PK_intern_questions PRIMARY KEY (id),
        CONSTRAINT FK_InternQuestions_Set FOREIGN KEY (set_id) REFERENCES dbo.intern_question_sets(id) ON DELETE CASCADE,
        CONSTRAINT CK_InternQuestions_Kind CHECK (kind IN ('TEXT','RATING_1_5','YES_NO','CHOICE')),
        CONSTRAINT CK_InternQuestions_Choices CHECK (kind <> 'CHOICE' OR choices IS NOT NULL)
    );
END
GO

IF OBJECT_ID('dbo.intern_question_answers') IS NULL
BEGIN
    CREATE TABLE dbo.intern_question_answers (
        id              BIGINT IDENTITY(1,1) NOT NULL,
        internship_id   BIGINT              NOT NULL,
        audience        NVARCHAR(12)        NOT NULL,
        meeting_id      BIGINT              NULL,
        question_id     BIGINT              NULL,
        question_label  NVARCHAR(500)       NOT NULL,
        kind            NVARCHAR(12)        NOT NULL,
        sort_order      INT                 NOT NULL,
        answer_text     NVARCHAR(2000)      NULL,
        answer_number   INT                 NULL,
        answered_by     BIGINT              NOT NULL,
        answered_at     DATETIMEOFFSET(6)   NOT NULL CONSTRAINT DF_InternQuestionAnswers_At DEFAULT SYSDATETIMEOFFSET(),
        CONSTRAINT PK_intern_question_answers PRIMARY KEY (id),
        CONSTRAINT FK_InternQuestionAnswers_Internship FOREIGN KEY (internship_id) REFERENCES dbo.internships(id),
        CONSTRAINT FK_InternQuestionAnswers_Meeting FOREIGN KEY (meeting_id) REFERENCES dbo.internship_meetings(id),
        -- Supprimer une question (ou son jeu) garde la réponse : libellé, type et ordre sont copiés.
        CONSTRAINT FK_InternQuestionAnswers_Question FOREIGN KEY (question_id) REFERENCES dbo.intern_questions(id) ON DELETE SET NULL,
        CONSTRAINT CK_InternQuestionAnswers_Audience CHECK (audience IN ('SUPERVISOR','HR')),
        CONSTRAINT CK_InternQuestionAnswers_Kind CHECK (kind IN ('TEXT','RATING_1_5','YES_NO','CHOICE'))
    );
END
GO

-- ── 3b. Index (gardés, valables sur tables déjà créées — même principe que V156) ──
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternshipMeetingPlans_Internship' AND object_id = OBJECT_ID('dbo.internship_meeting_plans'))
    CREATE INDEX IX_InternshipMeetingPlans_Internship ON dbo.internship_meeting_plans(internship_id);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternshipMeetings_Internship' AND object_id = OBJECT_ID('dbo.internship_meetings'))
    CREATE INDEX IX_InternshipMeetings_Internship ON dbo.internship_meetings(internship_id, start_at);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternshipMeetings_Organizer' AND object_id = OBJECT_ID('dbo.internship_meetings'))
    CREATE INDEX IX_InternshipMeetings_Organizer ON dbo.internship_meetings(organizer_user_id, start_at);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternshipMeetings_Plan' AND object_id = OBJECT_ID('dbo.internship_meetings'))
    CREATE INDEX IX_InternshipMeetings_Plan ON dbo.internship_meetings(plan_id);
-- Candidats aux relances (job toutes les 15 min) : index filtré (QUOTED_IDENTIFIER / ANSI_NULLS à ON, posés en tête).
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternshipMeetings_FeedbackDue' AND object_id = OBJECT_ID('dbo.internship_meetings'))
    CREATE INDEX IX_InternshipMeetings_FeedbackDue ON dbo.internship_meetings(end_at)
        WHERE feedback_at IS NULL AND status <> 'CANCELLED';
-- Un seul jeu ACTIF par (public, type, département) ; NULL compte comme une valeur dans un index unique.
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'UX_InternQuestionSets_Active' AND object_id = OBJECT_ID('dbo.intern_question_sets'))
    CREATE UNIQUE INDEX UX_InternQuestionSets_Active ON dbo.intern_question_sets(audience, type_value_id, department_id)
        WHERE active = 1;
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternQuestionSets_Department' AND object_id = OBJECT_ID('dbo.intern_question_sets'))
    CREATE INDEX IX_InternQuestionSets_Department ON dbo.intern_question_sets(department_id);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternQuestions_Set' AND object_id = OBJECT_ID('dbo.intern_questions'))
    CREATE INDEX IX_InternQuestions_Set ON dbo.intern_questions(set_id, sort_order);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternQuestionAnswers_Internship' AND object_id = OBJECT_ID('dbo.intern_question_answers'))
    CREATE INDEX IX_InternQuestionAnswers_Internship ON dbo.intern_question_answers(internship_id, audience);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternQuestionAnswers_Meeting' AND object_id = OBJECT_ID('dbo.intern_question_answers'))
    CREATE INDEX IX_InternQuestionAnswers_Meeting ON dbo.intern_question_answers(meeting_id);
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'IX_InternQuestionAnswers_Question' AND object_id = OBJECT_ID('dbo.intern_question_answers'))
    CREATE INDEX IX_InternQuestionAnswers_Question ON dbo.intern_question_answers(question_id);
GO

-- ── 4. Historique : nouveaux événements ─────────────────────────────────────
IF EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_InternshipHistory_Event' AND definition NOT LIKE '%HR_QUESTIONNAIRE%')
    ALTER TABLE dbo.internship_history DROP CONSTRAINT CK_InternshipHistory_Event;
IF NOT EXISTS (SELECT 1 FROM sys.check_constraints WHERE name = 'CK_InternshipHistory_Event')
    ALTER TABLE dbo.internship_history ADD CONSTRAINT CK_InternshipHistory_Event CHECK (event IN (
        'CREATED','INTERN_UPDATED','INTERNSHIP_CREATED','UPDATED','STATUS_MANUAL','STATUS_MANUAL_REMOVED',
        'CLOSED','REOPENED','END_DATE_SET','HR_APPRAISAL','SUPERVISOR_APPRAISAL','ARCHIVED','UNARCHIVED',
        'DOCUMENT_ADDED','DOCUMENT_DELETED',
        'MEETINGS_PLANNED','MEETING_ADDED','MEETING_CANCELLED','MEETING_POSTPONED','MEETING_FEEDBACK','HR_QUESTIONNAIRE'));
GO

-- ── 5. Permission ────────────────────────────────────────────────────────────
INSERT INTO dbo.RolePermissions (role_id, permission)
SELECT DISTINCT rp.role_id, 'RH_MANAGE_INTERN_MEETINGS'
FROM dbo.RolePermissions rp
WHERE rp.permission = 'RH_MANAGE_INTERNS'
  AND NOT EXISTS (SELECT 1 FROM dbo.RolePermissions x WHERE x.role_id = rp.role_id AND x.permission = 'RH_MANAGE_INTERN_MEETINGS');
PRINT CONCAT('RH_MANAGE_INTERN_MEETINGS accordée à ', @@ROWCOUNT, ' rôle(s)');
GO

-- ── 6. Notifications ─────────────────────────────────────────────────────────
-- Variables passées par rh-service (MeetingNotifier) : {internName} {reference} {meetingLabel} {meetingDate} {meetingTime}
-- {count} {joinUrl} {supervisorName} {organizerName} {oldDate} {newDate} {reason} {reminderNumber}
DECLARE @ev TABLE (code VARCHAR(100), label_fr NVARCHAR(200), label_en NVARCHAR(200), descr NVARCHAR(500), send_email BIT,
                   title NVARCHAR(500), body NVARCHAR(2000), subj NVARCHAR(500), html NVARCHAR(MAX));
INSERT INTO @ev VALUES
 ('INTERN_MEETING_PLANNED', N'Réunions de suivi de stage planifiées', N'Internship follow-up meetings planned',
  N'Quand le RH planifie (ou ajoute) des réunions de suivi : l''encadrant du stage est prévenu ; l''invitation Teams arrive dans son agenda.', 0,
  N'Réunions de suivi planifiées — {internName}',
  N'{count} réunion(s) de suivi planifiée(s) par {organizerName} pour {internName} ({reference}) ; prochaine le {meetingDate} à {meetingTime}. L''invitation Teams arrive dans votre agenda.',
  N'[CORE360 RH] Réunions de suivi de stage — {internName} ({reference})',
  N'<p>Bonjour {supervisorName},</p><p>{organizerName} a planifié {count} réunion(s) de suivi pour le stage de <strong>{internName}</strong> ({reference}).</p><p>Prochaine réunion : le {meetingDate} à {meetingTime}.</p><p>L''invitation Teams arrive dans votre agenda ; le détail est dans CORE360 (Libre-service › Mes stagiaires).</p>'),
 ('INTERN_MEETING_POSTPONED', N'Réunion de suivi de stage reportée', N'Internship follow-up meeting postponed',
  N'Quand l''encadrant reporte une réunion de suivi : le RH qui l''a planifiée est prévenu, avec le motif.', 1,
  N'Réunion de suivi reportée — {internName}',
  N'{supervisorName} a reporté la {meetingLabel} de {internName} ({reference}) du {oldDate} au {newDate}. Motif : {reason}',
  N'[CORE360 RH] Réunion de suivi reportée — {internName} ({reference})',
  N'<p>Bonjour {organizerName},</p><p>{supervisorName} a reporté la <strong>{meetingLabel}</strong> du stage de {internName} ({reference}).</p><table cellpadding="4" style="border-collapse:collapse"><tr><td><strong>Ancienne date</strong></td><td>{oldDate}</td></tr><tr><td><strong>Nouvelle date</strong></td><td>{newDate}</td></tr><tr><td><strong>Motif</strong></td><td>{reason}</td></tr></table><p>L''événement Teams a été mis à jour.</p>'),
 ('INTERN_MEETING_FEEDBACK_REMINDER', N'Retour de réunion de suivi attendu', N'Follow-up meeting feedback due',
  N'Relance de l''encadrant tant qu''il n''a pas donné son retour sur une réunion de suivi terminée : 1 h après la fin, puis chaque jour à partir de 9 h (heure du pays).', 1,
  N'Retour attendu — {meetingLabel} avec {internName}',
  N'La {meetingLabel} du {meetingDate} avec {internName} ({reference}) est terminée : merci de donner votre retour dans Libre-service › Mes stagiaires (relance n° {reminderNumber}).',
  N'[CORE360 RH] Retour attendu — {meetingLabel} avec {internName}',
  N'<p>Bonjour {supervisorName},</p><p>La <strong>{meetingLabel}</strong> du {meetingDate} à {meetingTime} avec {internName} ({reference}) est terminée.</p><p>Merci de donner votre retour dans CORE360 (Libre-service › Mes stagiaires). Vous serez relancé chaque jour jusqu''à votre retour.</p><p>Relance n° {reminderNumber}.</p>'),
 ('INTERN_MEETING_FEEDBACK_GIVEN', N'Retour encadrant reçu', N'Supervisor feedback received',
  N'Quand l''encadrant donne son retour sur une réunion de suivi : le RH qui l''a planifiée est prévenu.', 0,
  N'Retour encadrant reçu — {internName}',
  N'{supervisorName} a donné son retour sur la {meetingLabel} du {meetingDate} ({internName}, {reference}).',
  N'[CORE360 RH] Retour encadrant reçu — {internName} ({reference})',
  N'<p>Bonjour {organizerName},</p><p>{supervisorName} a donné son retour sur la <strong>{meetingLabel}</strong> du {meetingDate} (stage de {internName}, {reference}).</p><p>Le retour est visible dans le dossier stagiaire.</p>');

INSERT INTO dbo.notification_event_types
    (event_code, label_fr, label_en, description_fr, module, supports_email, is_system, is_active, default_entity_type)
SELECT e.code, e.label_fr, e.label_en, e.descr, 'RH', 1, 1, 1, 'INTERNSHIP'
FROM @ev e
WHERE NOT EXISTS (SELECT 1 FROM dbo.notification_event_types x WHERE x.event_code = e.code);
PRINT CONCAT('Types d''événement ajoutés : ', @@ROWCOUNT);

INSERT INTO dbo.notification_routing_rules
    (event_type_id, pays_id, send_inapp, send_email,
     inapp_title_template, inapp_body_template, email_subject_template, email_body_template, is_active)
SELECT et.id, NULL, 1, e.send_email, e.title, e.body, e.subj, e.html, 1
FROM @ev e
JOIN dbo.notification_event_types et ON et.event_code = e.code
WHERE NOT EXISTS (SELECT 1 FROM dbo.notification_routing_rules r WHERE r.event_type_id = et.id AND r.is_active = 1);
PRINT CONCAT('Règles de routage ajoutées : ', @@ROWCOUNT);

-- Destinataire = le SUJET de l'événement (rh-service le fixe : encadrant pour PLANNED / FEEDBACK_REMINDER,
-- RH organisateur pour POSTPONED / FEEDBACK_GIVEN).
INSERT INTO dbo.notification_routing_recipients (routing_rule_id, role_id, recipient_mode, permission_code, is_active, created_at)
SELECT r.id, NULL, 'SUBJECT', NULL, 1, SYSDATETIMEOFFSET()
FROM dbo.notification_routing_rules r
JOIN dbo.notification_event_types et ON et.id = r.event_type_id
JOIN @ev e ON e.code = et.event_code
WHERE r.is_active = 1
  AND NOT EXISTS (SELECT 1 FROM dbo.notification_routing_recipients x WHERE x.routing_rule_id = r.id AND x.recipient_mode = 'SUBJECT');
PRINT CONCAT('Destinataires in-app ajoutés : ', @@ROWCOUNT);
-- E-mail : table distincte (sans elle : « No TO recipients », e-mail jamais envoyé — leçon des missions).
INSERT INTO dbo.email_routing_recipients (routing_rule_id, role_id, recipient_field, recipient_mode, permission_code, is_active)
SELECT r.id, NULL, 'TO', 'SUBJECT', NULL, 1
FROM dbo.notification_routing_rules r
JOIN dbo.notification_event_types et ON et.id = r.event_type_id
JOIN @ev e ON e.code = et.event_code
WHERE r.is_active = 1
  AND NOT EXISTS (SELECT 1 FROM dbo.email_routing_recipients x
                  WHERE x.routing_rule_id = r.id AND x.recipient_mode = 'SUBJECT' AND x.recipient_field = 'TO');
PRINT CONCAT('Destinataires e-mail ajoutés : ', @@ROWCOUNT);
GO

-- ── 7. Déclencheurs d'audit (même corps que V126 / V156 ; clé « id » partout) ─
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
           (SELECT COALESCE(ins.[id], del.[id]) AS [id] FOR JSON PATH, WITHOUT_ARRAY_WRAPPER),
           CASE WHEN del.[id] IS NULL THEN ''I'' WHEN ins.[id] IS NULL THEN ''D'' ELSE ''U'' END,
           del.row_json, ins.row_json, @actor, @now
    FROM ins FULL OUTER JOIN del ON ins.[id] = del.[id];
END;';
DECLARE @t SYSNAME, @sql NVARCHAR(MAX);
DECLARE c CURSOR LOCAL FAST_FORWARD FOR
    SELECT t FROM (VALUES ('internship_meeting_plans'), ('internship_meetings'), ('intern_question_sets'),
                          ('intern_questions'), ('intern_question_answers')) v(t);
OPEN c;
FETCH NEXT FROM c INTO @t;
WHILE @@FETCH_STATUS = 0
BEGIN
    SET @sql = REPLACE(@template, N'{T}', @t);
    EXEC sys.sp_executesql @sql;
    FETCH NEXT FROM c INTO @t;
END
CLOSE c;
DEALLOCATE c;
PRINT 'Déclencheurs d''audit V1.1 posés';
GO
```

- [ ] **Step 3 : Appliquer en local, deux fois, et contrôler**

```bash
bash "$S/qfile.sh" DAF360_HR C:/Temp/sql-stg/db-rh/migration/V157__internships_v1_1.sql
bash "$S/qfile.sh" DAF360_HR C:/Temp/sql-stg/db-rh/migration/V157__internships_v1_1.sql
bash "$S/q.sh" DAF360_HR "SELECT i.id, i.matricule, s.reference FROM interns i JOIN internships s ON s.intern_id=i.id ORDER BY i.id"
bash "$S/q.sh" DAF360_HR "SELECT * FROM intern_sequences ORDER BY kind, pays_id, [year]"
bash "$S/q.sh" DAF360_HR "SELECT COL_LENGTH('dbo.interns','matricule') m, COL_LENGTH('dbo.internships','reference') r"
bash "$S/q.sh" DAF360_HR "SELECT r.frenchName FROM RolePermissions rp JOIN Roles r ON r.id=rp.role_id WHERE rp.permission='RH_MANAGE_INTERN_MEETINGS'"
bash "$S/q.sh" DAF360_HR "SELECT et.event_code, r.send_inapp, r.send_email, (SELECT COUNT(*) FROM notification_routing_recipients x WHERE x.routing_rule_id=r.id) inapp, (SELECT COUNT(*) FROM email_routing_recipients x WHERE x.routing_rule_id=r.id) mail FROM notification_event_types et JOIN notification_routing_rules r ON r.event_type_id=et.id WHERE et.event_code LIKE 'INTERN_MEETING%'"
bash "$S/q.sh" DAF360_HR "SELECT name FROM sys.triggers WHERE name IN ('trg_audit_internship_meeting_plans','trg_audit_internship_meetings','trg_audit_intern_question_sets','trg_audit_intern_questions','trg_audit_intern_question_answers')"
bash "$S/q.sh" DAF360_HR "SELECT name FROM sys.indexes WHERE name IN ('UX_InternQuestionSets_Active','IX_InternshipMeetings_FeedbackDue','UQ_Interns_Matricule','UQ_Internships_Reference')"
```
Expected 1ʳᵉ exécution : « Matricules renumérotés : 2 », « Références de stage renumérotées : 2 », « Séquences réamorcées : 2 »,
« RH_MANAGE_INTERN_MEETINGS accordée à 5 rôle(s) », 4 types, 4 règles, 4 + 4 destinataires. 2ᵉ exécution : sans erreur, tous les
compteurs à 0. Données : 7 → `STG-TN-2026-001` / `ST-TN-2026-001`, 8 → `STG-TN-2026-002` / `ST-TN-2026-002` ; séquences
`INTERN|179|2026|2` et `INTERNSHIP|179|2026|2` ; longueurs 60 / 60 ; 5 rôles (Administrateur, Chargé RH, DRH, Ressources
Humaines, Super Admin) ; PLANNED `1|0|1|1`, POSTPONED `1|1|1|1`, FEEDBACK_REMINDER `1|1|1|1`, FEEDBACK_GIVEN `1|0|1|1` ;
5 déclencheurs ; 4 index.

- [ ] **Step 4 : Commit**

```bash
cd /c/Temp/sql-stg
git add db-rh/migration/V157__internships_v1_1.sql
git commit -m "feat(hr): V157 stages V1.1 - numerotation par pays, reunions de suivi, questionnaires, permission, notifications

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 1 : numérotation par pays (séquences, entités, création) — TDD

**Files:** Modify `internship/InternSequenceService.java`, `domain/Intern.java`, `domain/Internship.java`, `exception/ErrorCode.java`,
`service/InternshipService.java` ; Tests `InternSequenceServiceTest`, `InternshipServiceTest`.

- [ ] **Step 1 : Tests des séquences** — remplacer `InternSequenceServiceTest` :

```java
package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class InternSequenceServiceTest {
    static final long TN = 179L;
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    InternSequenceService seq = new InternSequenceService(jdbc);

    void code(long paysId, String iso) {
        when(jdbc.queryForList(InternSequenceService.CODE_SQL, String.class, paysId)).thenReturn(iso == null ? List.of() : List.of(iso));
    }
    void value(String kind, long paysId, int year, Integer v) {
        when(jdbc.queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class),
                eq(kind), eq(paysId), eq(year), eq(kind), eq(paysId), eq(year), eq(kind), eq(paysId), eq(year))).thenReturn(v);
    }

    @Test void intern_carriesCountryCodeYearAndThreeDigits() {
        code(TN, "TN"); value("INTERN", TN, 2026, 1);
        assertThat(seq.next(InternSequenceService.Kind.INTERN, TN, 2026)).isEqualTo("STG-TN-2026-001");
    }
    @Test void internship_usesStPrefix() {
        code(TN, "TN"); value("INTERNSHIP", TN, 2027, 12);
        assertThat(seq.next(InternSequenceService.Kind.INTERNSHIP, TN, 2027)).isEqualTo("ST-TN-2027-012");
    }
    @Test void beyond999_isNotTruncated() {
        assertThat(InternSequenceService.format(InternSequenceService.Kind.INTERN, "EG", 2026, 1234)).isEqualTo("STG-EG-2026-1234");
    }
    @Test void countryWithoutTwoLetterCode_isRefusedBeforeConsumingANumber() {
        code(TN, null);
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_PAYS_CODE_MISSING);
        code(TN, "TUN");
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_PAYS_CODE_MISSING);
        verify(jdbc, never()).queryForObject(eq(InternSequenceService.NEXT_SQL), eq(Integer.class), any(Object[].class));
    }
    @Test void noValue_isAnInternalError() {
        code(TN, "TN");
        assertThatThrownBy(() -> seq.next(InternSequenceService.Kind.INTERN, TN, 2026))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
    @Test void sql_isKeyedByCountryAndLocksTheRow() {
        assertThat(InternSequenceService.NEXT_SQL).contains("WITH (UPDLOCK, HOLDLOCK)").contains("pays_id = ?")
                .contains("OUTPUT inserted.last_value");
        assertThat(InternSequenceService.CODE_SQL).contains("iso_code");
    }
}
```

- [ ] **Step 2 : Run** `./mvnw -q test -Dtest=InternSequenceServiceTest` → FAIL (signature absente).

- [ ] **Step 3 : Implémentation** — `InternSequenceService` :

```java
/**
 * Matricule stagiaire STG-{CC}-AAAA-NNN et identifiant de stage ST-{CC}-AAAA-NNN (design V1.1 §1) : séquences par
 * (type, pays, année) dans dbo.intern_sequences ; CC = code ISO à 2 lettres du pays de rattachement (pays.iso_code).
 * La ligne est verrouillée (UPDLOCK, HOLDLOCK) jusqu'au commit de la transaction appelante : deux créations simultanées
 * n'obtiennent jamais le même numéro. Le code pays est contrôlé AVANT de prendre un numéro. Au-delà de 999 le numéro
 * s'allonge (jamais tronqué). L'année est celle du jour dans le fuseau du pays.
 */
@Component
@RequiredArgsConstructor
public class InternSequenceService {

    public enum Kind {
        INTERN("STG"), INTERNSHIP("ST");
        final String prefix;
        Kind(String prefix) { this.prefix = prefix; }
    }

    static final String CODE_SQL = "SELECT UPPER(LTRIM(RTRIM(iso_code))) FROM dbo.pays WHERE id = ?";

    static final String NEXT_SQL = """
            SET NOCOUNT ON;
            IF NOT EXISTS (SELECT 1 FROM dbo.intern_sequences WITH (UPDLOCK, HOLDLOCK) WHERE kind = ? AND pays_id = ? AND [year] = ?)
                INSERT INTO dbo.intern_sequences (kind, pays_id, [year], last_value) VALUES (?, ?, ?, 0);
            UPDATE dbo.intern_sequences SET last_value = last_value + 1
            OUTPUT inserted.last_value
            WHERE kind = ? AND pays_id = ? AND [year] = ?;
            """;

    private static final java.util.regex.Pattern ISO2 = java.util.regex.Pattern.compile("[A-Z]{2}");

    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(Kind kind, Long paysId, int year) {
        String cc = countryCode(paysId);
        Integer value = jdbc.queryForObject(NEXT_SQL, Integer.class,
                kind.name(), paysId, year, kind.name(), paysId, year, kind.name(), paysId, year);
        if (value == null) throw new AppException(ErrorCode.INTERNAL_ERROR, "Séquence " + kind + " indisponible");
        return format(kind, cc, year, value);
    }

    String countryCode(Long paysId) {
        List<String> codes = paysId == null ? List.of() : jdbc.queryForList(CODE_SQL, String.class, paysId);
        String cc = codes.isEmpty() ? null : codes.get(0);
        if (cc == null || !ISO2.matcher(cc).matches()) {
            throw new AppException(ErrorCode.INTERN_PAYS_CODE_MISSING,
                    "Le pays de rattachement n'a pas de code ISO à 2 lettres (Administration › Pays) : numérotation impossible");
        }
        return cc;
    }

    static String format(Kind kind, String cc, int year, int value) {
        return String.format(java.util.Locale.ROOT, "%s-%s-%d-%03d", kind.prefix, cc, year, value);
    }
}
```
(import `java.util.List`.)

- [ ] **Step 4 : `ErrorCode`** — après `INTERNSHIP_CURRENCY_MISSING` (tous les codes des Tasks 1 à 6, ajoutés d'un coup) :

```java
    INTERN_PAYS_CODE_MISSING        (HttpStatus.UNPROCESSABLE_CONTENT,    "Code pays manquant : numérotation impossible"),
    INTERN_MEETING_NOT_FOUND        (HttpStatus.NOT_FOUND,                "Réunion de suivi introuvable"),
    INTERN_MEETING_INVALID          (HttpStatus.BAD_REQUEST,              "Réunion de suivi invalide"),
    INTERN_QUESTION_SET_NOT_FOUND   (HttpStatus.NOT_FOUND,                "Questionnaire introuvable"),
    INTERN_QUESTION_SET_INVALID     (HttpStatus.BAD_REQUEST,              "Questionnaire invalide"),
    INTERN_QUESTION_SET_CONFLICT    (HttpStatus.CONFLICT,                 "Un questionnaire actif existe déjà pour ce public, ce type et ce département"),
    INTERN_QUESTIONNAIRE_INCOMPLETE (HttpStatus.BAD_REQUEST,              "Questionnaire incomplet"),
```
États refusés (réunion commencée, retour déjà donné, stage annulé…) : `INTERNSHIP_INVALID_TRANSITION` (422) ou
`INTERN_ARCHIVED` (409) existants ; « retour déjà donné » : `INTERN_ARCHIVED` n'a pas de sens → 422
`INTERNSHIP_INVALID_TRANSITION` avec le message « Retour déjà donné pour cette réunion ».

- [ ] **Step 5 : Entités** — `Intern.matricule` et `Internship.reference` : `length = 30, columnDefinition = "nvarchar(30)"` ; Javadoc
  « STG-{CC}-AAAA-NNN » / « ST-{CC}-AAAA-NNN ».

- [ ] **Step 6 : `InternshipService`** — `create` : `intern.setMatricule(sequences.next(InternSequenceService.Kind.INTERN, paysId, year));`
  et `s.setReference(sequences.next(InternSequenceService.Kind.INTERNSHIP, paysId, year));` ; `addInternship` :
  `sequences.next(InternSequenceService.Kind.INTERNSHIP, intern.getPaysId(), clock.today(intern.getPaysId()).getYear())`.
  `InternshipServiceTest` : les stubs deviennent
  `when(sequences.next(InternSequenceService.Kind.INTERN, TN, 2026)).thenReturn("STG-TN-2026-001");`,
  `when(sequences.next(InternSequenceService.Kind.INTERNSHIP, TN, 2026)).thenReturn("ST-TN-2026-001", "ST-TN-2026-002");`
  (idem vers la ligne 195), `verify(sequences, never()).next(any(), any(), anyInt())`, et les assertions sur les identifiants
  suivent le nouveau format. Nouveau test `create_countryWithoutCode_createsNothing` : `sequences.next(INTERN, TN, 2026)` lève
  `INTERN_PAYS_CODE_MISSING` → l'exception remonte et `internRepo.save` n'est jamais appelé (le matricule est pris avant le
  `save`, ordre déjà en place dans `create`).

- [ ] **Step 7 : Run** `./mvnw -q test -Dtest='InternSequenceServiceTest,InternshipServiceTest'` → PASS.

- [ ] **Step 8 : Commit**

```bash
cd /c/Temp/rh-stg
git add src/main/java/com/daf360/rh/internship/InternSequenceService.java src/main/java/com/daf360/rh/domain/Intern.java \
  src/main/java/com/daf360/rh/domain/Internship.java src/main/java/com/daf360/rh/exception/ErrorCode.java \
  src/main/java/com/daf360/rh/service/InternshipService.java \
  src/test/java/com/daf360/rh/internship/InternSequenceServiceTest.java src/test/java/com/daf360/rh/internship/InternshipServiceTest.java
git commit -m "feat(internships): numerotation par pays STG-CC-AAAA-NNN / ST-CC-AAAA-NNN (V157)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---


## Task 2 : réunions — enums, entités, repositories, horloge, génération des dates et règles — TDD

**Files:** Create `domain/enums/{MeetingStatus,MeetingFrequency,MeetingSyncStatus}.java`, `domain/InternshipMeeting.java`,
`domain/InternshipMeetingPlan.java`, `repository/InternshipMeetingRepository.java`, `repository/InternshipMeetingPlanRepository.java`,
`internship/MeetingSchedule.java`, `internship/MeetingRules.java` ; Modify `domain/enums/InternshipEvent.java`,
`internship/InternshipClock.java` ; Tests `MeetingScheduleTest`, `MeetingRulesTest`, `InternshipClockTest`.

- [ ] **Step 1 : Enums**

```java
package com.daf360.rh.domain.enums;

/**
 * Statut d'une réunion de suivi (V157). DONE est posé par le job dès que la fin est passée (ou par le retour) ;
 * MeetingRules.effectiveStatus donne la même lecture entre deux passages du job.
 */
public enum MeetingStatus { PLANNED, POSTPONED, DONE, CANCELLED }
```
```java
package com.daf360.rh.domain.enums;

/** Fréquence d'une planification (V157) : hebdomadaire, toutes les deux semaines, mensuelle, dates libres. */
public enum MeetingFrequency { WEEKLY, BIWEEKLY, MONTHLY, CUSTOM }
```
```java
package com.daf360.rh.domain.enums;

/**
 * État de la synchronisation Teams/Outlook d'une réunion (V157). PENDING : enregistrée, pas encore poussée (le push a lieu
 * juste après le commit) ; DISABLED : Graph non configuré (local) — pas une erreur.
 */
public enum MeetingSyncStatus { PENDING, OK, FAILED, DISABLED }
```
`InternshipEvent` : ajouter à la fin `MEETINGS_PLANNED, MEETING_ADDED, MEETING_CANCELLED, MEETING_POSTPONED, MEETING_FEEDBACK,
HR_QUESTIONNAIRE` (même liste que le CHECK de V157 ; Javadoc « Même liste que CK_InternshipHistory_Event (V157) »).

- [ ] **Step 2 : `domain/InternshipMeeting.java`**

```java
package com.daf360.rh.domain;

import com.daf360.rh.domain.enums.MeetingStatus;
import com.daf360.rh.domain.enums.MeetingSyncStatus;
import jakarta.persistence.*;
import lombok.*;

import java.time.Duration;
import java.time.OffsetDateTime;

/**
 * [dbo].[internship_meetings] (V157) — une réunion de suivi encadrant d'un stage = un événement Teams distinct (pas de
 * récurrence Graph, pour pouvoir reporter une occurrence). Figée une fois planifiée : le RH ajoute, annule (pas encore
 * commencée) ou replanifie les futures ; l'encadrant reporte (borne : avant la suivante) et donne son retour.
 */
@Entity
@Table(name = "internship_meetings")
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class InternshipMeeting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "internship_id", nullable = false)
    private Long internshipId;

    /** Planification d'origine ; null pour un ajout ponctuel. */
    @Column(name = "plan_id")
    private Long planId;

    /** 1..n dans le stage, jamais réutilisé (une réunion annulée garde son numéro). */
    @Column(name = "seq", nullable = false)
    private Integer seq;

    @Column(name = "start_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime startAt;

    @Column(name = "end_at", nullable = false, columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime endAt;

    /** Réunion de clôture = la dernière réunion non annulée (MeetingRules.finalId). */
    @Builder.Default
    @Column(name = "is_final", nullable = false)
    private Boolean isFinal = false;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 12, columnDefinition = "nvarchar(12)")
    private MeetingStatus status;

    /** Le RH qui a planifié : propriétaire de l'événement Teams. */
    @Column(name = "organizer_user_id", nullable = false)
    private Long organizerUserId;

    @Column(name = "graph_event_id", length = 255, columnDefinition = "nvarchar(255)")
    private String graphEventId;

    @Column(name = "graph_organizer_email", length = 255, columnDefinition = "nvarchar(255)")
    private String graphOrganizerEmail;

    @Column(name = "join_url", length = 1000, columnDefinition = "nvarchar(1000)")
    private String joinUrl;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    @Column(name = "sync_status", nullable = false, length = 10, columnDefinition = "nvarchar(10)")
    private MeetingSyncStatus syncStatus = MeetingSyncStatus.PENDING;

    @Column(name = "sync_error", length = 500, columnDefinition = "nvarchar(500)")
    private String syncError;

    @Column(name = "postponed_from", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime postponedFrom;

    @Column(name = "postpone_reason", length = 1000, columnDefinition = "nvarchar(1000)")
    private String postponeReason;

    @Column(name = "postponed_by")
    private Long postponedBy;

    @Column(name = "postponed_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime postponedAt;

    @Column(name = "cancelled_by")
    private Long cancelledBy;

    @Column(name = "cancelled_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime cancelledAt;

    @Column(name = "cancel_reason", length = 1000, columnDefinition = "nvarchar(1000)")
    private String cancelReason;

    @Column(name = "feedback_text", length = 4000, columnDefinition = "nvarchar(4000)")
    private String feedbackText;

    @Column(name = "feedback_by")
    private Long feedbackBy;

    @Column(name = "feedback_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime feedbackAt;

    @Column(name = "last_reminder_at", columnDefinition = "DATETIMEOFFSET(6)")
    private OffsetDateTime lastReminderAt;

    @Builder.Default
    @Column(name = "reminder_count", nullable = false)
    private Integer reminderCount = 0;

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

    public long durationMinutes() { return Duration.between(startAt, endAt).toMinutes(); }
}
```

- [ ] **Step 3 : `domain/InternshipMeetingPlan.java`** — même style ; table `internship_meeting_plans` : `id`, `internshipId`,
  `frequency` (`@Enumerated(EnumType.STRING)`, `MeetingFrequency`, nvarchar(10)), `firstStartAt` (`OffsetDateTime`,
  DATETIMEOFFSET(6)), `durationMinutes` (`Integer`), `customStarts` (`String`, `columnDefinition = "nvarchar(max)"`, JSON des
  instants ISO), `untilDate` (`LocalDate`), `timeZone` (nvarchar(64)), `meetingsCreated` (`Integer`), `meetingsReplaced`
  (`Integer`, `@Builder.Default 0`), `createdBy`, `createdAt` (`@PrePersist`).

- [ ] **Step 4 : Repositories**

```java
package com.daf360.rh.repository;

import com.daf360.rh.domain.InternshipMeeting;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

public interface InternshipMeetingRepository extends JpaRepository<InternshipMeeting, Long> {

    /** Réunions d'un stage dans l'ordre chronologique (annulées comprises). */
    List<InternshipMeeting> findByInternshipIdOrderByStartAtAscIdAsc(Long internshipId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM InternshipMeeting m WHERE m.id = :id")
    Optional<InternshipMeeting> findByIdForUpdate(@Param("id") Long id);

    /** Le stage d'une réunion, sans la charger (ordre de verrouillage : stagiaire, stage, réunion). */
    @Query("SELECT m.internshipId FROM InternshipMeeting m WHERE m.id = :id")
    Optional<Long> findInternshipIdById(@Param("id") Long id);

    @Query("SELECT COALESCE(MAX(m.seq), 0) FROM InternshipMeeting m WHERE m.internshipId = :internshipId")
    int maxSeq(@Param("internshipId") Long internshipId);

    /** Job : la fin est passée → DONE (le retour, lui, pose DONE immédiatement). */
    @Modifying
    @Query(value = "UPDATE dbo.internship_meetings SET status = 'DONE', updated_at = :now "
            + "WHERE status IN ('PLANNED','POSTPONED') AND end_at <= :now", nativeQuery = true)
    int markDone(@Param("now") OffsetDateTime now);

    /**
     * Candidats aux relances : terminées avant {@code cutoff} (= maintenant − 1 h), sans retour, non annulées, stage non
     * annulé, dossier non archivé. Le « une par jour à partir de 9 h » est décidé en Java (MeetingRules.reminderDue).
     */
    @Query(value = """
            SELECT m.id FROM dbo.internship_meetings m
            JOIN dbo.internships s ON s.id = m.internship_id
            JOIN dbo.interns i ON i.id = s.intern_id
            WHERE m.feedback_at IS NULL AND m.status <> 'CANCELLED' AND m.end_at <= :cutoff
              AND i.archived = 0 AND (s.manual_status IS NULL OR s.manual_status <> 'CANCELLED')
            ORDER BY m.end_at, m.id
            """, nativeQuery = true)
    List<Long> reminderCandidates(@Param("cutoff") OffsetDateTime cutoff);
}
```
```java
public interface InternshipMeetingPlanRepository extends JpaRepository<InternshipMeetingPlan, Long> {}
```

- [ ] **Step 5 : Horloge** — `InternshipClock` gagne (tests : même `setClock`) :

```java
    /** Fuseau du pays (UTC si aucun) : la récurrence des réunions se calcule en heure murale du pays. */
    public ZoneId zone(Long paysId) {
        ZoneId zone = paysId == null ? null : timezones.zoneFor(paysId);
        return zone != null ? zone : ZoneOffset.UTC;
    }

    /** Maintenant (instant), sur l'horloge injectable. */
    public OffsetDateTime now() { return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC); }
```
et `today(paysId)` devient `LocalDate.now(clock.withZone(zone(paysId)))`. `InternshipClockTest` : `zone(179L)` = `Africa/Tunis`,
`zone(999L)` = `UTC`, `now()` = `2026-12-31T22:30Z`.

- [ ] **Step 6 : Tests de la génération** (`src/test/java/com/daf360/rh/internship/MeetingScheduleTest.java`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static com.daf360.rh.domain.enums.MeetingFrequency.*;
import static org.assertj.core.api.Assertions.*;

class MeetingScheduleTest {
    static final ZoneId TUNIS = ZoneId.of("Africa/Tunis"), PARIS = ZoneId.of("Europe/Paris");
    static ZonedDateTime at(ZoneId z, int y, int m, int d, int h) { return ZonedDateTime.of(y, m, d, h, 0, 0, 0, z); }
    static List<LocalDate> days(List<ZonedDateTime> l) { return l.stream().map(ZonedDateTime::toLocalDate).toList(); }

    @Test void weekly_everySevenDaysUntilTheEndDayIncluded() {
        var r = MeetingSchedule.generate(WEEKLY, at(TUNIS, 2027, 1, 4, 10), LocalDate.of(2027, 2, 1), List.of());
        assertThat(days(r)).containsExactly(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 11), LocalDate.of(2027, 1, 18),
                LocalDate.of(2027, 1, 25), LocalDate.of(2027, 2, 1));
        assertThat(r).allMatch(z -> z.getHour() == 10);
    }
    @Test void biweekly_everyFourteenDays() {
        var r = MeetingSchedule.generate(BIWEEKLY, at(TUNIS, 2027, 1, 4, 10), LocalDate.of(2027, 2, 1), List.of());
        assertThat(days(r)).containsExactly(LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 18), LocalDate.of(2027, 2, 1));
    }
    @Test void monthly_sameDayOrLastDayOfTheMonth_alwaysFromTheFirstDate() {
        var r = MeetingSchedule.generate(MONTHLY, at(TUNIS, 2027, 1, 31, 14), LocalDate.of(2027, 5, 31), List.of());
        assertThat(days(r)).containsExactly(LocalDate.of(2027, 1, 31), LocalDate.of(2027, 2, 28), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 30), LocalDate.of(2027, 5, 31));
    }
    @Test void weekly_keepsTheWallClockHourAcrossDaylightSaving() {
        var r = MeetingSchedule.generate(WEEKLY, at(PARIS, 2027, 3, 22, 10), LocalDate.of(2027, 3, 29), List.of());
        assertThat(r).hasSize(2);
        assertThat(r.get(1).getHour()).isEqualTo(10);
        assertThat(r.get(0).getOffset()).isEqualTo(ZoneOffset.ofHours(1));
        assertThat(r.get(1).getOffset()).isEqualTo(ZoneOffset.ofHours(2));
    }
    @Test void custom_isSortedAndDeduplicatedByInstant() {
        var a = at(TUNIS, 2027, 2, 10, 9); var b = at(TUNIS, 2027, 1, 20, 15);
        var r = MeetingSchedule.generate(CUSTOM, null, LocalDate.of(2027, 6, 30), List.of(a, b, a));
        assertThat(r).containsExactly(b, a);
    }
    @Test void firstAfterTheEnd_givesNothing() {
        assertThat(MeetingSchedule.generate(WEEKLY, at(TUNIS, 2027, 7, 1, 10), LocalDate.of(2027, 6, 30), List.of())).isEmpty();
    }
    @Test void moreThanSixtyMeetings_isRefused() {
        assertThatThrownBy(() -> MeetingSchedule.generate(WEEKLY, at(TUNIS, 2027, 1, 4, 10), LocalDate.of(2028, 12, 31), List.of()))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_MEETING_INVALID);
    }
}
```

- [ ] **Step 7 : Run** `./mvnw -q test -Dtest=MeetingScheduleTest` → FAIL (classe absente).

- [ ] **Step 8 : Implémentation** (`internship/MeetingSchedule.java`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.domain.enums.MeetingFrequency;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * Dates des réunions d'une planification (design V1.1 §3) — calcul pur, en heure murale du pays du stagiaire :
 * WEEKLY +7 j, BIWEEKLY +14 j, MONTHLY même jour du mois que la 1ʳᵉ (dernier jour si absent ; toujours calculé
 * depuis la 1ʳᵉ date : 31/01 → 28/02 → 31/03), CUSTOM = les instants donnés, triés, sans doublon. S'arrête au jour
 * {@code until} inclus (fin effective du stage). Au plus {@value #MAX_MEETINGS} réunions.
 */
public final class MeetingSchedule {

    public static final int MAX_MEETINGS = 60;

    private MeetingSchedule() {}

    public static List<ZonedDateTime> generate(MeetingFrequency frequency, ZonedDateTime first, LocalDate until,
                                               List<ZonedDateTime> custom) {
        List<ZonedDateTime> out = new ArrayList<>();
        switch (frequency) {
            case WEEKLY, BIWEEKLY -> {
                int weeks = frequency == MeetingFrequency.WEEKLY ? 1 : 2;
                for (int k = 0; ; k++) {
                    ZonedDateTime z = first.plusWeeks((long) k * weeks);
                    if (z.toLocalDate().isAfter(until)) break;
                    out.add(z);
                    tooMany(out);
                }
            }
            case MONTHLY -> {
                for (int k = 0; ; k++) {
                    ZonedDateTime z = first.plusMonths(k);
                    if (z.toLocalDate().isAfter(until)) break;
                    out.add(z);
                    tooMany(out);
                }
            }
            case CUSTOM -> {
                TreeMap<java.time.Instant, ZonedDateTime> byInstant = new TreeMap<>();
                for (ZonedDateTime z : custom == null ? List.<ZonedDateTime>of() : custom) {
                    if (z != null) byInstant.putIfAbsent(z.toInstant(), z);
                }
                out.addAll(byInstant.values());
                tooMany(out);
            }
        }
        return out;
    }

    private static void tooMany(List<ZonedDateTime> out) {
        if (out.size() > MAX_MEETINGS) {
            throw new AppException(ErrorCode.INTERN_MEETING_INVALID,
                    "Plus de " + MAX_MEETINGS + " réunions : choisissez une fréquence plus espacée");
        }
    }
}
```

- [ ] **Step 9 : Tests des règles** (`MeetingRulesTest`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.domain.enums.MeetingStatus;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MeetingRulesTest {
    static final ZoneId TUNIS = ZoneId.of("Africa/Tunis");
    static OffsetDateTime utc(String s) { return OffsetDateTime.parse(s); }
    static InternshipMeeting m(long id, String start, MeetingStatus st) {
        OffsetDateTime s = utc(start);
        return InternshipMeeting.builder().id(id).startAt(s).endAt(s.plusHours(1)).status(st).reminderCount(0).build();
    }
    static Instant i(String s) { return Instant.parse(s); }

    // ── statut effectif
    @Test void plannedWhoseEndIsPast_readsDone() {
        var x = m(1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.effectiveStatus(x, i("2027-01-04T10:00:00Z"))).isEqualTo(MeetingStatus.DONE);
        assertThat(MeetingRules.effectiveStatus(x, i("2027-01-04T09:59:00Z"))).isEqualTo(MeetingStatus.PLANNED);
        x.setStatus(MeetingStatus.CANCELLED);
        assertThat(MeetingRules.effectiveStatus(x, i("2027-02-01T00:00:00Z"))).isEqualTo(MeetingStatus.CANCELLED);
    }

    // ── borne de report
    @Test void postponeLimit_isTheNextNonCancelledMeetingStart() {
        var a = m(1, "2027-01-04T09:00:00Z", MeetingStatus.PLANNED);
        var b = m(2, "2027-01-11T09:00:00Z", MeetingStatus.CANCELLED);
        var c = m(3, "2027-01-18T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.postponeLimit(a, List.of(a, b, c), LocalDate.of(2027, 3, 31), TUNIS)).isEqualTo(c.getStartAt());
    }
    @Test void postponeLimit_ofTheLastMeeting_isTheDayAfterTheInternshipEndAtMidnightCountryTime() {
        var a = m(1, "2027-03-29T09:00:00Z", MeetingStatus.PLANNED);
        assertThat(MeetingRules.postponeLimit(a, List.of(a), LocalDate.of(2027, 3, 31), TUNIS).toInstant())
                .isEqualTo(i("2027-03-31T23:00:00Z"));   // 01/04 00:00 à Tunis (UTC+1)
    }

    // ── réunion de clôture
    @Test void finalId_isTheLastNonCancelledMeeting() {
        var a = m(1, "2027-01-04T09:00:00Z", MeetingStatus.DONE);
        var b = m(2, "2027-01-11T09:00:00Z", MeetingStatus.PLANNED);
        var c = m(3, "2027-01-18T09:00:00Z", MeetingStatus.CANCELLED);
        assertThat(MeetingRules.finalId(List.of(a, b, c))).isEqualTo(2L);
        assertThat(MeetingRules.finalId(List.of(c))).isNull();
    }

    // ── relances
    @Test void firstReminder_oneHourAfterTheEnd() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);   // fin 10:00Z
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T10:59:00Z"), TUNIS)).isFalse();
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T11:00:00Z"), TUNIS)).isTrue();
    }
    @Test void nextReminders_oncePerCountryDayFromNineOClock() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);
        x.setLastReminderAt(utc("2026-12-18T11:00:00Z"));                                    // 12:00 à Tunis
        assertThat(MeetingRules.reminderDue(x, i("2026-12-18T19:00:00Z"), TUNIS)).isFalse(); // même jour
        assertThat(MeetingRules.reminderDue(x, i("2026-12-19T07:59:00Z"), TUNIS)).isFalse(); // 08:59 à Tunis
        assertThat(MeetingRules.reminderDue(x, i("2026-12-19T08:00:00Z"), TUNIS)).isTrue();  // 09:00 à Tunis
    }
    @Test void lateFirstReminder_nextOneIsTheFollowingMorning() {
        var x = m(1, "2026-12-18T20:00:00Z", MeetingStatus.DONE);
        x.setLastReminderAt(utc("2026-12-18T22:00:00Z"));                                    // 23:00 à Tunis
        assertThat(MeetingRules.reminderDue(x, i("2026-12-19T08:00:00Z"), TUNIS)).isTrue();
    }
    @Test void feedbackGivenOrCancelled_stopsReminders() {
        var x = m(1, "2026-12-18T09:00:00Z", MeetingStatus.DONE);
        x.setFeedbackAt(utc("2026-12-18T12:00:00Z"));
        assertThat(MeetingRules.reminderDue(x, i("2026-12-20T09:00:00Z"), TUNIS)).isFalse();
        var y = m(2, "2026-12-18T09:00:00Z", MeetingStatus.CANCELLED);
        assertThat(MeetingRules.reminderDue(y, i("2026-12-20T09:00:00Z"), TUNIS)).isFalse();
    }
}
```

- [ ] **Step 10 : Implémentation** (`internship/MeetingRules.java`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.domain.InternshipMeeting;
import com.daf360.rh.domain.enums.MeetingStatus;

import java.time.*;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Règles pures des réunions de suivi (design V1.1 §3) : statut lu, borne de report, réunion de clôture, échéance des
 * relances. Aucune dépendance : testées seules, appelées par InternMeetingService et le job.
 */
public final class MeetingRules {

    public static final int MIN_DURATION = 15, MAX_DURATION = 480, REASON_MAX = 1000, FEEDBACK_MAX = 4000;
    static final LocalTime REMINDER_HOUR = LocalTime.of(9, 0);
    static final Duration FIRST_REMINDER_DELAY = Duration.ofHours(1);

    private MeetingRules() {}

    /** DONE dès que la fin est passée (le job l'écrit ensuite) ; une réunion annulée le reste. */
    public static MeetingStatus effectiveStatus(InternshipMeeting m, Instant now) {
        if (m.getStatus() == MeetingStatus.CANCELLED || m.getStatus() == MeetingStatus.DONE) return m.getStatus();
        return m.getEndAt().toInstant().isAfter(now) ? m.getStatus() : MeetingStatus.DONE;
    }

    /** Non annulée et pas encore commencée : reportable par l'encadrant, annulable par le RH. */
    public static boolean upcoming(InternshipMeeting m, Instant now) {
        return (m.getStatus() == MeetingStatus.PLANNED || m.getStatus() == MeetingStatus.POSTPONED)
                && m.getStartAt().toInstant().isAfter(now);
    }

    /**
     * Borne supérieure EXCLUSIVE du nouveau début d'une réunion reportée : début de la réunion suivante non annulée ;
     * pour la dernière, le lendemain de la fin du stage à 00:00 (heure du pays) — « ≤ fin du stage, fin de journée ».
     */
    public static OffsetDateTime postponeLimit(InternshipMeeting m, List<InternshipMeeting> all, LocalDate internshipEnd, ZoneId zone) {
        return all.stream()
                .filter(x -> x.getStatus() != MeetingStatus.CANCELLED && !Objects.equals(x.getId(), m.getId()))
                .map(InternshipMeeting::getStartAt)
                .filter(s -> s.isAfter(m.getStartAt()))
                .min(Comparator.naturalOrder())
                .orElse(internshipEnd.plusDays(1).atStartOfDay(zone).toOffsetDateTime());
    }

    /** La réunion de clôture : la dernière non annulée (null s'il n'y en a pas). */
    public static Long finalId(List<InternshipMeeting> all) {
        return all.stream().filter(x -> x.getStatus() != MeetingStatus.CANCELLED)
                .max(Comparator.comparing(InternshipMeeting::getStartAt).thenComparing(InternshipMeeting::getId))
                .map(InternshipMeeting::getId).orElse(null);
    }

    /**
     * Relance due ? Jamais après un retour ou une annulation. 1ʳᵉ : dès 1 h après la fin. Suivantes : au plus une par jour
     * calendaire du pays, à partir de 9 h (heure du pays).
     */
    public static boolean reminderDue(InternshipMeeting m, Instant now, ZoneId zone) {
        if (m.getFeedbackAt() != null || m.getStatus() == MeetingStatus.CANCELLED) return false;
        if (m.getLastReminderAt() == null) return !now.isBefore(m.getEndAt().toInstant().plus(FIRST_REMINDER_DELAY));
        ZonedDateTime local = now.atZone(zone);
        LocalDate last = m.getLastReminderAt().atZoneSameInstant(zone).toLocalDate();
        return local.toLocalDate().isAfter(last) && !local.toLocalTime().isBefore(REMINDER_HOUR);
    }
}
```

- [ ] **Step 11 : Run** `./mvnw -q test -Dtest='MeetingScheduleTest,MeetingRulesTest,InternshipClockTest'` → PASS ;
  `./mvnw -q -DskipTests compile` → OK.

- [ ] **Step 12 : Commit**

```bash
git add src/main/java/com/daf360/rh/domain/enums/MeetingStatus.java src/main/java/com/daf360/rh/domain/enums/MeetingFrequency.java \
  src/main/java/com/daf360/rh/domain/enums/MeetingSyncStatus.java src/main/java/com/daf360/rh/domain/enums/InternshipEvent.java \
  src/main/java/com/daf360/rh/domain/InternshipMeeting.java src/main/java/com/daf360/rh/domain/InternshipMeetingPlan.java \
  src/main/java/com/daf360/rh/repository/InternshipMeetingRepository.java src/main/java/com/daf360/rh/repository/InternshipMeetingPlanRepository.java \
  src/main/java/com/daf360/rh/internship/MeetingSchedule.java src/main/java/com/daf360/rh/internship/MeetingRules.java \
  src/main/java/com/daf360/rh/internship/InternshipClock.java src/test/java/com/daf360/rh/internship/MeetingScheduleTest.java \
  src/test/java/com/daf360/rh/internship/MeetingRulesTest.java src/test/java/com/daf360/rh/internship/InternshipClockTest.java
git commit -m "feat(internships): reunions de suivi - entites, generation des dates par frequence, borne de report, relances (regles pures)

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---


## Task 3 : réunions côté RH — droit, synchronisation Teams, notifications, planification / ajout / annulation / resynchronisation — TDD

**Files:** Modify `common/PermissionCatalog.java`, `common/PermissionDescriptions.java`, `internship/InternAccess.java`,
`service/calendar/GraphCalendarService.java`, `notification/NotificationEntityType.java`, `service/InternshipService.java` ;
Create `internship/MeetingSync.java`, `internship/MeetingNotifier.java`, `internship/MeetingMapper.java`,
`service/InternMeetingService.java`, DTO `PlanMeetingsRequest`, `AddMeetingRequest`, `MeetingDto` ;
Tests `InternAccessTest`, `MeetingSyncTest`, `InternMeetingServiceTest`, `InternshipServiceTest`.

- [ ] **Step 1 : Droit** — `PermissionCatalog`, dans le bloc Stages :

```java
    /** Planifier, ajouter, annuler et resynchroniser les réunions de suivi encadrant (Teams) — V157. */
    public static final String RH_MANAGE_INTERN_MEETINGS    = "RH_MANAGE_INTERN_MEETINGS";
```
et `new PermGroup("Stages", List.of(RH_VIEW_INTERNS, RH_MANAGE_INTERNS, RH_DELETE_INTERN_DOCUMENTS, RH_SET_INTERNSHIP_END_DATE,
RH_MANAGE_INTERN_MEETINGS))`. `PermissionDescriptions` (ordre alphabétique de la map) :
```java
        Map.entry("RH_MANAGE_INTERN_MEETINGS", new Info("Gérer les réunions de suivi des stagiaires", "Stages : planifier les réunions de suivi encadrant (synchronisées avec Teams / Outlook), en ajouter, en annuler, relancer la synchronisation.")),
```
`InternAccess` : `public static final String MEETINGS = PermissionCatalog.RH_MANAGE_INTERN_MEETINGS;` et
`READ_CODES = List.of(VIEW, MANAGE, DELETE_DOCS, END_DATE, MEETINGS)` (Javadoc : « Lecture = l'un des cinq codes »).
`InternAccessTest` : `read_anyOfTheFiveCodes` couvre aussi `RH_MANAGE_INTERN_MEETINGS`.

- [ ] **Step 2 : `GraphCalendarService`** — `private boolean isConfigured()` devient `public boolean isConfigured()` ; Javadoc de
  la classe : « deux consommateurs (CandidateInterviewService, MeetingSync) ». Rien d'autre ne change.
  `NotificationEntityType` : ajouter après `MISSION` :
```java
    /** Stage (V157) — réunions de suivi : le lien explicite (Self-Service de l'encadrant ou dossier RH) prime. */
    INTERNSHIP,
```

- [ ] **Step 3 : DTO**

```java
public record PlanMeetingsRequest(MeetingFrequency frequency, OffsetDateTime firstStartAt, Integer durationMinutes,
                                  List<OffsetDateTime> customStarts) {}
public record AddMeetingRequest(OffsetDateTime startAt, Integer durationMinutes) {}

/**
 * Une réunion de suivi, pour le RH comme pour l'encadrant. {@code status} = statut LU (DONE dès la fin passée) ;
 * {@code postponeLimit} = borne EXCLUSIVE du report (renseignée seulement si {@code upcoming}) ; {@code feedbackDue} =
 * terminée, non annulée, sans retour ; {@code timeZone} = fuseau du pays du stagiaire.
 */
public record MeetingDto(Long id, Long internshipId, int seq, OffsetDateTime startAt, OffsetDateTime endAt, long durationMinutes,
        boolean isFinal, MeetingStatus status, Long organizerUserId, String organizerName, String joinUrl,
        MeetingSyncStatus syncStatus, String syncError,
        OffsetDateTime postponedFrom, String postponeReason, String postponedByName, OffsetDateTime postponedAt,
        String cancelReason, String cancelledByName, OffsetDateTime cancelledAt,
        String feedbackText, String feedbackByName, OffsetDateTime feedbackAt,
        int reminderCount, OffsetDateTime lastReminderAt,
        boolean upcoming, boolean feedbackDue, OffsetDateTime postponeLimit, String timeZone) {}
```

- [ ] **Step 4 : Tests de la synchronisation** (`MeetingSyncTest`) — `GraphCalendarService graph = mock(...)`,
  `JdbcTemplate jdbc = mock(...)`, `MeetingSync sync = new MeetingSync(graph, jdbc, mock(PlatformTransactionManager.class))`
  (le `TransactionTemplate` interne appelle `getTransaction` / `commit` du mock, qui renvoient null : sans effet). La ligne
  chargée est stubée par `when(jdbc.query(eq(MeetingSync.LOAD_SQL), any(RowMapper.class), eq(5L))).thenReturn(List.of(row))` avec
  `row = new MeetingSync.Row(5L, 2, START, START.plusHours(1), false, "PLANNED", null, null, "ST-TN-2026-001", "Sami Ben Ali",
  "rh@arx.ing", "enc@arx.ing")`. Cas :
  - `notConfigured_marksDisabled_withoutCallingGraph` : `isConfigured()` false → `jdbc.update(MeetingSync.STATUS_SQL, "DISABLED", null, 5L)`,
    aucun `createEvent` ;
  - `create_success_storesEventJoinUrlAndOrganizer` : `createEvent("rh@arx.ing", "Suivi de stage n° 2 — Sami Ben Ali (ST-TN-2026-001)",
    START, START.plusHours(1), List.of("enc@arx.ing"), null)` → `Optional.of(new CreatedEvent("ev1", "https://teams/x"))` →
    `jdbc.update(MeetingSync.EVENT_SQL, "ev1", "rh@arx.ing", "https://teams/x", 5L)` ;
  - `create_failure_marksFailed` : `Optional.empty()` → `STATUS_SQL` avec `"FAILED"` et le message générique ;
  - `organizerWithoutEmail_marksFailed` ;
  - `existingEvent_isUpdated` (SUCCESS → `STATUS_SQL "OK"`), `deletedInOutlook_isRecreated` (EVENT_NOT_FOUND → `createEvent`),
    `ambiguousUpdateFailure_neverRecreates` (FAILED → `STATUS_SQL "FAILED"`, jamais `createEvent`) ;
  - `finalMeeting_subjectSaysClosing` : `isFinal = true` → sujet « Réunion de clôture de stage — Sami Ben Ali (ST-TN-2026-001) » ;
  - `cancelledMeeting_isNotPushed` ;
  - `pushAfterCommit_waitsForTheCommit` : `TransactionSynchronizationManager.initSynchronization()` ; `pushAfterCommit(List.of(5L))`
    → aucun appel Graph ; puis `TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit)`
    → appel Graph ; `clearSynchronization()` dans un `finally` ;
  - `cancelAfterCommit_withoutTransaction_runsAtOnce` → `graph.cancelEvent("rh@arx.ing", "ev1", "motif")`.

- [ ] **Step 5 : Implémentation de `MeetingSync`**

```java
package com.daf360.rh.internship;

import com.daf360.rh.service.calendar.GraphCalendarService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Synchronisation Teams / Outlook des réunions de suivi (design V1.1 §3), avec le service des entretiens
 * (GraphCalendarService : jamais d'exception, Optional.empty() / FAILED en cas d'échec).
 *
 * Toujours APRÈS le commit de l'écriture métier : aucun appel HTTP sous verrou, et une transaction annulée ne crée
 * aucun événement. Le résultat (id d'événement, lien Teams, statut) est écrit dans une transaction REQUIRES_NEW —
 * depuis un afterCommit, une écriture « participant » à la transaction terminée ne serait jamais validée.
 * Un événement par réunion (pas de récurrence Graph) dans l'agenda du RH organisateur ; invité : l'encadrant.
 */
@Slf4j
@Component
public class MeetingSync {

    static final String LOAD_SQL = """
            SELECT m.id, m.seq, m.start_at, m.end_at, m.is_final, m.status, m.graph_event_id, m.graph_organizer_email,
                   s.reference, CONCAT(i.first_name, ' ', i.last_name) AS intern_name,
                   COALESCE(o.email, o.username) AS organizer_email, COALESCE(sv.email, sv.username) AS supervisor_email
            FROM dbo.internship_meetings m
            JOIN dbo.internships s ON s.id = m.internship_id
            JOIN dbo.interns i ON i.id = s.intern_id
            JOIN dbo.Users o ON o.id = m.organizer_user_id
            JOIN dbo.Users sv ON sv.id = s.supervisor_user_id
            WHERE m.id = ?""";
    static final String STATUS_SQL =
            "UPDATE dbo.internship_meetings SET sync_status = ?, sync_error = ?, updated_at = SYSDATETIMEOFFSET() WHERE id = ?";
    static final String EVENT_SQL = "UPDATE dbo.internship_meetings SET graph_event_id = ?, graph_organizer_email = ?, join_url = ?, "
            + "sync_status = 'OK', sync_error = NULL, updated_at = SYSDATETIMEOFFSET() WHERE id = ?";
    static final String CREATE_FAILED = "Échec de la création de l'événement Teams — voir les journaux rh-service";
    static final String UPDATE_FAILED = "Échec de la mise à jour de l'événement Teams — voir les journaux rh-service";
    static final String NO_ORGANIZER_EMAIL = "L'organisateur n'a pas d'adresse e-mail : événement Teams impossible";

    private final GraphCalendarService graph;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate requiresNew;

    public MeetingSync(GraphCalendarService graph, JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.graph = graph;
        this.jdbc = jdbc;
        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record GraphRef(String organizerEmail, String eventId) {}

    record Row(Long id, int seq, OffsetDateTime startAt, OffsetDateTime endAt, boolean isFinal, String status,
               String eventId, String graphOrganizer, String reference, String internName,
               String organizerEmail, String supervisorEmail) {
        static Row of(ResultSet rs) throws SQLException {
            return new Row(rs.getLong("id"), rs.getInt("seq"), rs.getObject("start_at", OffsetDateTime.class),
                    rs.getObject("end_at", OffsetDateTime.class), rs.getBoolean("is_final"), rs.getString("status"),
                    rs.getString("graph_event_id"), rs.getString("graph_organizer_email"), rs.getString("reference"),
                    rs.getString("intern_name"), rs.getString("organizer_email"), rs.getString("supervisor_email"));
        }
    }

    static String subject(boolean isFinal, int seq, String internName, String reference) {
        return (isFinal ? "Réunion de clôture de stage — " : "Suivi de stage n° " + seq + " — ") + internName + " (" + reference + ")";
    }

    /** Pousse ces réunions vers Graph après le commit (tout de suite s'il n'y a pas de transaction). */
    public void pushAfterCommit(Collection<Long> meetingIds) {
        List<Long> ids = meetingIds == null ? List.of() : meetingIds.stream().filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) afterCommit(() -> ids.forEach(this::push));
    }

    /** Annule ces événements Teams après le commit (les participants sont prévenus par Outlook). */
    public void cancelAfterCommit(List<GraphRef> refs, String comment) {
        List<GraphRef> list = refs == null ? List.of() : List.copyOf(refs);
        if (!list.isEmpty()) afterCommit(() -> list.forEach(r -> graph.cancelEvent(r.organizerEmail(), r.eventId(), comment)));
    }

    /** Crée ou met à jour l'événement d'UNE réunion et écrit le résultat. Ne lance jamais d'exception. */
    public void push(Long meetingId) {
        try {
            List<Row> rows = jdbc.query(LOAD_SQL, (rs, n) -> Row.of(rs), meetingId);
            if (rows.isEmpty() || "CANCELLED".equals(rows.get(0).status())) return;
            Row r = rows.get(0);
            if (!graph.isConfigured()) { status(meetingId, "DISABLED", null); return; }
            String organizer = notBlank(r.graphOrganizer()) ? r.graphOrganizer() : r.organizerEmail();
            if (!notBlank(organizer)) { status(meetingId, "FAILED", NO_ORGANIZER_EMAIL); return; }
            List<String> attendees = notBlank(r.supervisorEmail()) ? List.of(r.supervisorEmail()) : List.of();
            String subject = subject(r.isFinal(), r.seq(), r.internName(), r.reference());
            if (r.eventId() != null) {
                GraphCalendarService.UpdateOutcome outcome =
                        graph.updateEvent(organizer, r.eventId(), subject, r.startAt(), r.endAt(), attendees, null);
                if (outcome == GraphCalendarService.UpdateOutcome.SUCCESS) { status(meetingId, "OK", null); return; }
                // FAILED est ambigu (réseau, 429, délai) : ne JAMAIS recréer, l'événement d'origine vit peut-être encore.
                if (outcome == GraphCalendarService.UpdateOutcome.FAILED) { status(meetingId, "FAILED", UPDATE_FAILED); return; }
                // EVENT_NOT_FOUND : supprimé dans Outlook — sûr de le recréer.
            }
            Optional<GraphCalendarService.CreatedEvent> created =
                    graph.createEvent(organizer, subject, r.startAt(), r.endAt(), attendees, null);
            if (created.isPresent()) {
                write(EVENT_SQL, created.get().eventId(), organizer, created.get().joinUrl(), meetingId);
            } else {
                status(meetingId, "FAILED", CREATE_FAILED);
            }
        } catch (RuntimeException e) {
            log.warn("Synchronisation Teams de la réunion {} impossible : {}", meetingId, e.getMessage());
            try { status(meetingId, "FAILED", CREATE_FAILED); } catch (RuntimeException ignored) { /* journalisé ci-dessus */ }
        }
    }

    private void status(Long id, String status, String error) { write(STATUS_SQL, status, error, id); }

    private void write(String sql, Object... args) {
        requiresNew.executeWithoutResult(st -> jdbc.update(sql, args));
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { r.run(); }
            });
        } else {
            r.run();
        }
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }
}
```
(Dans le test, le `RowMapper` est contourné : on stube `jdbc.query(eq(LOAD_SQL), any(RowMapper.class), eq(5L))` pour renvoyer
directement la `Row` — d'où `Row` en visibilité paquet.)

- [ ] **Step 6 : `MeetingNotifier`** (`internship/MeetingNotifier.java`) — `@Component`, dépendances `NotificationRoutingService routing`,
  `InternLookups lookups`, `InternshipClock clock`. Formats `dd/MM/yyyy` et `HH:mm` dans `clock.zone(intern.getPaysId())`.
  Tout part par `routing.dispatchAfterCommit(...)` (rien n'est envoyé si la transaction est annulée), `paysId` = pays du
  stagiaire, `entityType(NotificationEntityType.INTERNSHIP)`, `entityId(internship.getId())`.

```java
    static final String SELF_SERVICE_LINK = "/home/self-service?internship=";
    static final String DOSSIER_LINK = "/rh/stages/stagiaires/";

    /** « réunion de suivi n° 3 » / « réunion de clôture ». */
    static String label(InternshipMeeting m) {
        return Boolean.TRUE.equals(m.getIsFinal()) ? "réunion de clôture" : "réunion de suivi n° " + m.getSeq();
    }

    /** Planification ou ajout : à l'encadrant (sujet), la prochaine réunion dans le texte. */
    public void planned(Intern intern, Internship s, List<InternshipMeeting> created, Long actorId) {
        if (created.isEmpty()) return;
        InternshipMeeting next = created.get(0);
        Map<String, String> vars = base(intern, s, next, actorId);
        vars.put("count", String.valueOf(created.size()));
        send("INTERN_MEETING_PLANNED", intern, s, s.getSupervisorUserId(), actorId, SELF_SERVICE_LINK + s.getId(), vars);
    }

    /** Report par l'encadrant : au RH organisateur, ancienne / nouvelle date et motif. */
    public void postponed(Intern intern, Internship s, InternshipMeeting m, OffsetDateTime oldStart, Long actorId) { … "oldDate", "newDate"
        (« dd/MM/yyyy à HH:mm »), "reason" ; sujet = m.getOrganizerUserId() ; lien DOSSIER_LINK + intern.getId() }

    /** Relance (job, pas d'acteur) : à l'encadrant, n° de relance. */
    public void reminder(Intern intern, Internship s, InternshipMeeting m) { … "reminderNumber" = m.getReminderCount() ;
        sujet = s.getSupervisorUserId() ; actorUserId null ; lien SELF_SERVICE_LINK + s.getId() }

    /** Retour donné : au RH organisateur. */
    public void feedbackGiven(Intern intern, Internship s, InternshipMeeting m, Long actorId) { … lien DOSSIER_LINK + intern.getId() }
```
  `base(...)` remplit `internName` (`intern.fullName()`), `reference`, `meetingLabel`, `meetingDate`, `meetingTime`, `joinUrl`
  (`m.getJoinUrl()` ou « — »), `supervisorName` et `organizerName` (un seul `lookups.userNames(...)` pour encadrant +
  organisateur + acteur). `send(...)` construit le `RoutingContext` (`eventCode`, `paysId`, `subjectUserId`, `actorUserId`,
  `entityType`, `entityId`, `link`, `templateVars`) et appelle `dispatchAfterCommit`. Le job appelle `reminder` dans sa propre
  transaction (Task 6) : la notification part après son commit.

- [ ] **Step 7 : `MeetingMapper`** (`internship/MeetingMapper.java`) — `@Component` (`InternLookups`) :
  `List<MeetingDto> toDtos(List<InternshipMeeting> all, LocalDate internshipEnd, ZoneId zone, Instant now)` : un seul
  `lookups.userNames` pour organisateurs / reports / annulations / retours ; `status = MeetingRules.effectiveStatus(m, now)`,
  `upcoming = MeetingRules.upcoming(m, now)`, `postponeLimit = upcoming ? MeetingRules.postponeLimit(m, all, internshipEnd, zone) : null`,
  `feedbackDue = status == DONE && m.getFeedbackAt() == null`, `timeZone = zone.getId()`. Ordre : celui de `all` (chronologique).

- [ ] **Step 8 : Tests du service RH** (`InternMeetingServiceTest`) — fixtures dans le style d'`InternshipServiceTest` :
  repositories mockés (`InternRepository`, `InternshipRepository`, `InternshipMeetingRepository` — `save` renvoie l'entité avec un id
  séquentiel à partir de 100 —, `InternshipMeetingPlanRepository`), `InternAccess` réel sur `TenantService` mocké (`allows(179L)` vrai),
  `InternshipClock` mocké (`zone(any())` → `Africa/Tunis`, `now()` → `2026-12-18T08:00Z`, `today(any())` → 2026-12-18),
  `InternHistoryWriter` réel sur un repository mocké (on capture les `InternshipHistory`), `MeetingSync`, `MeetingNotifier`,
  `MeetingMapper`, `InternQuestionnaireService` (Task 4 : mocké ici dès sa création ; en attendant, ne pas l'injecter — il est
  ajouté au constructeur en Task 5) mockés. Stage 50 du stagiaire 5 (pays 179) : 2027-01-04 → 2027-03-31, encadrant 20.
  Utilisateur `as("RH_MANAGE_INTERN_MEETINGS")` (helper de `InternshipServiceTest`). Cas :
  1. `plan_weekly_createsOneMeetingPerWeekUntilTheEnd` : `PlanMeetingsRequest(WEEKLY, 2027-01-04T09:00Z, 60, null)` → 13 réunions
     (04/01 … 29/03), `seq` 1..13, statut PLANNED, `syncStatus` PENDING, organisateur = appelant, seule la 13ᵉ `isFinal` ;
     un `InternshipMeetingPlan` sauvé (`meetingsCreated = 13`) ; historique `MEETINGS_PLANNED` ; `notifier.planned(…, 13 réunions, ME)` ;
     `sync.pushAfterCommit` avec les 13 ids ;
  2. `plan_withoutTheRight_is403`, `plan_outOfScope_is404` (pays 53 refusé), `plan_archived_is409`,
     `plan_cancelledOrClosedInternship_is422` ;
  3. `plan_controls_400` : durée 10 et 500 ; première date passée (`2026-12-17T09:00Z`) ; avant le début du stage
     (`2027-01-03T09:00Z`) ; CUSTOM avec un instant après le 31/03 ; WEEKLY sans `firstStartAt` ; fréquence nulle ; première date
     après la fin (aucune réunion) — chaque fois `INTERN_MEETING_INVALID` et rien de sauvé ;
  4. `replan_replacesUpcomingMeetings_keepsHeldOnes_continuesNumbering` : existantes 1 (DONE, 2026-12-10), 2 (PLANNED, 2026-12-20),
     3 (POSTPONED, 2027-01-15) ; nouveau plan BIWEEKLY à partir du 2027-01-11 → 2 et 3 CANCELLED (`cancelReason` « Replanification… »),
     nouvelles à partir de `seq` 4, `meetingsReplaced = 2`, `sync.cancelAfterCommit` reçoit les `GraphRef` de 2 et 3 (quand ils ont un
     `graphEventId`) ;
  5. `replan_keepsTheMeetingInProgress` : réunion 1 commencée le 2026-12-18T07:30Z (en cours, non remplacée), plan CUSTOM avec
     `2026-12-18T07:45Z` → 400 « dans le passé » ; avec `2027-01-05T10:00Z` → OK : la réunion 1 (en cours) n'est pas remplacée
     (reste PLANNED) et la nouvelle a `seq` 2 ;
  6. `add_afterTheFinal_movesTheFinalAndRetitlesTheOldOne` : 2 réunions (la 2ᵉ finale, `graphEventId` "ev2") ; ajout le 2027-03-30 →
     nouvelle `isFinal`, l'ancienne ne l'est plus, `pushAfterCommit` contient la nouvelle ET l'ancienne ; historique `MEETING_ADDED` ;
     `notifier.planned(…, [nouvelle], ME)` ;
  7. `cancel_upcoming_isCancelledThenTeamsCancelledAfterCommit` ; `cancel_started_is422` ; `cancel_theFinal_whenThePreviousHasStarted_is422`
     (message « ajoutez d'abord une autre réunion ») ; `cancel_theFinal_whenThePreviousIsUpcoming_previousBecomesFinal` (push de la
     précédente) ; `cancel_unknownMeeting_is404` (`INTERN_MEETING_NOT_FOUND`) ;
  8. `resync_cancelledMeeting_is422`, `resync_pushesAfterCommit` ;
  9. `list_readsWithAnyReadCode_andMapsWithTheCountryZone` : `as("RH_VIEW_INTERNS")` → `mapper.toDtos(meetings, 2027-03-31, Africa/Tunis, now)` ;
  10. `cancelFuture_cancelsOnlyUpcomingMeetings` (appelé par `InternshipService`) ; `supervisorChanged_pushesUpcomingMeetings`.

- [ ] **Step 9 : Run** `./mvnw -q test -Dtest='InternMeetingServiceTest,MeetingSyncTest'` → FAIL (classes absentes).

- [ ] **Step 10 : Implémentation** (`service/InternMeetingService.java`) — partie RH (la partie encadrant et le job arrivent aux
  Tasks 5 et 6, dans la même classe) :

```java
package com.daf360.rh.service;

import com.daf360.rh.domain.*;
import com.daf360.rh.domain.enums.*;
import com.daf360.rh.dto.internship.*;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import com.daf360.rh.internship.*;
import com.daf360.rh.repository.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Réunions de suivi encadrant (design V1.1 §3). RH (droit RH_MANAGE_INTERN_MEETINGS, périmètre pays, dossier non archivé) :
 * planifier / replanifier, ajouter, annuler une réunion pas encore commencée, relancer la synchronisation. Encadrant (Task 5) :
 * reporter (borne : avant la suivante), donner son retour (+ questionnaire à la réunion de clôture). Job (Task 6) : DONE et relances.
 *
 * Verrous, toujours dans cet ordre : stagiaire, stage, réunion. Les appels Graph et les notifications partent APRÈS le commit
 * (MeetingSync, MeetingNotifier) ; les méthodes d'écriture ne renvoient donc rien : le contrôleur relit la liste ensuite.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class InternMeetingService {

    static final DateTimeFormatter DATE_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    static final DateTimeFormatter DATE_TIME_FR = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm");

    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternshipMeetingRepository meetingRepo;
    private final InternshipMeetingPlanRepository planRepo;
    private final InternAccess access;
    private final InternshipClock clock;
    private final InternHistoryWriter history;
    private final MeetingSync sync;
    private final MeetingNotifier notifier;
    private final MeetingMapper mapper;
    private final ObjectMapper json;

    // ── Lecture RH ──────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<MeetingDto> list(Long internshipId) {
        Internship s = internshipRepo.findById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        if (!access.canRead()) throw InternAccess.forbidden();
        if (!access.inScope(intern.getPaysId())) throw internshipNotFound(internshipId);
        return dtos(s, intern);
    }

    // ── Planifier / replanifier ─────────────────────────────────────────────

    public void plan(Long internshipId, PlanMeetingsRequest req, Long callerId) {
        Ctx c = lockForWrite(internshipId);
        requirePlannable(c.s());
        if (req == null || req.frequency() == null) throw invalid("Fréquence des réunions obligatoire");
        int duration = duration(req.durationMinutes());
        ZoneId zone = clock.zone(c.intern().getPaysId());
        Instant now = clock.now().toInstant();
        LocalDate until = c.s().effectiveEndDate();

        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        // Replanification : les réunions futures non commencées sont remplacées ; les nouvelles sont dans le futur,
        // donc forcément après toute réunion tenue ou en cours (conservée).
        List<InternshipMeeting> replaced = all.stream().filter(m -> MeetingRules.upcoming(m, now)).toList();

        if (req.frequency() != MeetingFrequency.CUSTOM && req.firstStartAt() == null) {
            throw invalid("Date et heure de la première réunion obligatoires");
        }
        if (req.frequency() == MeetingFrequency.CUSTOM && (req.customStarts() == null || req.customStarts().isEmpty())) {
            throw invalid("Dates libres : au moins une date et heure");
        }
        List<ZonedDateTime> starts = MeetingSchedule.generate(req.frequency(),
                req.firstStartAt() == null ? null : req.firstStartAt().atZoneSameInstant(zone), until,
                req.customStarts() == null ? List.of()
                        : req.customStarts().stream().filter(Objects::nonNull).map(o -> o.atZoneSameInstant(zone)).toList());
        if (starts.isEmpty()) throw invalid("Aucune réunion entre la première date et la fin du stage (" + until.format(DATE_FR) + ")");
        for (ZonedDateTime z : starts) checkSlot(z, c.s(), until, now);

        List<MeetingSync.GraphRef> refs = new ArrayList<>();
        for (InternshipMeeting m : replaced) refs.addAll(cancelOne(m, callerId, "Replanification des réunions de suivi"));

        InternshipMeetingPlan plan = planRepo.save(InternshipMeetingPlan.builder().internshipId(internshipId)
                .frequency(req.frequency()).firstStartAt(starts.get(0).toOffsetDateTime()).durationMinutes(duration)
                .customStarts(req.frequency() == MeetingFrequency.CUSTOM ? toJson(starts) : null).untilDate(until)
                .timeZone(zone.getId()).meetingsCreated(starts.size()).meetingsReplaced(replaced.size()).createdBy(callerId).build());

        List<InternshipMeeting> created = create(internshipId, plan.getId(), starts, duration, callerId);
        List<Long> push = new ArrayList<>(created.stream().map(InternshipMeeting::getId).toList());
        push.addAll(recomputeFinal(internshipId, callerId));

        history.write(c.intern().getId(), internshipId, InternshipEvent.MEETINGS_PLANNED,
                starts.size() + " réunion(s) de suivi planifiée(s) (" + frequencyLabel(req.frequency()) + ", " + duration + " min) du "
                        + starts.get(0).format(DATE_TIME_FR) + " au " + starts.get(starts.size() - 1).format(DATE_TIME_FR)
                        + (replaced.isEmpty() ? "" : " ; " + replaced.size() + " réunion(s) future(s) remplacée(s)"), callerId);
        notifier.planned(c.intern(), c.s(), created, callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi remplacée par une nouvelle planification.");
        sync.pushAfterCommit(push);
    }

    // ── Ajout ponctuel ──────────────────────────────────────────────────────

    public void add(Long internshipId, AddMeetingRequest req, Long callerId) {
        Ctx c = lockForWrite(internshipId);
        requirePlannable(c.s());
        if (req == null || req.startAt() == null) throw invalid("Date et heure de la réunion obligatoires");
        int duration = duration(req.durationMinutes());
        ZoneId zone = clock.zone(c.intern().getPaysId());
        Instant now = clock.now().toInstant();
        ZonedDateTime z = req.startAt().atZoneSameInstant(zone);
        checkSlot(z, c.s(), c.s().effectiveEndDate(), now);
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        if (all.stream().anyMatch(m -> m.getStatus() != MeetingStatus.CANCELLED && m.getStartAt().toInstant().equals(z.toInstant()))) {
            throw invalid("Une réunion existe déjà le " + z.format(DATE_TIME_FR));
        }
        List<InternshipMeeting> created = create(internshipId, null, List.of(z), duration, callerId);
        List<Long> push = new ArrayList<>(List.of(created.get(0).getId()));
        push.addAll(recomputeFinal(internshipId, callerId));
        history.write(c.intern().getId(), internshipId, InternshipEvent.MEETING_ADDED,
                "Réunion de suivi n° " + created.get(0).getSeq() + " ajoutée le " + z.format(DATE_TIME_FR), callerId);
        notifier.planned(c.intern(), c.s(), created, callerId);
        sync.pushAfterCommit(push);
    }

    // ── Annulation (RH) ─────────────────────────────────────────────────────

    public Long cancel(Long meetingId, String reason, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Ctx c = lockForWrite(internshipId);
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Instant now = clock.now().toInstant();
        if (!MeetingRules.upcoming(m, now)) throw transition("Seule une réunion pas encore commencée peut être annulée");
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        if (Boolean.TRUE.equals(m.getIsFinal())) {
            boolean previousHeld = all.stream().anyMatch(x -> !x.getId().equals(m.getId())
                    && x.getStatus() != MeetingStatus.CANCELLED && !x.getStartAt().toInstant().isAfter(now));
            boolean otherUpcoming = all.stream().anyMatch(x -> !x.getId().equals(m.getId()) && MeetingRules.upcoming(x, now));
            if (previousHeld && !otherUpcoming) {
                throw transition("La réunion de clôture ne peut pas être annulée : la réunion précédente a déjà eu lieu. "
                        + "Ajoutez d'abord une autre réunion (elle deviendra la réunion de clôture).");
            }
        }
        String why = reason == null || reason.isBlank() ? null : InternRules.reason(reason);
        List<MeetingSync.GraphRef> refs = cancelOne(m, callerId, why);
        List<Long> push = recomputeFinal(internshipId, callerId);
        history.write(c.intern().getId(), internshipId, InternshipEvent.MEETING_CANCELLED,
                "Réunion de suivi n° " + m.getSeq() + " du " + local(m.getStartAt(), c.intern()) + " annulée"
                        + (why == null ? "" : " — " + why), callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi de stage annulée.");
        sync.pushAfterCommit(push);
        return internshipId;
    }

    public Long resync(Long meetingId, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        lockForWrite(internshipId);
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        if (m.getStatus() == MeetingStatus.CANCELLED) throw transition("Réunion annulée : rien à synchroniser");
        sync.pushAfterCommit(List.of(meetingId));
        return internshipId;
    }

    // ── Appelés par InternshipService (même transaction, verrous déjà pris) ─

    /** Stage annulé ou clôturé : ses réunions futures non commencées sont annulées (Teams compris). */
    public void cancelFuture(Internship s, Long callerId, String reason) {
        Instant now = clock.now().toInstant();
        List<MeetingSync.GraphRef> refs = new ArrayList<>();
        int n = 0;
        for (InternshipMeeting m : meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(s.getId())) {
            if (MeetingRules.upcoming(m, now)) { refs.addAll(cancelOne(m, callerId, reason)); n++; }
        }
        if (n == 0) return;
        List<Long> push = recomputeFinal(s.getId(), callerId);
        history.write(s.getInternId(), s.getId(), InternshipEvent.MEETING_CANCELLED,
                n + " réunion(s) de suivi future(s) annulée(s) — " + reason, callerId);
        sync.cancelAfterCommit(refs, "Réunion de suivi de stage annulée (" + reason + ").");
        sync.pushAfterCommit(push);
    }

    /** Encadrant changé : les invitations des réunions futures sont refaites (participant). */
    public void supervisorChanged(Long internshipId) {
        Instant now = clock.now().toInstant();
        sync.pushAfterCommit(meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId).stream()
                .filter(m -> MeetingRules.upcoming(m, now)).map(InternshipMeeting::getId).toList());
    }

    // ── Internes ────────────────────────────────────────────────────────────

    record Ctx(Intern intern, Internship s) {}

    /** Stagiaire verrouillé PUIS stage verrouillé (même ordre que InternshipService), périmètre, droit, non archivé. */
    private Ctx lockForWrite(Long internshipId) {
        Long internId = internshipRepo.findInternIdById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> internshipNotFound(internshipId));
        if (!access.inScope(intern.getPaysId())) throw internshipNotFound(internshipId);
        Internship s = internshipRepo.findByIdForUpdate(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        access.require(intern, InternAccess.MEETINGS);
        access.requireWritable(intern);
        return new Ctx(intern, s);
    }

    private static void requirePlannable(Internship s) {
        if (s.getManualStatus() == InternshipManualStatus.CANCELLED) throw transition("Stage annulé : aucune réunion ne peut être planifiée");
        if (Boolean.TRUE.equals(s.getClosed())) throw transition("Stage clôturé : aucune réunion ne peut être planifiée");
    }

    private static void checkSlot(ZonedDateTime z, Internship s, LocalDate until, Instant now) {
        String when = z.format(DATE_TIME_FR);
        if (!z.toInstant().isAfter(now)) throw invalid("La réunion du " + when + " est dans le passé");
        if (z.toLocalDate().isBefore(s.getStartDate())) {
            throw invalid("La réunion du " + when + " précède le début du stage (" + s.getStartDate().format(DATE_FR) + ")");
        }
        if (z.toLocalDate().isAfter(until)) {
            throw invalid("La réunion du " + when + " dépasse la fin du stage (" + until.format(DATE_FR) + ")");
        }
    }

    private List<InternshipMeeting> create(Long internshipId, Long planId, List<ZonedDateTime> starts, int duration, Long callerId) {
        int seq = meetingRepo.maxSeq(internshipId);
        List<InternshipMeeting> out = new ArrayList<>();
        for (ZonedDateTime z : starts) {
            OffsetDateTime start = z.toOffsetDateTime();
            out.add(meetingRepo.save(InternshipMeeting.builder().internshipId(internshipId).planId(planId).seq(++seq)
                    .startAt(start).endAt(start.plusMinutes(duration)).isFinal(false).status(MeetingStatus.PLANNED)
                    .organizerUserId(callerId).syncStatus(MeetingSyncStatus.PENDING).reminderCount(0).createdBy(callerId).build()));
        }
        return out;
    }

    private List<MeetingSync.GraphRef> cancelOne(InternshipMeeting m, Long callerId, String reason) {
        OffsetDateTime now = clock.now();
        m.setStatus(MeetingStatus.CANCELLED);
        m.setCancelledBy(callerId);
        m.setCancelledAt(now);
        m.setCancelReason(reason);
        m.setIsFinal(false);
        m.setUpdatedBy(callerId);
        m.setUpdatedAt(now);
        meetingRepo.save(m);
        return m.getGraphEventId() != null && m.getGraphOrganizerEmail() != null
                ? List.of(new MeetingSync.GraphRef(m.getGraphOrganizerEmail(), m.getGraphEventId())) : List.of();
    }

    /** is_final = la dernière non annulée ; renvoie les réunions dont le drapeau a changé (titre Teams à refaire). */
    private List<Long> recomputeFinal(Long internshipId, Long callerId) {
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(internshipId);
        Long finalId = MeetingRules.finalId(all);
        List<Long> changed = new ArrayList<>();
        for (InternshipMeeting m : all) {
            boolean should = m.getId().equals(finalId);
            if (should != Boolean.TRUE.equals(m.getIsFinal())) {
                m.setIsFinal(should);
                m.setUpdatedBy(callerId);
                m.setUpdatedAt(clock.now());
                meetingRepo.save(m);
                if (m.getStatus() != MeetingStatus.CANCELLED) changed.add(m.getId());
            }
        }
        return changed;
    }

    private List<MeetingDto> dtos(Internship s, Intern intern) {
        return mapper.toDtos(meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(s.getId()), s.effectiveEndDate(),
                clock.zone(intern.getPaysId()), clock.now().toInstant());
    }

    private String local(OffsetDateTime t, Intern intern) { return t.atZoneSameInstant(clock.zone(intern.getPaysId())).format(DATE_TIME_FR); }

    private static int duration(Integer minutes) {
        if (minutes == null || minutes < MeetingRules.MIN_DURATION || minutes > MeetingRules.MAX_DURATION) {
            throw invalid("Durée de la réunion : de " + MeetingRules.MIN_DURATION + " à " + MeetingRules.MAX_DURATION + " minutes");
        }
        return minutes;
    }

    private String toJson(List<ZonedDateTime> starts) {
        try { return json.writeValueAsString(starts.stream().map(z -> z.toOffsetDateTime().toString()).toList()); }
        catch (JsonProcessingException e) { throw new AppException(ErrorCode.INTERNAL_ERROR, "Dates libres illisibles"); }
    }

    private static String frequencyLabel(MeetingFrequency f) {
        return switch (f) {
            case WEEKLY -> "hebdomadaire"; case BIWEEKLY -> "toutes les deux semaines";
            case MONTHLY -> "mensuelle"; case CUSTOM -> "dates libres";
        };
    }

    static AppException invalid(String message) { return new AppException(ErrorCode.INTERN_MEETING_INVALID, message); }
    static AppException transition(String message) { return new AppException(ErrorCode.INTERNSHIP_INVALID_TRANSITION, message); }
    static AppException meetingNotFound(Long id) { return new AppException(ErrorCode.INTERN_MEETING_NOT_FOUND, "Réunion de suivi introuvable : id=" + id); }
    static AppException internshipNotFound(Long id) { return new AppException(ErrorCode.INTERNSHIP_NOT_FOUND, "Stage introuvable : id=" + id); }
}
```
(`InternRules.reason(String)` existe déjà — motif obligatoire ≤ 900 ; ici on ne l'appelle que si un motif est fourni.)

- [ ] **Step 11 : Effets du stage sur les réunions** — `InternshipService` reçoit `private final InternMeetingService meetings;` :
  - `cancel(...)` : après `setManual(...)` (mais avant le `return mapper.dossier(...)`) →
    `meetings.cancelFuture(c.s(), callerId, "stage annulé");` (réécrire `cancel` pour garder le résultat de `setManual` puis
    renvoyer `mapper.dossier(...)` ; `setManual` ne renvoie plus le DTO mais `void`, ses deux appelants appellent `mapper.dossier`) ;
  - `close(...)` : après la clôture → `meetings.cancelFuture(c.s(), callerId, "stage clôturé");` (le questionnaire RH arrive en Task 4) ;
  - `updateInternship(...)` : `Long before = c.s().getSupervisorUserId();` avant `applyInternship`, puis
    `if (!Objects.equals(before, c.s().getSupervisorUserId())) meetings.supervisorChanged(c.s().getId());`.
  `InternshipServiceTest` : `InternMeetingService meetings = mock(...)` ajouté au constructeur ; trois tests :
  `cancel_cancelsFutureMeetings`, `close_cancelsFutureMeetings`, `supervisorChange_resyncsMeetings` (et `never()` quand
  l'encadrant ne change pas).

- [ ] **Step 12 : Run** `./mvnw -q test -Dtest='InternMeetingServiceTest,MeetingSyncTest,InternAccessTest,InternshipServiceTest'` → PASS.

- [ ] **Step 13 : Commit**

```bash
git add src/main/java/com/daf360/rh/common/PermissionCatalog.java src/main/java/com/daf360/rh/common/PermissionDescriptions.java \
  src/main/java/com/daf360/rh/internship/InternAccess.java src/main/java/com/daf360/rh/service/calendar/GraphCalendarService.java \
  src/main/java/com/daf360/rh/notification/NotificationEntityType.java src/main/java/com/daf360/rh/internship/MeetingSync.java \
  src/main/java/com/daf360/rh/internship/MeetingNotifier.java src/main/java/com/daf360/rh/internship/MeetingMapper.java \
  src/main/java/com/daf360/rh/service/InternMeetingService.java src/main/java/com/daf360/rh/service/InternshipService.java \
  src/main/java/com/daf360/rh/dto/internship/PlanMeetingsRequest.java src/main/java/com/daf360/rh/dto/internship/AddMeetingRequest.java \
  src/main/java/com/daf360/rh/dto/internship/MeetingDto.java \
  src/test/java/com/daf360/rh/internship/InternAccessTest.java src/test/java/com/daf360/rh/internship/MeetingSyncTest.java \
  src/test/java/com/daf360/rh/internship/InternMeetingServiceTest.java src/test/java/com/daf360/rh/internship/InternshipServiceTest.java
git commit -m "feat(internships): reunions de suivi cote RH - planification, ajout, annulation, synchronisation Teams apres commit, notifications

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---


## Task 4 : questionnaires — domaine, règles, administration, réponses, questionnaire RH à la clôture — TDD

**Files:** Create `domain/enums/{QuestionAudience,QuestionKind}.java`, `domain/{InternQuestionSet,InternQuestion,InternQuestionAnswer}.java`,
`repository/{InternQuestionSet,InternQuestion,InternQuestionAnswer}Repository.java`, `internship/QuestionnaireRules.java`,
`service/InternQuestionnaireService.java`, DTO `AnswerRequest`, `CloseRequest`, `QuestionRequest`, `QuestionSetRequest`, `QuestionDto`,
`QuestionSetDto`, `QuestionnaireDto`, `AnswerDto`, `InternshipQuestionnairesDto` ; Modify `service/InternshipService.java` ;
Tests `QuestionnaireRulesTest`, `InternQuestionnaireServiceTest`, `InternshipServiceTest`.

- [ ] **Step 1 : Enums, entités, repositories**

```java
/** Public d'un questionnaire (V157) : l'encadrant (réunion de clôture) ou le RH (clôture du stage). */
public enum QuestionAudience { SUPERVISOR, HR }

/** Type de question (V157) : texte libre, note de 1 à 5, oui / non, choix dans une liste. */
public enum QuestionKind { TEXT, RATING_1_5, YES_NO, CHOICE }
```
Entités (même style que V1, colonnes exactes de V157) :
- `InternQuestionSet` (`intern_question_sets`) : `id`, `audience` (`@Enumerated STRING`, nvarchar(12)), `typeValueId`, `departmentId`,
  `label` (nvarchar(255)), `active` (`Boolean`, `@Builder.Default true`), `createdBy`, `createdAt` (`@PrePersist`), `updatedBy`, `updatedAt` ;
- `InternQuestion` (`intern_questions`) : `id`, `setId`, `sortOrder`, `label` (nvarchar(500)), `kind` (`@Enumerated STRING`, nvarchar(12)),
  `choices` (nvarchar(2000), JSON `["…","…"]`), `required` (`Boolean`) ;
- `InternQuestionAnswer` (`intern_question_answers`) : `id`, `internshipId`, `audience`, `meetingId`, `questionId`, `questionLabel`
  (nvarchar(500)), `kind`, `sortOrder`, `answerText` (nvarchar(2000)), `answerNumber` (`Integer`), `answeredBy`, `answeredAt` (`@PrePersist`).

```java
public interface InternQuestionSetRepository extends JpaRepository<InternQuestionSet, Long> {
    List<InternQuestionSet> findByAudienceAndActiveTrue(QuestionAudience audience);
    List<InternQuestionSet> findAllByOrderByAudienceAscLabelAscIdAsc();
}
public interface InternQuestionRepository extends JpaRepository<InternQuestion, Long> {
    List<InternQuestion> findBySetIdOrderBySortOrderAscIdAsc(Long setId);
    List<InternQuestion> findBySetIdInOrderBySetIdAscSortOrderAscIdAsc(Collection<Long> setIds);
    @Modifying @Query("DELETE FROM InternQuestion q WHERE q.setId = :setId")
    int deleteBySetId(@Param("setId") Long setId);
}
public interface InternQuestionAnswerRepository extends JpaRepository<InternQuestionAnswer, Long> {
    List<InternQuestionAnswer> findByInternshipIdOrderByAudienceAscSortOrderAscIdAsc(Long internshipId);
    @Modifying @Query("DELETE FROM InternQuestionAnswer a WHERE a.internshipId = :internshipId AND a.audience = :audience")
    int deleteByInternshipIdAndAudience(@Param("internshipId") Long internshipId, @Param("audience") QuestionAudience audience);
}
```
(Supprimer des questions laisse les réponses : la clé étrangère de V157 met `question_id` à NULL ; libellé, type et ordre sont copiés.)

- [ ] **Step 2 : DTO**

```java
public record AnswerRequest(Long questionId, String text, Integer number) {}
public record CloseRequest(List<AnswerRequest> answers) {}
public record QuestionRequest(String label, QuestionKind kind, List<String> choices, Boolean required) {}
public record QuestionSetRequest(QuestionAudience audience, Long typeId, Long departmentId, String label, Boolean active,
                                 List<QuestionRequest> questions) {}
public record QuestionDto(Long id, int order, String label, QuestionKind kind, List<String> choices, boolean required) {}
public record QuestionSetDto(Long id, QuestionAudience audience, Long typeId, String typeLabel, Long departmentId,
        String departmentLabel, String label, boolean active, List<QuestionDto> questions, String updatedByName,
        OffsetDateTime updatedAt) {}
/** Questionnaire applicable ; {@code setId} null = aucun (rien à remplir). */
public record QuestionnaireDto(Long setId, String label, QuestionAudience audience, List<QuestionDto> questions) {
    public static QuestionnaireDto none(QuestionAudience a) { return new QuestionnaireDto(null, null, a, List.of()); }
}
public record AnswerDto(Long questionId, String questionLabel, QuestionKind kind, int order, String text, Integer number,
                        Long meetingId, String answeredByName, OffsetDateTime answeredAt) {}
public record InternshipQuestionnairesDto(List<AnswerDto> supervisor, List<AnswerDto> hr) {}
```

- [ ] **Step 3 : Tests des règles** (`QuestionnaireRulesTest`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.domain.InternQuestionSet;
import com.daf360.rh.domain.enums.QuestionAudience;
import com.daf360.rh.domain.enums.QuestionKind;
import com.daf360.rh.dto.internship.AnswerRequest;
import com.daf360.rh.dto.internship.QuestionDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

class QuestionnaireRulesTest {
    static final long PFE = 7L, SUMMER = 8L, DEV = 3L, FIN = 4L;
    static InternQuestionSet set(long id, Long type, Long dept) {
        return InternQuestionSet.builder().id(id).audience(QuestionAudience.SUPERVISOR).typeValueId(type).departmentId(dept).active(true).build();
    }
    static final List<InternQuestionSet> SETS = List.of(set(1, null, null), set(2, null, DEV), set(3, PFE, null), set(4, PFE, DEV),
            set(5, SUMMER, FIN));

    @Test void mostSpecific_typeAndDepartment_thenType_thenDepartment_thenAll() {
        assertThat(QuestionnaireRules.mostSpecific(SETS, PFE, DEV)).get().extracting(InternQuestionSet::getId).isEqualTo(4L);
        assertThat(QuestionnaireRules.mostSpecific(SETS, PFE, FIN)).get().extracting(InternQuestionSet::getId).isEqualTo(3L);
        assertThat(QuestionnaireRules.mostSpecific(SETS, SUMMER, DEV)).get().extracting(InternQuestionSet::getId).isEqualTo(2L);
        assertThat(QuestionnaireRules.mostSpecific(SETS, 99L, 98L)).get().extracting(InternQuestionSet::getId).isEqualTo(1L);
    }
    @Test void mostSpecific_neverPicksASetOfAnotherTypeOrDepartment() {
        assertThat(QuestionnaireRules.mostSpecific(List.of(set(5, SUMMER, FIN)), PFE, FIN)).isEmpty();
    }

    static final QuestionDto TXT = new QuestionDto(10L, 1, "Points forts", QuestionKind.TEXT, List.of(), true);
    static final QuestionDto RATE = new QuestionDto(11L, 2, "Autonomie", QuestionKind.RATING_1_5, List.of(), true);
    static final QuestionDto YN = new QuestionDto(12L, 3, "Recommanderiez-vous ?", QuestionKind.YES_NO, List.of(), true);
    static final QuestionDto CH = new QuestionDto(13L, 4, "Suite", QuestionKind.CHOICE, List.of("Embauche", "Aucune"), false);
    static final List<QuestionDto> QS = List.of(TXT, RATE, YN, CH);

    @Test void validAnswers_areTrimmedAndOptionalEmptyOnesSkipped() {
        var out = QuestionnaireRules.validate(QS, List.of(new AnswerRequest(10L, "  rigoureux ", null),
                new AnswerRequest(11L, null, 4), new AnswerRequest(12L, null, 0)));
        assertThat(out).extracting(QuestionnaireRules.Validated::text).containsExactly("rigoureux", null, null);
        assertThat(out).extracting(QuestionnaireRules.Validated::number).containsExactly(null, 4, 0);
    }
    @Test void missingRequiredAnswers_areListedByLabel() {
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, List.of(new AnswerRequest(11L, null, 3))))
                .isInstanceOf(AppException.class).hasMessageContaining("Points forts").hasMessageContaining("Recommanderiez-vous ?")
                .extracting("errorCode").isEqualTo(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
    }
    @Test void outOfRangeValues_areRefused() {
        var base = List.of(new AnswerRequest(10L, "x", null), new AnswerRequest(12L, null, 1));
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, plus(base, new AnswerRequest(11L, null, 6))))
                .isInstanceOf(AppException.class);
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, List.of(new AnswerRequest(10L, "x", null),
                new AnswerRequest(11L, null, 3), new AnswerRequest(12L, null, 2)))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, plus(plus(base, new AnswerRequest(11L, null, 3)),
                new AnswerRequest(13L, "Peut-être", null)))).isInstanceOf(AppException.class);
        assertThatThrownBy(() -> QuestionnaireRules.validate(QS, List.of(new AnswerRequest(10L, "x".repeat(2001), null),
                new AnswerRequest(11L, null, 3), new AnswerRequest(12L, null, 1)))).isInstanceOf(AppException.class);
    }
    @Test void answerToAnUnknownQuestion_isRefused() {
        assertThatThrownBy(() -> QuestionnaireRules.validate(List.of(CH), List.of(new AnswerRequest(99L, "x", null))))
                .isInstanceOf(AppException.class).extracting("errorCode").isEqualTo(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE);
    }
    @Test void noQuestions_noAnswers_isFine() {
        assertThat(QuestionnaireRules.validate(List.of(), null)).isEmpty();
    }
    static List<AnswerRequest> plus(List<AnswerRequest> l, AnswerRequest a) {
        var x = new java.util.ArrayList<>(l); x.add(a); return x;
    }
}
```

- [ ] **Step 4 : Run** `./mvnw -q test -Dtest=QuestionnaireRulesTest` → FAIL.

- [ ] **Step 5 : Implémentation** (`internship/QuestionnaireRules.java`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.domain.InternQuestionSet;
import com.daf360.rh.dto.internship.AnswerRequest;
import com.daf360.rh.dto.internship.QuestionDto;
import com.daf360.rh.exception.AppException;
import com.daf360.rh.exception.ErrorCode;

import java.util.*;

/**
 * Questionnaires (design V1.1 §3) — règles pures. Choix du jeu applicable : le plus spécifique (type + département,
 * puis type seul, puis département seul, puis « tous ») parmi les jeux actifs du public. Contrôle des réponses :
 * obligatoires présentes, note 1..5, oui / non = 1 / 0, choix dans la liste, texte ≤ {@value #TEXT_MAX}.
 */
public final class QuestionnaireRules {

    public static final int TEXT_MAX = 2000, LABEL_MAX = 500, SET_LABEL_MAX = 255, MAX_QUESTIONS = 50,
            MAX_CHOICES = 20, CHOICE_MAX = 200;

    private QuestionnaireRules() {}

    public record Validated(QuestionDto question, String text, Integer number) {}

    public static Optional<InternQuestionSet> mostSpecific(List<InternQuestionSet> activeSets, Long typeId, Long departmentId) {
        return activeSets.stream().filter(s -> rank(s, typeId, departmentId) >= 0)
                .max(Comparator.comparingInt((InternQuestionSet s) -> rank(s, typeId, departmentId))
                        .thenComparing(InternQuestionSet::getId));
    }

    /** 3 = type et département, 2 = type, 1 = département, 0 = tous ; -1 = ne s'applique pas. */
    static int rank(InternQuestionSet s, Long typeId, Long departmentId) {
        boolean typeOk = s.getTypeValueId() == null || s.getTypeValueId().equals(typeId);
        boolean deptOk = s.getDepartmentId() == null || s.getDepartmentId().equals(departmentId);
        if (!typeOk || !deptOk) return -1;
        return (s.getTypeValueId() != null ? 2 : 0) + (s.getDepartmentId() != null ? 1 : 0);
    }

    public static List<Validated> validate(List<QuestionDto> questions, List<AnswerRequest> answers) {
        Map<Long, QuestionDto> byId = new HashMap<>();
        questions.forEach(q -> byId.put(q.id(), q));
        Map<Long, AnswerRequest> given = new HashMap<>();
        for (AnswerRequest a : answers == null ? List.<AnswerRequest>of() : answers) {
            if (a == null) continue;
            if (a.questionId() == null || !byId.containsKey(a.questionId())) {
                throw incomplete("Réponse à une question qui n'appartient pas à ce questionnaire");
            }
            given.put(a.questionId(), a);
        }
        List<Validated> out = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (QuestionDto q : questions) {
            AnswerRequest a = given.get(q.id());
            String text = null;
            Integer number = null;
            if (a != null) {
                switch (q.kind()) {
                    case TEXT -> {
                        text = trim(a.text());
                        if (text != null && text.length() > TEXT_MAX) throw incomplete("« " + q.label() + " » : " + TEXT_MAX + " caractères au plus");
                    }
                    case CHOICE -> {
                        text = trim(a.text());
                        if (text != null && !q.choices().contains(text)) throw incomplete("« " + q.label() + " » : choix invalide");
                    }
                    case RATING_1_5 -> {
                        number = a.number();
                        if (number != null && (number < 1 || number > 5)) throw incomplete("« " + q.label() + " » : note de 1 à 5");
                    }
                    case YES_NO -> {
                        number = a.number();
                        if (number != null && number != 0 && number != 1) throw incomplete("« " + q.label() + " » : oui ou non");
                    }
                }
            }
            if (text == null && number == null) {
                if (q.required()) missing.add(q.label());
                continue;
            }
            out.add(new Validated(q, text, number));
        }
        if (!missing.isEmpty()) throw incomplete("Réponses obligatoires manquantes : " + String.join(" ; ", missing));
        return out;
    }

    private static String trim(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static AppException incomplete(String m) { return new AppException(ErrorCode.INTERN_QUESTIONNAIRE_INCOMPLETE, m); }
}
```

- [ ] **Step 6 : Tests du service** (`InternQuestionnaireServiceTest`) — repositories mockés, `InternAccess` réel, `InternLookups` mocké,
  `JdbcTemplate` mocké (contrôle du type : `queryForObject(InternQuestionnaireService.TYPE_SQL, Integer.class, 7L)` → 1 ;
  département : `DEPT_SQL`), `ObjectMapper` réel. Cas :
  1. `create_savesTheSetAndItsQuestionsInOrder` : 3 questions (TEXT, RATING_1_5, CHOICE `["Embauche","Aucune"]`) → `sortOrder` 1..3,
     `choices` = `["Embauche","Aucune"]` (JSON), `required` par défaut vrai ;
  2. `create_secondActiveSetForTheSameCombination_is409` (`findByAudienceAndActiveTrue` renvoie un jeu (SUPERVISOR, 7, null)) ;
     le même en inactif → accepté ;
  3. `create_invalid_is400` : public nul ; libellé vide ou > 255 ; aucune question ; 51 questions ; libellé de question vide ;
     type nul ; CHOICE avec 1 choix ou un choix vide ; type de stage inconnu (`TYPE_SQL` → 0) ; département inconnu → chaque fois
     `INTERN_QUESTION_SET_INVALID` ;
  4. `update_replacesTheQuestions` : `deleteBySetId(1L)` puis 2 nouvelles questions ; `update_unknown_is404`
     (`INTERN_QUESTION_SET_NOT_FOUND`) ; `update_activatingIntoAnExistingCombination_is409` ;
  5. `delete_removesTheSet` ; `delete_unknown_is404` ;
  6. `applicable_picksTheMostSpecificActiveSet` → `QuestionnaireDto` avec les questions du jeu 4 ; aucun jeu → `QuestionnaireDto.none` ;
  7. `hrQuestionnaire_needsManageAndScope` (403 sans MANAGE, 404 hors pays) ;
  8. `saveHrAnswers_noQuestionnaire_returnsFalse_andKeepsPreviousAnswers` (`deleteByInternshipIdAndAudience` jamais appelé) ;
     `saveHrAnswers_missingRequired_is400_andDeletesNothing` ; `saveHrAnswers_replacesPreviousHrAnswers` (delete puis save des
     réponses avec `questionLabel`, `kind`, `sortOrder` copiés, `meetingId` null, `answeredBy` = appelant) ;
  9. `saveSupervisorAnswers_storesTheMeetingId` ;
  10. `answers_splitsSupervisorAndHr_withNames` (READ + périmètre).

- [ ] **Step 7 : Implémentation** (`service/InternQuestionnaireService.java`) — points clés :

```java
@Service
@Transactional
@RequiredArgsConstructor
public class InternQuestionnaireService {

    static final String TYPE_SQL = """
            SELECT COUNT(*) FROM dbo.configurable_list_values v
            JOIN dbo.configurable_list_types t ON t.id = v.list_type_id
            WHERE v.id = ? AND t.code = 'INTERNSHIP_TYPE'""";
    static final String DEPT_SQL = "SELECT COUNT(*) FROM dbo.departments WHERE id = ?";
    /** « Département — Pays » pour l'administration (les départements sont par pays). */
    static final String DEPT_LABELS_SQL = """
            SELECT d.id, CONCAT(d.label_fr, ' — ', COALESCE(p.french_label, '?')) AS label
            FROM dbo.departments d LEFT JOIN dbo.pays p ON p.id = d.pays_id WHERE d.id IN (%s)""";

    private final InternQuestionSetRepository setRepo;
    private final InternQuestionRepository questionRepo;
    private final InternQuestionAnswerRepository answerRepo;
    private final InternRepository internRepo;
    private final InternshipRepository internshipRepo;
    private final InternAccess access;
    private final InternLookups lookups;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    // ── Administration (ADMIN_LISTS, vérifié par le contrôleur ; les jeux sont globaux) ──
    @Transactional(readOnly = true) public List<QuestionSetDto> listSets() { … un seul lot de questions
        (findBySetIdInOrderBy…), libellés de type (lookups.listLabels), de département (DEPT_LABELS_SQL par lots de 1000),
        noms (lookups.userNames sur updatedBy/createdBy) }

    public QuestionSetDto create(QuestionSetRequest req, Long callerId) {
        Clean c = clean(req);                       // contrôles ci-dessous, messages français
        assertNoActiveTwin(c, null);
        InternQuestionSet set = setRepo.save(InternQuestionSet.builder().audience(c.audience()).typeValueId(c.typeId())
                .departmentId(c.departmentId()).label(c.label()).active(c.active()).createdBy(callerId).build());
        saveQuestions(set.getId(), c.questions());
        return one(set.getId());
    }

    public QuestionSetDto update(Long id, QuestionSetRequest req, Long callerId) {
        InternQuestionSet set = setRepo.findById(id).orElseThrow(() -> setNotFound(id));
        Clean c = clean(req);
        assertNoActiveTwin(c, id);
        set.setAudience(c.audience()); set.setTypeValueId(c.typeId()); set.setDepartmentId(c.departmentId());
        set.setLabel(c.label()); set.setActive(c.active()); set.setUpdatedBy(callerId); set.setUpdatedAt(OffsetDateTime.now());
        setRepo.save(set);
        questionRepo.deleteBySetId(id);              // les réponses déjà données gardent leur copie (FK ON DELETE SET NULL)
        saveQuestions(id, c.questions());
        return one(id);
    }

    public void delete(Long id) {
        if (!setRepo.existsById(id)) throw setNotFound(id);
        setRepo.deleteById(id);                      // questions en cascade (V157), réponses conservées
    }
```
  `clean(req)` : public obligatoire ; libellé obligatoire ≤ 255 ; `typeId` nul ou valeur de `INTERNSHIP_TYPE` (`TYPE_SQL` = 1) ;
  `departmentId` nul ou existant (`DEPT_SQL` = 1) ; 1 à 50 questions ; chaque question : libellé obligatoire ≤ 500, type obligatoire,
  CHOICE : 2 à 20 choix non vides ≤ 200, sans doublon (comparaison exacte après `trim`) ; autres types : `choices` ignoré (null) ;
  `required` nul = vrai ; `active` nul = vrai. Erreurs `INTERN_QUESTION_SET_INVALID` (« Question 3 : libellé obligatoire »…).
  `assertNoActiveTwin(c, excludeId)` : si `c.active()`, un autre jeu actif du même public avec `Objects.equals` sur type ET
  département → 409 `INTERN_QUESTION_SET_CONFLICT` (l'index unique filtré de V157 est le filet).

```java
    // ── Questionnaire applicable ──
    @Transactional(readOnly = true)
    public QuestionnaireDto applicable(QuestionAudience audience, Long typeId, Long departmentId) {
        return QuestionnaireRules.mostSpecific(setRepo.findByAudienceAndActiveTrue(audience), typeId, departmentId)
                .map(s -> new QuestionnaireDto(s.getId(), s.getLabel(), audience, questions(s.getId())))
                .orElse(QuestionnaireDto.none(audience));
    }

    /** GET /internships/{id}/hr-questionnaire — RH_MANAGE_INTERNS + périmètre. */
    @Transactional(readOnly = true)
    public QuestionnaireDto hrQuestionnaire(Long internshipId) {
        Internship s = internshipRepo.findById(internshipId).orElseThrow(() -> internshipNotFound(internshipId));
        Intern i = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        access.require(i, InternAccess.MANAGE);
        return applicable(QuestionAudience.HR, s.getTypeValueId(), s.getDepartmentId());
    }

    /** Clôture : contrôle puis REMPLACE les réponses RH ; false = aucun questionnaire RH applicable (rien n'est touché). */
    public boolean saveHrAnswers(Internship s, List<AnswerRequest> answers, Long callerId) {
        QuestionnaireDto q = applicable(QuestionAudience.HR, s.getTypeValueId(), s.getDepartmentId());
        if (q.setId() == null) return false;
        List<QuestionnaireRules.Validated> ok = QuestionnaireRules.validate(q.questions(), answers);   // avant toute écriture
        answerRepo.deleteByInternshipIdAndAudience(s.getId(), QuestionAudience.HR);
        store(s.getId(), QuestionAudience.HR, null, ok, callerId);
        return true;
    }

    /** Retour sur la réunion de clôture : questionnaire encadrant (s'il en existe un), rattaché à la réunion. */
    public void saveSupervisorAnswers(Internship s, InternshipMeeting m, List<AnswerRequest> answers, Long callerId) {
        QuestionnaireDto q = applicable(QuestionAudience.SUPERVISOR, s.getTypeValueId(), s.getDepartmentId());
        if (q.setId() == null) return;
        store(s.getId(), QuestionAudience.SUPERVISOR, m.getId(), QuestionnaireRules.validate(q.questions(), answers), callerId);
    }

    /** GET /internships/{id}/questionnaires — lecture RH + périmètre : réponses encadrant puis RH. */
    @Transactional(readOnly = true)
    public InternshipQuestionnairesDto answers(Long internshipId) { … access.requireRead(intern) ; un seul
        lookups.userNames(answeredBy) ; deux listes (SUPERVISOR, HR) triées par sortOrder }
```
  `store(...)` : une `InternQuestionAnswer` par réponse validée (`questionId`, `questionLabel`, `kind`, `sortOrder` = `order`,
  `answerText`, `answerNumber`, `meetingId`, `answeredBy`). `questions(setId)` : `findBySetIdOrderBySortOrderAscIdAsc` →
  `QuestionDto` (choix lus du JSON ; liste vide si null).

- [ ] **Step 8 : Clôture avec le questionnaire RH** — `InternshipService` reçoit `private final InternQuestionnaireService questionnaires;`

```java
    /** §4.5 « passer le stage au statut Terminé » ; V1.1 : questionnaire RH applicable rempli (réponses obligatoires). */
    public InternDossierDto close(Long internshipId, List<AnswerRequest> answers, Long callerId) {
        Ctx c = lockForWrite(internshipId, InternAccess.MANAGE);
        if (c.s().getManualStatus() != null || Boolean.TRUE.equals(c.s().getClosed())) throw transition("clôturer", c.status());
        boolean answered = questionnaires.saveHrAnswers(c.s(), answers, callerId);   // refuse AVANT de clôturer
        c.s().setClosed(true);
        c.s().setClosedBy(callerId);
        c.s().setClosedAt(OffsetDateTime.now());
        touch(c.s(), callerId);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.CLOSED, "Stage clôturé (Terminé)", callerId);
        if (answered) {
            history.write(c.intern().getId(), c.s().getId(), InternshipEvent.HR_QUESTIONNAIRE, "Questionnaire RH rempli à la clôture", callerId);
        }
        meetings.cancelFuture(c.s(), callerId, "stage clôturé");
        return mapper.dossier(c.intern().getId());
    }
```
  `InternshipServiceTest` : `InternQuestionnaireService questionnaires = mock(...)` au constructeur ; `service.close(50L, ME)` devient
  `service.close(50L, List.of(), ME)` partout ; nouveaux tests `close_withIncompleteHrQuestionnaire_staysOpen` (le mock lève
  `INTERN_QUESTIONNAIRE_INCOMPLETE` → `closed` reste faux, aucun historique `CLOSED`) et `close_withHrQuestionnaire_tracesIt`
  (le mock renvoie vrai → événements `CLOSED` puis `HR_QUESTIONNAIRE`).

- [ ] **Step 9 : Run** `./mvnw -q test -Dtest='QuestionnaireRulesTest,InternQuestionnaireServiceTest,InternshipServiceTest'` → PASS.

- [ ] **Step 10 : Commit**

```bash
git add src/main/java/com/daf360/rh/domain/enums/QuestionAudience.java src/main/java/com/daf360/rh/domain/enums/QuestionKind.java \
  src/main/java/com/daf360/rh/domain/InternQuestionSet.java src/main/java/com/daf360/rh/domain/InternQuestion.java \
  src/main/java/com/daf360/rh/domain/InternQuestionAnswer.java src/main/java/com/daf360/rh/repository/InternQuestionSetRepository.java \
  src/main/java/com/daf360/rh/repository/InternQuestionRepository.java src/main/java/com/daf360/rh/repository/InternQuestionAnswerRepository.java \
  src/main/java/com/daf360/rh/internship/QuestionnaireRules.java src/main/java/com/daf360/rh/service/InternQuestionnaireService.java \
  src/main/java/com/daf360/rh/service/InternshipService.java \
  src/main/java/com/daf360/rh/dto/internship/AnswerRequest.java src/main/java/com/daf360/rh/dto/internship/CloseRequest.java \
  src/main/java/com/daf360/rh/dto/internship/QuestionRequest.java src/main/java/com/daf360/rh/dto/internship/QuestionSetRequest.java \
  src/main/java/com/daf360/rh/dto/internship/QuestionDto.java src/main/java/com/daf360/rh/dto/internship/QuestionSetDto.java \
  src/main/java/com/daf360/rh/dto/internship/QuestionnaireDto.java src/main/java/com/daf360/rh/dto/internship/AnswerDto.java \
  src/main/java/com/daf360/rh/dto/internship/InternshipQuestionnairesDto.java \
  src/test/java/com/daf360/rh/internship/QuestionnaireRulesTest.java src/test/java/com/daf360/rh/internship/InternQuestionnaireServiceTest.java \
  src/test/java/com/daf360/rh/internship/InternshipServiceTest.java
git commit -m "feat(internships): questionnaires configurables par public, type et departement - administration, choix du plus specifique, questionnaire RH a la cloture

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 5 : encadrant — réunions de « Mes stagiaires », report, retour, questionnaire de clôture — TDD

**Files:** Modify `service/InternMeetingService.java` ; Create DTO `PostponeRequest`, `FeedbackRequest` ; Test `InternMeetingServiceTest`.

- [ ] **Step 1 : DTO**

```java
public record PostponeRequest(OffsetDateTime startAt, String reason) {}
public record FeedbackRequest(String text, List<AnswerRequest> answers) {}
```

- [ ] **Step 2 : Tests** (dans `InternMeetingServiceTest`, `InternQuestionnaireService questionnaires = mock(...)` ajouté au
  constructeur). Encadrant 20, autre utilisateur 21, aucune permission. Réunions du stage 50 : 1 (2027-01-04T09:00Z), 2
  (2027-01-11T09:00Z, finale), `now` = 2026-12-18T08:00Z sauf mention. Cas :
  1. `myMeetings_onlyForTheSupervisor` : 20 → la liste (via `mapper`) ; 21 → 404 `INTERNSHIP_NOT_FOUND` ;
  2. `postpone_beforeTheNextMeeting_isAccepted` : réunion 1 → `2027-01-06T14:00Z`, motif « Déplacement » → statut POSTPONED,
     `postponedFrom` = ancien début, fin = nouveau début + 60 min, `postponedBy` = 20 ; historique `MEETING_POSTPONED` ;
     `notifier.postponed(intern, s, m, oldStart, 20L)` ; `sync.pushAfterCommit([1])` ;
  3. `postpone_atOrAfterTheNextMeeting_is400` (`2027-01-11T09:00Z` → message contenant « 11/01/2027 à 10:00 », heure de Tunis) ;
  4. `postpone_lastMeeting_beyondTheInternshipEnd_is400` (réunion 2 → `2027-04-01T08:00Z`, fin du stage 31/03, message « fin du stage ») ;
     `2027-03-31T20:00Z` (21:00 à Tunis le 31) → accepté ;
  5. `postpone_inThePast_is400`, `postpone_withoutReason_is400`, `postpone_startedMeeting_is422` (`now` = 2027-01-04T09:30Z),
     `postpone_cancelledMeeting_is422`, `postpone_byAnotherUser_is404` (`INTERN_MEETING_NOT_FOUND`), `postpone_archivedDossier_is409` ;
  6. `feedback_beforeTheEnd_is422` (`now` = 2027-01-04T09:30Z, fin 10:00Z) ;
  7. `feedback_afterTheEnd_isStored_andStopsReminders` (`now` = 2027-01-04T10:01Z) : texte « RAS » → `feedbackText`, `feedbackBy` = 20,
     `feedbackAt` = now, statut DONE ; `questionnaires.saveSupervisorAnswers` JAMAIS appelé (réunion non finale) ; historique
     `MEETING_FEEDBACK` ; `notifier.feedbackGiven(...)` ;
  8. `feedback_onTheFinalMeeting_requiresTheQuestionnaire` (`now` = 2027-01-11T10:01Z) → `questionnaires.saveSupervisorAnswers(s, m2,
     answers, 20L)` appelé AVANT l'écriture du retour ; s'il lève `INTERN_QUESTIONNAIRE_INCOMPLETE`, `feedbackAt` reste null ;
  9. `feedback_twice_is422`, `feedback_emptyText_is400`, `feedback_textTooLong_is400` (4001), `feedback_cancelledMeeting_is422`,
     `feedback_archivedDossier_is409` ;
  10. `myQuestionnaire_onlyForTheFinalMeeting` : finale → `questionnaires.applicable(SUPERVISOR, typeId, departmentId)` ;
      non finale → `QuestionnaireDto.none(SUPERVISOR)` ; autre utilisateur → 404.

- [ ] **Step 3 : Implémentation** — ajouter à `InternMeetingService` (champ `private final InternQuestionnaireService questionnaires;`) :

```java
    // ── Encadrant (aucune permission : l'affectation au stage suffit ; sinon « n'existe pas ») ──

    @Transactional(readOnly = true)
    public List<MeetingDto> myMeetings(Long internshipId, Long callerId) {
        Internship s = internshipRepo.findById(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId))
                .orElseThrow(() -> internshipNotFound(internshipId));
        Intern intern = internRepo.findById(s.getInternId()).orElseThrow(() -> internshipNotFound(internshipId));
        return dtos(s, intern);
    }

    public Long postpone(Long meetingId, PostponeRequest req, Long callerId) {
        SCtx c = lockForSupervisor(meetingId, callerId);
        InternshipMeeting m = c.m();
        Instant now = clock.now().toInstant();
        if (!MeetingRules.upcoming(m, now)) throw transition("Seule une réunion pas encore commencée peut être reportée");
        if (c.s().getManualStatus() == InternshipManualStatus.CANCELLED) throw transition("Stage annulé : report impossible");
        if (req == null || req.startAt() == null) throw invalid("Nouvelle date et heure obligatoires");
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (reason.isEmpty()) throw invalid("Motif du report obligatoire");
        if (reason.length() > MeetingRules.REASON_MAX) throw invalid("Motif : " + MeetingRules.REASON_MAX + " caractères au plus");
        ZoneId zone = clock.zone(c.intern().getPaysId());
        OffsetDateTime start = req.startAt();
        if (!start.toInstant().isAfter(now)) throw invalid("La nouvelle date doit être dans le futur");
        if (start.toInstant().equals(m.getStartAt().toInstant())) throw invalid("La nouvelle date est identique à l'actuelle");
        List<InternshipMeeting> all = meetingRepo.findByInternshipIdOrderByStartAtAscIdAsc(c.s().getId());
        OffsetDateTime limit = MeetingRules.postponeLimit(m, all, c.s().effectiveEndDate(), zone);
        if (!start.isBefore(limit)) {
            boolean last = all.stream().noneMatch(x -> x.getStatus() != MeetingStatus.CANCELLED && !x.getId().equals(m.getId())
                    && x.getStartAt().isAfter(m.getStartAt()));
            throw invalid(last
                    ? "La dernière réunion ne peut pas dépasser la fin du stage (" + c.s().effectiveEndDate().format(DATE_FR) + ")"
                    : "La nouvelle date doit précéder la réunion suivante (le " + limit.atZoneSameInstant(zone).format(DATE_TIME_FR) + ")");
        }
        OffsetDateTime old = m.getStartAt();
        long minutes = m.durationMinutes();
        m.setPostponedFrom(old);
        m.setStartAt(start);
        m.setEndAt(start.plusMinutes(minutes));
        m.setStatus(MeetingStatus.POSTPONED);
        m.setPostponeReason(reason);
        m.setPostponedBy(callerId);
        m.setPostponedAt(clock.now());
        m.setUpdatedBy(callerId);
        m.setUpdatedAt(clock.now());
        meetingRepo.save(m);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.MEETING_POSTPONED,
                "Réunion de suivi n° " + m.getSeq() + " reportée du " + old.atZoneSameInstant(zone).format(DATE_TIME_FR)
                        + " au " + start.atZoneSameInstant(zone).format(DATE_TIME_FR) + " — " + reason, callerId);
        notifier.postponed(c.intern(), c.s(), m, old, callerId);
        sync.pushAfterCommit(List.of(m.getId()));
        return c.s().getId();
    }

    public Long feedback(Long meetingId, FeedbackRequest req, Long callerId) {
        SCtx c = lockForSupervisor(meetingId, callerId);
        InternshipMeeting m = c.m();
        if (m.getStatus() == MeetingStatus.CANCELLED) throw transition("Réunion annulée : pas de retour à donner");
        if (m.getFeedbackAt() != null) throw transition("Retour déjà donné pour cette réunion");
        if (m.getEndAt().toInstant().isAfter(clock.now().toInstant())) throw transition("La réunion n'est pas encore terminée");
        String text = req == null || req.text() == null ? "" : req.text().trim();
        if (text.isEmpty()) throw invalid("Votre retour est obligatoire");
        if (text.length() > MeetingRules.FEEDBACK_MAX) throw invalid("Retour : " + MeetingRules.FEEDBACK_MAX + " caractères au plus");
        if (Boolean.TRUE.equals(m.getIsFinal())) {
            questionnaires.saveSupervisorAnswers(c.s(), m, req.answers(), callerId);   // refuse AVANT d'écrire le retour
        }
        m.setFeedbackText(text);
        m.setFeedbackBy(callerId);
        m.setFeedbackAt(clock.now());
        m.setStatus(MeetingStatus.DONE);
        m.setUpdatedBy(callerId);
        m.setUpdatedAt(clock.now());
        meetingRepo.save(m);
        history.write(c.intern().getId(), c.s().getId(), InternshipEvent.MEETING_FEEDBACK,
                "Retour encadrant sur la " + MeetingNotifier.label(m) + (Boolean.TRUE.equals(m.getIsFinal()) ? " (questionnaire de clôture rempli)" : ""),
                callerId);
        notifier.feedbackGiven(c.intern(), c.s(), m, callerId);
        return c.s().getId();
    }

    @Transactional(readOnly = true)
    public QuestionnaireDto myQuestionnaire(Long meetingId, Long callerId) {
        InternshipMeeting m = meetingRepo.findById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Internship s = internshipRepo.findById(m.getInternshipId())
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId)).orElseThrow(() -> meetingNotFound(meetingId));
        return Boolean.TRUE.equals(m.getIsFinal())
                ? questionnaires.applicable(QuestionAudience.SUPERVISOR, s.getTypeValueId(), s.getDepartmentId())
                : QuestionnaireDto.none(QuestionAudience.SUPERVISOR);
    }

    record SCtx(Intern intern, Internship s, InternshipMeeting m) {}

    /** Encadrant : stagiaire, stage, réunion verrouillés dans cet ordre ; pas son stage = 404 ; dossier archivé = 409. */
    private SCtx lockForSupervisor(Long meetingId, Long callerId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        Long internId = internshipRepo.findInternIdById(internshipId).orElseThrow(() -> meetingNotFound(meetingId));
        Intern intern = internRepo.findByIdForUpdate(internId).orElseThrow(() -> meetingNotFound(meetingId));
        Internship s = internshipRepo.findByIdForUpdate(internshipId)
                .filter(x -> Objects.equals(x.getSupervisorUserId(), callerId)).orElseThrow(() -> meetingNotFound(meetingId));
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElseThrow(() -> meetingNotFound(meetingId));
        if (Boolean.TRUE.equals(intern.getArchived())) {
            throw new AppException(ErrorCode.INTERN_ARCHIVED, "Dossier archivé : lecture seule");
        }
        return new SCtx(intern, s, m);
    }
```

- [ ] **Step 4 : Run** `./mvnw -q test -Dtest=InternMeetingServiceTest` → PASS.

- [ ] **Step 5 : Commit**

```bash
git add src/main/java/com/daf360/rh/service/InternMeetingService.java src/main/java/com/daf360/rh/dto/internship/PostponeRequest.java \
  src/main/java/com/daf360/rh/dto/internship/FeedbackRequest.java src/test/java/com/daf360/rh/internship/InternMeetingServiceTest.java
git commit -m "feat(internships): encadrant - reunions de suivi, report borne avant la suivante, retour obligatoire et questionnaire de cloture

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---


## Task 6 : job — réunions terminées et relances du retour (1 h, puis chaque jour à 9 h, arrêt) — TDD

**Files:** Modify `service/InternMeetingService.java` ; Create `internship/InternMeetingReminderJob.java` ; Tests
`InternMeetingServiceTest`, `InternMeetingReminderJobTest`.

- [ ] **Step 1 : Tests du service** (dans `InternMeetingServiceTest`) — réunion 1 du stage 50 terminée le 2026-12-18T10:00Z, sans retour :
  1. `remind_due_recordsTheAttemptAndNotifiesTheSupervisor` (`now` = 11:00Z) → `lastReminderAt` = now, `reminderCount` 0 → 1,
     `notifier.reminder(intern, s, m)`, renvoie vrai ;
  2. `remind_notDueYet_doesNothing` (`now` = 10:30Z) → faux, rien de sauvé, aucune notification ;
  3. `remind_secondDayAtNine` : `lastReminderAt` = 2026-12-18T11:00Z ; `now` = 2026-12-19T07:59Z → faux ; 08:00Z → vrai, compteur 2 ;
  4. `remind_stops` : retour donné ; réunion annulée ; stage annulé (`manualStatus` CANCELLED) ; dossier archivé → faux, rien d'écrit ;
  5. `markDone_passesNow` → `meetingRepo.markDone(now)` ; `reminderCandidates_cutoffIsOneHourAgo` → `meetingRepo.reminderCandidates(now − 1 h)`.

- [ ] **Step 2 : Implémentation** — dans `InternMeetingService` :

```java
    // ── Job (InternMeetingReminderJob) : une transaction par appel ──

    public int markDone() { return meetingRepo.markDone(clock.now()); }

    @Transactional(readOnly = true)
    public List<Long> reminderCandidates() { return meetingRepo.reminderCandidates(clock.now().minusHours(1)); }

    /**
     * Relance l'encadrant si elle est due (MeetingRules.reminderDue, heure du pays du stagiaire). Stage et dossier lus SANS
     * verrou d'abord, puis seule la réunion est verrouillée : le job ne prend qu'un verrou, il ne peut pas s'interbloquer avec
     * un retour (stagiaire → stage → réunion). Chaque tentative est notée, livrée ou non (l'échec se retente le lendemain).
     */
    public boolean remind(Long meetingId) {
        Long internshipId = meetingRepo.findInternshipIdById(meetingId).orElse(null);
        Internship s = internshipId == null ? null : internshipRepo.findById(internshipId).orElse(null);
        Intern intern = s == null ? null : internRepo.findById(s.getInternId()).orElse(null);
        if (intern == null || Boolean.TRUE.equals(intern.getArchived()) || s.getManualStatus() == InternshipManualStatus.CANCELLED) {
            return false;
        }
        InternshipMeeting m = meetingRepo.findByIdForUpdate(meetingId).orElse(null);
        OffsetDateTime now = clock.now();
        if (m == null || !MeetingRules.reminderDue(m, now.toInstant(), clock.zone(intern.getPaysId()))) return false;
        m.setLastReminderAt(now);
        m.setReminderCount(m.getReminderCount() == null ? 1 : m.getReminderCount() + 1);
        meetingRepo.save(m);
        notifier.reminder(intern, s, m);
        return true;
    }
```

- [ ] **Step 3 : Job** (`internship/InternMeetingReminderJob.java`)

```java
package com.daf360.rh.internship;

import com.daf360.rh.service.InternMeetingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Réunions de suivi (design V1.1 §3) : toutes les 15 min, les réunions dont la fin est passée deviennent DONE, puis
 * l'encadrant est relancé (in-app + e-mail) tant qu'il n'a pas donné son retour : 1 h après la fin, puis chaque jour à
 * partir de 9 h (heure du pays). Cron surchargeable : {@code app.internships.reminder-cron} (env
 * APP_INTERNSHIPS_REMINDER_CRON — le test de bout en bout le passe à chaque minute). Une relance en échec n'arrête pas
 * les autres.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InternMeetingReminderJob {

    private final InternMeetingService meetings;

    @Scheduled(cron = "${app.internships.reminder-cron:0 */15 * * * *}")
    public void run() {
        try {
            int done = meetings.markDone();
            int sent = 0;
            for (Long id : meetings.reminderCandidates()) {
                try {
                    if (meetings.remind(id)) sent++;
                } catch (RuntimeException e) {
                    log.warn("Relance de la réunion de suivi {} impossible : {}", id, e.getMessage());
                }
            }
            if (done > 0 || sent > 0) log.info("Réunions de suivi : {} terminée(s), {} relance(s) envoyée(s)", done, sent);
        } catch (RuntimeException e) {
            log.error("InternMeetingReminderJob failed: {}", e.getMessage(), e);
        }
    }
}
```

- [ ] **Step 4 : Test du job** (`InternMeetingReminderJobTest`) : service mocké ; `reminderCandidates()` → `[1, 2, 3]`, `remind(2)` lève
  une `RuntimeException` → `remind(1)` et `remind(3)` appelés quand même ; `markDone()` qui lève → `run()` ne propage pas.

- [ ] **Step 5 : Run** `./mvnw -q test -Dtest='InternMeetingServiceTest,InternMeetingReminderJobTest'` → PASS.

- [ ] **Step 6 : Commit**

```bash
git add src/main/java/com/daf360/rh/service/InternMeetingService.java src/main/java/com/daf360/rh/internship/InternMeetingReminderJob.java \
  src/test/java/com/daf360/rh/internship/InternMeetingServiceTest.java src/test/java/com/daf360/rh/internship/InternMeetingReminderJobTest.java
git commit -m "feat(internships): relances du retour encadrant - 1 h apres la fin puis chaque jour a 9 h heure du pays, jusqu'au retour

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 7 : flux du calendrier du shell et stagiaires « En cours » pour la page Profils — TDD

**Files:** Modify `service/InternMeetingService.java`, `service/InternshipQueryService.java` ; Create DTO `MeetingCalendarItemDto`,
`InternProfileRowDto` ; Tests `InternMeetingServiceTest`, `InternshipQueryServiceTest`.

- [ ] **Step 1 : DTO**

```java
/** Une réunion de suivi pour le calendrier d'accueil ; role = SUPERVISOR (encadrant) ou ORGANIZER (RH qui a planifié). */
public record MeetingCalendarItemDto(Long id, Long internshipId, String internName, String reference, OffsetDateTime startAt,
        OffsetDateTime endAt, boolean isFinal, MeetingStatus status, String joinUrl, String role) {}

/** Un stagiaire au stage En cours, pour la page « Profils des employés » (badge Stagiaire, clic → dossier). */
public record InternProfileRowDto(Long internId, String matricule, String firstName, String lastName, Long paysId,
        String paysLabel, String departmentLabel, String supervisorName, Long internshipId, String reference,
        LocalDate startDate, LocalDate endDate, LocalDate effectiveEndDate) {}
```

- [ ] **Step 2 : Tests**
  - `InternMeetingServiceTest.calendar_*` (`JdbcTemplate` mocké ajouté au constructeur du service) : `calendar(20L, 2027-01-01, 2027-01-31)`
    appelle `jdbc.query(eq(InternMeetingService.CALENDAR_SQL), any(RowMapper.class), eq(20L), eq(20L), eq(2027-02-02T00:00Z), eq(2026-12-31T00:00Z))`
    (fenêtre élargie d'un jour de chaque côté : le navigateur place la réunion à sa date locale) ; `to` < `from` → 400 ; fenêtre > 62 jours →
    400 ; `from` ou `to` nul → 400.
  - `InternshipQueryServiceTest.activeProfiles_*` (même style que les tests de `list`, SQL capturé) : SQL contient
    `s.status = 'IN_PROGRESS'` et `i.archived = 0` ; `search` → 4 paramètres `%…%` échappés ; `department` → `dep.label_fr = ?` ;
    sans code de lecture → 403 ; aucun pays lisible → liste vide sans requête.

- [ ] **Step 3 : Implémentation — calendrier** (`InternMeetingService`, nouveau champ `private final JdbcTemplate jdbc;`)

```java
    static final String CALENDAR_SQL = """
            SELECT m.id, m.internship_id, m.start_at, m.end_at, m.is_final, m.status, m.join_url, s.reference,
                   CONCAT(i.first_name, ' ', i.last_name) AS intern_name, s.supervisor_user_id
            FROM dbo.internship_meetings m
            JOIN dbo.internships s ON s.id = m.internship_id
            JOIN dbo.interns i ON i.id = s.intern_id
            WHERE m.status <> 'CANCELLED' AND i.archived = 0
              AND (s.supervisor_user_id = ? OR m.organizer_user_id = ?)
              AND m.start_at < ? AND m.end_at > ?
            ORDER BY m.start_at, m.id""";

    /** Calendrier d'accueil du shell : les réunions où l'utilisateur est encadrant ou organisateur. Aucune permission. */
    @Transactional(readOnly = true)
    public List<MeetingCalendarItemDto> calendar(Long callerId, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) throw invalid("Période du calendrier invalide");
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > 62) throw invalid("Période du calendrier : 62 jours au plus");
        Instant now = clock.now().toInstant();
        OffsetDateTime upper = to.plusDays(2).atStartOfDay().atOffset(ZoneOffset.UTC);
        OffsetDateTime lower = from.minusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC);
        return jdbc.query(CALENDAR_SQL, (rs, n) -> {
            InternshipMeeting m = InternshipMeeting.builder().status(MeetingStatus.valueOf(rs.getString("status")))
                    .startAt(rs.getObject("start_at", OffsetDateTime.class)).endAt(rs.getObject("end_at", OffsetDateTime.class)).build();
            return new MeetingCalendarItemDto(rs.getLong("id"), rs.getLong("internship_id"), rs.getString("intern_name"),
                    rs.getString("reference"), m.getStartAt(), m.getEndAt(), rs.getBoolean("is_final"),
                    MeetingRules.effectiveStatus(m, now), rs.getString("join_url"),
                    rs.getLong("supervisor_user_id") == callerId ? "SUPERVISOR" : "ORGANIZER");
        }, callerId, callerId, upper, lower);
    }
```

- [ ] **Step 4 : Implémentation — profils** (`InternshipQueryService`)

```java
    // ── Page « Profils des employés » ────────────────────────────────────────

    /**
     * Stagiaires dont le stage est En cours (statut SQL = même règle que InternshipStatusCalculator), dossiers non archivés,
     * périmètre pays ∩ drapeaux. Filtres de la page Profils qui ont un sens : nom / matricule, département (libellé, comme
     * le filtre de la page), pays. Un stagiaire n'a qu'un stage En cours (pas de chevauchement, décision V1 n° 7).
     */
    public List<InternProfileRowDto> activeProfiles(String search, String department, List<Long> requestedPays) {
        requireRead();
        List<Long> paysIds = pays(requestedPays);
        if (noCountry(paysIds)) return List.of();
        List<Object> p = new ArrayList<>();
        StringBuilder sql = new StringBuilder(base(todayPays(paysIds))).append("""
                SELECT i.id AS intern_id, i.matricule, i.first_name, i.last_name, i.pays_id, s.id AS internship_id, s.reference,
                       s.department_id, s.supervisor_user_id, s.start_date, s.end_date, s.effective_end
                FROM s
                JOIN dbo.interns i ON i.id = s.intern_id
                LEFT JOIN dbo.departments dep ON dep.id = s.department_id
                WHERE s.status = 'IN_PROGRESS' AND i.archived = 0""");
        if (paysIds != null) sql.append(" AND i.pays_id IN (").append(joinIds(paysIds)).append(")");
        if (search != null && !search.isBlank()) {
            String like = "%" + escapeLike(search.trim()) + "%";
            sql.append(" AND (i.last_name LIKE ? ESCAPE '\\' OR i.first_name LIKE ? ESCAPE '\\' OR i.matricule LIKE ? ESCAPE '\\'"
                     + " OR CONCAT(i.first_name, ' ', i.last_name) LIKE ? ESCAPE '\\')");
            Collections.addAll(p, like, like, like, like);
        }
        if (department != null && !department.isBlank()) { sql.append(" AND dep.label_fr = ?"); p.add(department.trim()); }
        sql.append(" ORDER BY i.last_name, i.first_name, i.id");
        record Row(Long internId, String matricule, String first, String last, Long paysId, Long internshipId, String reference,
                   Long departmentId, Long supervisorId, LocalDate start, LocalDate end, LocalDate effectiveEnd) {}
        List<Row> rows = jdbc.query(sql.toString(), (rs, n) -> new Row(rs.getLong("intern_id"), rs.getString("matricule"),
                rs.getString("first_name"), rs.getString("last_name"), rs.getObject("pays_id", Long.class),
                rs.getLong("internship_id"), rs.getString("reference"), rs.getObject("department_id", Long.class),
                rs.getObject("supervisor_user_id", Long.class), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getObject("effective_end", LocalDate.class)), p.toArray());
        Map<Long, String> depts = lookups.departmentLabels(rows.stream().map(Row::departmentId).filter(Objects::nonNull).toList());
        Map<Long, String> users = lookups.userNames(rows.stream().map(Row::supervisorId).filter(Objects::nonNull).toList());
        Map<Long, String> paysNames = lookups.paysNames(rows.stream().map(Row::paysId).filter(Objects::nonNull).toList());
        return rows.stream().map(r -> new InternProfileRowDto(r.internId(), r.matricule(), r.first(), r.last(), r.paysId(),
                get(paysNames, r.paysId()), get(depts, r.departmentId()), get(users, r.supervisorId()), r.internshipId(),
                r.reference(), r.start(), r.end(), r.effectiveEnd())).toList();
    }
```
(`escapeLike`, `joinIds`, `get`, `requireRead`, `pays`, `noCountry`, `todayPays`, `base` existent déjà dans la classe ; si
`escapeLike` est dans une autre classe utilitaire, réutiliser le même appel que `list`.)

- [ ] **Step 5 : Run** `./mvnw -q test -Dtest='InternMeetingServiceTest,InternshipQueryServiceTest'` → PASS.

- [ ] **Step 6 : Commit**

```bash
git add src/main/java/com/daf360/rh/service/InternMeetingService.java src/main/java/com/daf360/rh/service/InternshipQueryService.java \
  src/main/java/com/daf360/rh/dto/internship/MeetingCalendarItemDto.java src/main/java/com/daf360/rh/dto/internship/InternProfileRowDto.java \
  src/test/java/com/daf360/rh/internship/InternMeetingServiceTest.java src/test/java/com/daf360/rh/internship/InternshipQueryServiceTest.java
git commit -m "feat(internships): flux calendrier des reunions de suivi et stagiaires en cours pour la page Profils

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

## Task 8 : contrôleur, suite complète, commit back

**Files:** Modify `controller/InternshipController.java`.

- [ ] **Step 1 : Contrôleur** — constantes et champs :

```java
    private static final String READ   = "hasAnyAuthority('RH_VIEW_INTERNS','RH_MANAGE_INTERNS','RH_DELETE_INTERN_DOCUMENTS',"
                                       + "'RH_SET_INTERNSHIP_END_DATE','RH_MANAGE_INTERN_MEETINGS')";
    private static final String MANAGE   = "hasAuthority('RH_MANAGE_INTERNS')";
    private static final String MEETINGS = "hasAuthority('RH_MANAGE_INTERN_MEETINGS')";
    private static final String ADMIN    = "hasAuthority('ADMIN_LISTS')";

    private final InternMeetingService meetings;
    private final InternQuestionnaireService questionnaires;
```
  Le `GET /settings` reprend la liste `READ` + `'ADMIN_LISTS'`. Javadoc de la classe : ajouter `RH_MANAGE_INTERN_MEETINGS` (réunions) et
  les endpoints encadrant `/my-meetings*`. `close` change :

```java
    @PostMapping("/internships/{id}/close") @PreAuthorize(MANAGE)
    public InternDossierDto close(@PathVariable Long id, @RequestBody(required = false) CloseRequest r, Authentication auth) {
        return service.close(id, r == null ? List.of() : r.answers(), actorId(auth));
    }
```
  Nouveaux endpoints (les écritures relisent la liste APRÈS l'appel : la synchronisation Teams a lieu après le commit) :

```java
    // ── Réunions de suivi (RH) ──
    @GetMapping("/internships/{id}/meetings") @PreAuthorize(READ)
    public List<MeetingDto> meetings(@PathVariable Long id) { return meetings.list(id); }

    @PostMapping("/internships/{id}/meetings/plan") @PreAuthorize(MEETINGS)
    public List<MeetingDto> planMeetings(@PathVariable Long id, @RequestBody(required = false) PlanMeetingsRequest r, Authentication auth) {
        meetings.plan(id, r, actorId(auth));
        return meetings.list(id);
    }

    @PostMapping("/internships/{id}/meetings") @PreAuthorize(MEETINGS)
    public List<MeetingDto> addMeeting(@PathVariable Long id, @RequestBody(required = false) AddMeetingRequest r, Authentication auth) {
        meetings.add(id, r, actorId(auth));
        return meetings.list(id);
    }

    @PostMapping("/meetings/{mid}/cancel") @PreAuthorize(MEETINGS)
    public List<MeetingDto> cancelMeeting(@PathVariable Long mid, @RequestBody(required = false) ReasonRequest r, Authentication auth) {
        return meetings.list(meetings.cancel(mid, r == null ? null : r.reason(), actorId(auth)));
    }

    @PostMapping("/meetings/{mid}/resync") @PreAuthorize(MEETINGS)
    public List<MeetingDto> resyncMeeting(@PathVariable Long mid, Authentication auth) {
        return meetings.list(meetings.resync(mid, actorId(auth)));
    }

    // ── Questionnaires (RH) ──
    @GetMapping("/internships/{id}/questionnaires") @PreAuthorize(READ)
    public InternshipQuestionnairesDto questionnaireAnswers(@PathVariable Long id) { return questionnaires.answers(id); }

    @GetMapping("/internships/{id}/hr-questionnaire") @PreAuthorize(MANAGE)
    public QuestionnaireDto hrQuestionnaire(@PathVariable Long id) { return questionnaires.hrQuestionnaire(id); }

    @GetMapping("/question-sets") @PreAuthorize(ADMIN)
    public List<QuestionSetDto> questionSets() { return questionnaires.listSets(); }

    @PostMapping("/question-sets") @ResponseStatus(HttpStatus.CREATED) @PreAuthorize(ADMIN)
    public QuestionSetDto createQuestionSet(@RequestBody(required = false) QuestionSetRequest r, Authentication auth) {
        return questionnaires.create(r, actorId(auth));
    }

    @PutMapping("/question-sets/{sid}") @PreAuthorize(ADMIN)
    public QuestionSetDto updateQuestionSet(@PathVariable Long sid, @RequestBody(required = false) QuestionSetRequest r, Authentication auth) {
        return questionnaires.update(sid, r, actorId(auth));
    }

    @DeleteMapping("/question-sets/{sid}") @ResponseStatus(HttpStatus.NO_CONTENT) @PreAuthorize(ADMIN)
    public void deleteQuestionSet(@PathVariable Long sid) { questionnaires.delete(sid); }

    // ── Page Profils ──
    @GetMapping("/active-profiles") @PreAuthorize(READ)
    public List<InternProfileRowDto> activeProfiles(@RequestParam(required = false) String search,
            @RequestParam(required = false) String department, @RequestParam(required = false) List<Long> pays) {
        return queries.activeProfiles(search, department, pays);
    }

    // ── Encadrant (aucune permission : l'affectation au stage suffit) ──
    @GetMapping("/my-interns/{internshipId}/meetings")
    public List<MeetingDto> myMeetings(@PathVariable Long internshipId, Authentication auth) {
        return meetings.myMeetings(internshipId, actorId(auth));
    }

    @PostMapping("/my-meetings/{mid}/postpone")
    public List<MeetingDto> postpone(@PathVariable Long mid, @RequestBody(required = false) PostponeRequest r, Authentication auth) {
        Long me = actorId(auth);
        return meetings.myMeetings(meetings.postpone(mid, r, me), me);
    }

    @PostMapping("/my-meetings/{mid}/feedback")
    public List<MeetingDto> feedback(@PathVariable Long mid, @RequestBody(required = false) FeedbackRequest r, Authentication auth) {
        Long me = actorId(auth);
        return meetings.myMeetings(meetings.feedback(mid, r, me), me);
    }

    @GetMapping("/my-meetings/{mid}/questionnaire")
    public QuestionnaireDto myQuestionnaire(@PathVariable Long mid, Authentication auth) {
        return meetings.myQuestionnaire(mid, actorId(auth));
    }

    @GetMapping("/my-meetings/calendar")
    public List<MeetingCalendarItemDto> myCalendar(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, Authentication auth) {
        return meetings.calendar(actorId(auth), from, to);
    }
```
(`/my-meetings/calendar` ne peut pas entrer en conflit avec `/my-meetings/{mid}/…` : chemins de longueurs différentes.)

- [ ] **Step 2 : Compiler, tests du module, suite complète**

```bash
cd /c/Temp/rh-stg
./mvnw -q -DskipTests compile
./mvnw -q test -Dtest='Intern*Test,Internship*Test,Meeting*Test,Questionnaire*Test,HrSettingServiceTest,SupervisorInternServiceTest,GraphCalendarServiceTest,CandidateInterviewServiceTest'
./mvnw test 2>&1 | tail -60 > /c/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad/stg11-full.txt
grep -E "Tests run:|FAIL|ERROR\]" /c/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad/stg11-full.txt | tail -30
```
Expected : tests du module verts ; suite complète = les 18 échecs préexistants seulement (mêmes classes que dans `$S/stg-full2.txt`),
`Tests run` = 657 + les nouveaux tests. Toute nouvelle classe en échec est à corriger ici.

- [ ] **Step 3 : Commit**

```bash
git add src/main/java/com/daf360/rh/controller/InternshipController.java
git commit -m "feat(internships): API V1.1 - reunions de suivi (RH et encadrant), questionnaires, cloture avec questionnaire RH, calendrier, stagiaires dans Profils

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
git status --short
```
`git status --short` ne doit plus rien montrer sous `src/`.

---


## Task 9 : rh-frontend — modèle, service, droits, menu réduit, création avec documents

**Files:** Modify `modules/internships/internship.model.ts`, `internship.service.ts`, `internship-access.ts`, `internships.routes.ts`,
`form/intern-new-page.component.ts`, `dossier/intern-dossier.component.ts`, `layout/hr-shell.component.ts`,
`shared/permission-labels.const.ts`, `shared/guide/guide-pages.ts`, `public/assets/i18n/{fr,en}.json` ; Create
`form/pending-documents.ts`, `form/pending-documents.spec.ts`, `form/pending-documents-block.component.ts`.

- [ ] **Step 1 : Modèle** (`internship.model.ts`, miroir exact des DTO Java des Tasks 3 à 7)

```ts
export type InternshipEvent =
  | 'CREATED' | 'INTERN_UPDATED' | 'INTERNSHIP_CREATED' | 'UPDATED' | 'STATUS_MANUAL' | 'STATUS_MANUAL_REMOVED'
  | 'CLOSED' | 'REOPENED' | 'END_DATE_SET' | 'HR_APPRAISAL' | 'SUPERVISOR_APPRAISAL' | 'ARCHIVED' | 'UNARCHIVED'
  | 'DOCUMENT_ADDED' | 'DOCUMENT_DELETED'
  | 'MEETINGS_PLANNED' | 'MEETING_ADDED' | 'MEETING_CANCELLED' | 'MEETING_POSTPONED' | 'MEETING_FEEDBACK' | 'HR_QUESTIONNAIRE';

// ── Réunions de suivi (V1.1) ──
export type MeetingStatus = 'PLANNED' | 'POSTPONED' | 'DONE' | 'CANCELLED';
export type MeetingSyncStatus = 'PENDING' | 'OK' | 'FAILED' | 'DISABLED';
export type MeetingFrequency = 'WEEKLY' | 'BIWEEKLY' | 'MONTHLY' | 'CUSTOM';
export const MEETING_FREQUENCIES: MeetingFrequency[] = ['WEEKLY', 'BIWEEKLY', 'MONTHLY', 'CUSTOM'];

/** `MeetingDto` — instants ISO avec décalage ; `postponeLimit` = borne EXCLUSIVE du report (si `upcoming`). */
export interface InternshipMeeting {
  id: number; internshipId: number; seq: number; startAt: string; endAt: string; durationMinutes: number;
  isFinal: boolean; status: MeetingStatus; organizerUserId: number; organizerName: string | null; joinUrl: string | null;
  syncStatus: MeetingSyncStatus; syncError: string | null;
  postponedFrom: string | null; postponeReason: string | null; postponedByName: string | null; postponedAt: string | null;
  cancelReason: string | null; cancelledByName: string | null; cancelledAt: string | null;
  feedbackText: string | null; feedbackByName: string | null; feedbackAt: string | null;
  reminderCount: number; lastReminderAt: string | null;
  upcoming: boolean; feedbackDue: boolean; postponeLimit: string | null; timeZone: string;
}
export interface PlanMeetingsPayload {
  frequency: MeetingFrequency; firstStartAt: string | null; durationMinutes: number; customStarts: string[] | null;
}
export interface AddMeetingPayload { startAt: string; durationMinutes: number; }

// ── Questionnaires (V1.1) ──
export type QuestionAudience = 'SUPERVISOR' | 'HR';
export type QuestionKind = 'TEXT' | 'RATING_1_5' | 'YES_NO' | 'CHOICE';
export const QUESTION_KINDS: QuestionKind[] = ['TEXT', 'RATING_1_5', 'YES_NO', 'CHOICE'];
export interface Question { id: number; order: number; label: string; kind: QuestionKind; choices: string[]; required: boolean; }
/** `setId` null = aucun questionnaire applicable (rien à remplir). */
export interface Questionnaire { setId: number | null; label: string | null; audience: QuestionAudience; questions: Question[]; }
export interface AnswerPayload { questionId: number; text: string | null; number: number | null; }
export interface Answer {
  questionId: number | null; questionLabel: string; kind: QuestionKind; order: number; text: string | null;
  number: number | null; meetingId: number | null; answeredByName: string | null; answeredAt: string;
}
export interface InternshipQuestionnaires { supervisor: Answer[]; hr: Answer[]; }
export interface QuestionPayload { label: string; kind: QuestionKind; choices: string[] | null; required: boolean; }
export interface QuestionSetPayload {
  audience: QuestionAudience; typeId: number | null; departmentId: number | null; label: string; active: boolean;
  questions: QuestionPayload[];
}
export interface QuestionSet extends Omit<QuestionSetPayload, 'questions'> {
  id: number; typeLabel: string | null; departmentLabel: string | null; questions: Question[];
  updatedByName: string | null; updatedAt: string | null;
}

// ── Page Profils (V1.1) ──
export interface InternProfileRow {
  internId: number; matricule: string; firstName: string; lastName: string; paysId: number | null; paysLabel: string | null;
  departmentLabel: string | null; supervisorName: string | null; internshipId: number; reference: string;
  startDate: string; endDate: string; effectiveEndDate: string;
}
```

- [ ] **Step 2 : Service** (`internship.service.ts`, mêmes conventions que l'existant, `this.base` = `/api/hr/internships`)

```ts
  // ── Réunions de suivi ──
  meetings(internshipId: number): Observable<InternshipMeeting[]> {
    return this.http.get<InternshipMeeting[]>(`${this.base}/internships/${internshipId}/meetings`);
  }
  planMeetings(internshipId: number, p: PlanMeetingsPayload): Observable<InternshipMeeting[]> {
    return this.http.post<InternshipMeeting[]>(`${this.base}/internships/${internshipId}/meetings/plan`, p);
  }
  addMeeting(internshipId: number, p: AddMeetingPayload): Observable<InternshipMeeting[]> {
    return this.http.post<InternshipMeeting[]>(`${this.base}/internships/${internshipId}/meetings`, p);
  }
  cancelMeeting(meetingId: number, reason: string | null): Observable<InternshipMeeting[]> {
    return this.http.post<InternshipMeeting[]>(`${this.base}/meetings/${meetingId}/cancel`, { reason });
  }
  resyncMeeting(meetingId: number): Observable<InternshipMeeting[]> {
    return this.http.post<InternshipMeeting[]>(`${this.base}/meetings/${meetingId}/resync`, {});
  }
  // ── Questionnaires ──
  questionnaires(internshipId: number): Observable<InternshipQuestionnaires> {
    return this.http.get<InternshipQuestionnaires>(`${this.base}/internships/${internshipId}/questionnaires`);
  }
  hrQuestionnaire(internshipId: number): Observable<Questionnaire> {
    return this.http.get<Questionnaire>(`${this.base}/internships/${internshipId}/hr-questionnaire`);
  }
  questionSets(): Observable<QuestionSet[]> { return this.http.get<QuestionSet[]>(`${this.base}/question-sets`); }
  createQuestionSet(p: QuestionSetPayload): Observable<QuestionSet> { return this.http.post<QuestionSet>(`${this.base}/question-sets`, p); }
  updateQuestionSet(id: number, p: QuestionSetPayload): Observable<QuestionSet> {
    return this.http.put<QuestionSet>(`${this.base}/question-sets/${id}`, p);
  }
  deleteQuestionSet(id: number): Observable<void> { return this.http.delete<void>(`${this.base}/question-sets/${id}`); }
  // ── Page Profils ──
  activeProfiles(f: { search?: string; department?: string; pays?: string }): Observable<InternProfileRow[]> {
    return this.http.get<InternProfileRow[]>(`${this.base}/active-profiles`, { params: toParams(f) });
  }
```
  et `close(id: number, answers: AnswerPayload[] = [])` envoie `{ answers }` au lieu de `{}`. (`toParams` existant ignore les valeurs vides ;
  sinon construire un `HttpParams` à la main.)

- [ ] **Step 3 : Droits** (`internship-access.ts`) — `INTERN_PERMS.MEETINGS = 'RH_MANAGE_INTERN_MEETINGS'` (donc dans `INTERNS_PAGE`, la lecture),
  `export const INTERNS_MEETINGS: string[] = [INTERN_PERMS.MEETINGS];`. Dans `internshipActions` : `close` reste
  `manage && !s.manualStatus && !s.closed` (le dialogue de clôture remplace la confirmation intégrée, Task 10). Nouvelle fonction :

```ts
/** Planifier / ajouter / annuler des réunions : droit dédié, dossier non archivé, stage ni annulé ni clôturé. */
export function canManageMeetings(s: Pick<Internship, 'manualStatus' | 'closed'>, archived: boolean,
                                  has: (code: string) => boolean): boolean {
  return !archived && has(INTERN_PERMS.MEETINGS) && s.manualStatus !== 'CANCELLED' && !s.closed;
}
```
  `permission-labels.const.ts` : `RH_MANAGE_INTERN_MEETINGS: 'Gérer les réunions de suivi des stagiaires',`.

- [ ] **Step 4 : Menu et routes (design §4)** —
  `layout/hr-shell.component.ts`, groupe `internships` : ne garder que `internships-list` (« Liste des stagiaires ») et
  `internships-documents` (« Documents et conventions ») ; retirer `internships-dashboard`, `internships-new`, `internships-planning` ;
  commentaire : « V1.1 : tableau de bord, nouveau dossier et planning retirés du menu ; « Ajouter un stagiaire » de la liste ouvre
  toujours le formulaire ». `internships.routes.ts` :

```ts
export const INTERNSHIPS_ROUTES: Routes = [
  // V1.1 : l'entrée du groupe ouvre la liste ; tableau de bord et planning ne sont plus routés (composants conservés).
  { path: '', pathMatch: 'full', redirectTo: 'stagiaires' },
  { path: 'stagiaires', pathMatch: 'full', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./list/interns-list.component').then(m => m.InternsListComponent) },
  { path: 'stagiaires/nouveau', canActivate: [permissionGuard], data: { permissions: INTERNS_MANAGE },
    loadComponent: () => import('./form/intern-new-page.component').then(m => m.InternNewPageComponent) },
  { path: 'stagiaires/:id', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./dossier/intern-dossier.component').then(m => m.InternDossierComponent) },
  { path: 'documents', canActivate: [permissionGuard], data: { permissions: INTERNS_PAGE },
    loadComponent: () => import('./documents/intern-documents-page.component').then(m => m.InternDocumentsPageComponent) },
];
```
  `guide-pages.ts` : retirer l'entrée `internships-planning` ; l'entrée `internships` (route `stages`, redirigée) et `internships-new`
  restent ; commentaire « le tableau de bord n'est plus routé ». Les dossiers `dashboard/` et `planning/` restent dans le dépôt, non
  référencés (`planning-timeline.spec.ts` continue de passer).

- [ ] **Step 5 : Documents en attente — logique pure + spec** (`form/pending-documents.ts`)

```ts
import { acceptedDocument, DOCUMENT_MAX_BYTES, FormError } from '../internship-display';

/** Un fichier choisi dans le formulaire de création, envoyé APRÈS la création du dossier (design V1.1 §2). */
export interface PendingDocument { key: number; file: File; typeId: number | null; }

/** Contrôles avant création (mêmes règles et mêmes messages que le serveur) : type obligatoire, extension, 10 Mo. */
export function pendingDocErrors(rows: { name: string; size: number; typeId: number | null }[]): FormError[] {
  const errors: FormError[] = [];
  rows.forEach(r => {
    if (!r.typeId) errors.push({ key: 'INTERNSHIPS.NEW.DOC_TYPE_REQUIRED', params: { field: r.name } });
    if (!acceptedDocument(r.name)) errors.push({ key: 'INTERNSHIPS.NEW.DOC_FORMAT', params: { field: r.name } });
    if (r.size > DOCUMENT_MAX_BYTES) errors.push({ key: 'INTERNSHIPS.NEW.DOC_TOO_BIG', params: { field: r.name } });
  });
  return errors;
}
```
  `pending-documents.spec.ts` : `cv.pdf` 1 Ko typé → aucune erreur ; sans type → `DOC_TYPE_REQUIRED` ; `setup.exe` → `DOC_FORMAT` ;
  11 Mo → `DOC_TOO_BIG` ; deux lignes fautives → deux erreurs, chacune avec son nom de fichier.

- [ ] **Step 6 : Bloc « Documents » de la création** — `rh-pending-documents-block` (standalone, OnPush) : `input value: PendingDocument[]`,
  `output valueChange` ; bouton « Ajouter des fichiers » (`<input type="file" multiple [accept]="DOCUMENT_ACCEPT">` caché) ; une ligne par
  fichier : nom, taille (`formatSize`), `daf-select` du type (`ConfigurableListService.getListValues('INTERN_DOCUMENT_TYPE')`, obligatoire),
  bouton Retirer ; aide « PDF, JPG, PNG, DOC, DOCX — 10 Mo au plus ; un type par fichier ; envoyés après la création du dossier ». Même
  apparence que le tableau du panneau documents du dossier (`rh-intern-documents-panel`).

- [ ] **Step 7 : Page « Nouveau dossier stagiaire »** (`intern-new-page.component.ts`) — 4ᵉ `rh-section-card`
  `[title]="'INTERNSHIPS.FORM.BLOCK_D' | translate" icon="folder_open"` avec `<rh-pending-documents-block [value]="documents()"
  (valueChange)="documents.set($event)" />` ; `readonly documents = signal<PendingDocument[]>([])` ; `errors` ajoute
  `...pendingDocErrors(this.documents().map(d => ({ name: d.file.name, size: d.file.size, typeId: d.typeId })))`. À la création :

```ts
      next: dossier => {
        const internshipId = dossier.internships[0]?.id ?? null;
        const docs = this.documents();
        if (!docs.length) return this.done(dossier, []);
        from(docs).pipe(
          concatMap(d => this.svc.upload(dossier.id, d.file, d.typeId!, internshipId).pipe(
            map(() => null as string | null),
            catchError(() => of(d.file.name)))),          // un échec n'annule pas le dossier
          toArray(),
        ).subscribe(results => this.done(dossier, results.filter((n): n is string => !!n)));
      },
```
```ts
  private done(dossier: InternDossier, failed: string[]): void {
    this.submitting.set(false);
    this.notify.success(this.translate.instant('INTERNSHIPS.TOAST.CREATED', { matricule: dossier.matricule }));
    void this.router.navigate(dossierLink(dossier.id), { state: { uploadFailures: failed } });
  }
```
  `intern-dossier.component.ts` : `readonly uploadFailures = signal<string[]>(
  (inject(Router).getCurrentNavigation()?.extras.state?.['uploadFailures'] as string[] | undefined) ?? [])` lu dans le constructeur ;
  bandeau d'avertissement en tête du dossier (`INTERNSHIPS.DOSSIER.UPLOAD_FAILED` avec la liste) + bouton fermer.

- [ ] **Step 8 : i18n FR / EN** (`public/assets/i18n/fr.json`, `en.json`, sous les clés existantes `INTERNSHIPS`, `NAV`, `PERMISSIONS` s'il y en a) :
  `INTERNSHIPS.FORM.BLOCK_D` (« Documents »), `INTERNSHIPS.NEW.DOCS_ADD` (« Ajouter des fichiers »), `DOCS_HINT`, `DOC_TYPE_REQUIRED`
  (« {{field}} : type de document obligatoire »), `DOC_FORMAT`, `DOC_TOO_BIG`, `DOCS_EMPTY` (« Aucun fichier — vous pourrez en ajouter depuis
  le dossier »), `INTERNSHIPS.DOSSIER.UPLOAD_FAILED` (« Dossier créé, mais ces fichiers n'ont pas été envoyés : {{files}}. Ajoutez-les depuis
  le bloc Documents. »), `INTERNSHIPS.HISTORY.EVENT.{MEETINGS_PLANNED, MEETING_ADDED, MEETING_CANCELLED, MEETING_POSTPONED, MEETING_FEEDBACK,
  HR_QUESTIONNAIRE}` (suivre le chemin réel des libellés d'événements V1). Les clés `NAV.INTERNSHIPS_DASHBOARD / _NEW / _PLANNING` restent
  (le guide `internships-new` et les composants conservés les utilisent).

- [ ] **Step 9 : Tests unitaires** (pas de commit : commit unique du front en fin de Task 11)

```bash
cd /c/Temp/rhf-stg
npx ng test --watch=false --include='src/app/modules/internships/**/*.spec.ts' 2>&1 | tail -15
```
Expected : specs V1 + `pending-documents.spec.ts` vertes.

---

## Task 10 : rh-frontend — réunions de suivi, dialogue de clôture, questionnaires du dossier

**Files:** Create `modules/internships/meetings/{meeting-schedule.ts, meeting-schedule.spec.ts, internship-meetings.component.ts,
meeting-plan-modal.component.ts}`, `modules/internships/questionnaires/{questionnaire-validation.ts, questionnaire-validation.spec.ts,
questionnaire-form.component.ts, questionnaire-answers.component.ts}`, `modules/internships/dossier/close-internship-dialog.component.ts` ;
Modify `dossier/internship-card.component.ts`, `dossier/intern-dossier.component.{ts,html}`, i18n.

- [ ] **Step 1 : Aperçu des dates — logique pure + spec** (`meetings/meeting-schedule.ts`)

```ts
import type { BadgeVariant } from '@khalilrebhiitec/daf360';
import { InternshipMeeting, MeetingFrequency, MeetingStatus, MeetingSyncStatus } from '../internship.model';

export const MAX_MEETINGS = 60;
export const DURATION_OPTIONS = [15, 30, 45, 60, 90, 120, 180];

export const MEETING_STATUS_VARIANTS: Record<MeetingStatus, BadgeVariant> = {
  PLANNED: 'info', POSTPONED: 'warning', DONE: 'success', CANCELLED: 'neutral',
};
export const SYNC_VARIANTS: Record<MeetingSyncStatus, BadgeVariant> = {
  OK: 'success', PENDING: 'info', FAILED: 'danger', DISABLED: 'neutral',
};

/** Même jour du mois que `first`, dernier jour du mois s'il n'existe pas ; heure murale conservée. */
export function addMonthsClamped(first: Date, k: number): Date {
  const y = first.getFullYear(), m = first.getMonth() + k;
  const last = new Date(y, m + 1, 0).getDate();
  return new Date(y, m, Math.min(first.getDate(), last), first.getHours(), first.getMinutes());
}

function dayKey(d: Date): number { return d.getFullYear() * 10000 + (d.getMonth() + 1) * 100 + d.getDate(); }

/**
 * Aperçu des réunions d'une planification — même règle que MeetingSchedule.java (WEEKLY +7 j, BIWEEKLY +14 j,
 * MONTHLY depuis la 1ʳᵉ date, CUSTOM trié sans doublon ; jusqu'au jour `until` inclus). Calculé en heure du
 * navigateur : le serveur refait le calcul dans le fuseau du pays et fait foi. Au-delà de MAX_MEETINGS + 1 on s'arrête.
 */
export function previewSchedule(freq: MeetingFrequency, first: Date | null, until: Date, custom: Date[] = []): Date[] {
  if (freq === 'CUSTOM') {
    const seen = new Set<number>();
    return [...custom].filter(d => !seen.has(d.getTime()) && !!seen.add(d.getTime())).sort((a, b) => a.getTime() - b.getTime());
  }
  if (!first) return [];
  const out: Date[] = [];
  for (let k = 0; out.length <= MAX_MEETINGS; k++) {
    const d = freq === 'MONTHLY' ? addMonthsClamped(first, k)
      : new Date(first.getFullYear(), first.getMonth(), first.getDate() + k * (freq === 'WEEKLY' ? 7 : 14),
                 first.getHours(), first.getMinutes());
    if (dayKey(d) > dayKey(until)) break;
    out.push(d);
  }
  return out;
}

/** Libellé i18n d'une réunion : « Réunion de clôture » ou « Réunion n° {{n}} ». */
export function meetingLabelKey(m: Pick<InternshipMeeting, 'isFinal'>): string {
  return m.isFinal ? 'INTERNSHIPS.MEETINGS.FINAL' : 'INTERNSHIPS.MEETINGS.NUMBER';
}
```
  `meeting-schedule.spec.ts` : WEEKLY du lundi 4/01/2027 10:00 au 1/02 → 5 dates à 10:00 ; BIWEEKLY → 3 ; MONTHLY du 31/01 au 31/05 →
  31/01, 28/02, 31/03, 30/04, 31/05 ; CUSTOM `[b, a, a]` → `[a, b]` triés sans doublon ; WEEKLY sur deux ans → 61 éléments (l'écran
  affiche alors « 60 réunions au plus ») ; `first` null → `[]`.

- [ ] **Step 2 : Questionnaire — logique pure + spec** (`questionnaires/questionnaire-validation.ts`)

```ts
import { AnswerPayload, Question } from '../internship.model';

export interface AnswerDraft { questionId: number; text: string | null; number: number | null; }

export function emptyAnswers(questions: Question[]): AnswerDraft[] {
  return questions.map(q => ({ questionId: q.id, text: null, number: null }));
}

function filled(q: Question, a: AnswerDraft | undefined): boolean {
  if (!a) return false;
  return q.kind === 'TEXT' || q.kind === 'CHOICE' ? !!a.text?.trim() : a.number !== null && a.number !== undefined;
}

/** Libellés des questions obligatoires sans réponse — même règle que QuestionnaireRules.java. */
export function missingRequired(questions: Question[], answers: AnswerDraft[]): string[] {
  const byId = new Map(answers.map(a => [a.questionId, a]));
  return questions.filter(q => q.required && !filled(q, byId.get(q.id))).map(q => q.label);
}

/** Réponses à envoyer : textes nettoyés, réponses vides retirées. */
export function toPayload(questions: Question[], answers: AnswerDraft[]): AnswerPayload[] {
  const byId = new Map(answers.map(a => [a.questionId, a]));
  return questions.filter(q => filled(q, byId.get(q.id))).map(q => {
    const a = byId.get(q.id)!;
    return q.kind === 'TEXT' || q.kind === 'CHOICE'
      ? { questionId: q.id, text: a.text!.trim(), number: null }
      : { questionId: q.id, text: null, number: a.number };
  });
}
```
  `questionnaire-validation.spec.ts` : obligatoires manquants listés par libellé (texte blanc = vide) ; note 0 pour un YES_NO = remplie ;
  `toPayload` nettoie et retire les vides ; aucun questionnaire → `[]`.

- [ ] **Step 3 : Formulaire de questionnaire** — `rh-questionnaire-form` (standalone, OnPush) : `input questions: Question[]`,
  `input value: AnswerDraft[]`, `output valueChange`, `input showErrors: boolean`. Par question (ordre `order`) : libellé + « * » si
  obligatoire ; TEXT : `textarea` (≤ 2000, compteur) ; RATING_1_5 : 5 boutons-pastilles 1..5 (`aria-pressed`) ; YES_NO : deux boutons
  Oui (1) / Non (0) ; CHOICE : `daf-select` des `choices`. Erreur sous une question obligatoire vide quand `showErrors`.

- [ ] **Step 4 : Dialogue de clôture** — `rh-close-internship-dialog` (`app-daf-modal`) : `input internship: Internship | null`
  (ouvert si non nul), `output done(InternDossier)`, `output closed()`. À l'ouverture : `svc.hrQuestionnaire(id)` ; texte
  « Le stage passera au statut Terminé ; les réunions de suivi futures seront annulées (Teams compris). » ; si `setId` : titre du
  questionnaire + `rh-questionnaire-form` ; sinon « Aucun questionnaire RH pour ce type de stage et ce département ». Bouton
  « Clôturer » : si `missingRequired(...)` non vide → `showErrors` et rien d'envoyé ; sinon `svc.close(id, toPayload(...))` → toast
  `INTERNSHIPS.TOAST.CLOSED` → `done(dossier)` ; erreur serveur → bandeau `errorMessage(err)`.

- [ ] **Step 5 : Réponses des questionnaires** — `rh-questionnaire-answers` : `input internshipId: number` ; charge
  `svc.questionnaires(id)` ; deux sous-blocs « Questionnaire de clôture de l'encadrant » et « Questionnaire RH » (masqués si vides) ;
  une ligne par réponse : libellé, valeur (TEXT / CHOICE : texte ; RATING : « 4 / 5 » ; YES_NO : Oui / Non), « par X, le … ».
  Exposer `reload()` (appelé après une clôture).

- [ ] **Step 6 : Modale de planification** — `rh-meeting-plan-modal` (`app-daf-modal`) : `input mode: 'plan' | 'add' | null`
  (ouverte si non nul), `input internship: Internship`, `input meetings: InternshipMeeting[]`, `output saved(InternshipMeeting[])`,
  `output closed()`.
  - **plan** : Fréquence (`daf-select` des 4 `MEETING_FREQUENCIES`, libellés `INTERNSHIPS.MEETINGS.FREQ.*`) ; pour WEEKLY / BIWEEKLY / MONTHLY :
    Date de la 1ʳᵉ réunion (`daf-multi-date-picker` en mode simple, comme `internship-fields`) + Heure (`daf-time-picker`,
    `{ maxHours: 23, minuteStep: 15, display: 'clock' }` — adapter au nom réel de l'option d'affichage) ; pour CUSTOM : liste de lignes
    date + heure (ajouter / retirer) ; Durée (`daf-select` sur `DURATION_OPTIONS`, défaut 60, suffixe « min »). Aperçu :
    `previewSchedule(freq, first, parseIsoDate(internship.effectiveEndDate), custom)` → « n réunion(s) du … au … ; la dernière est la
    réunion de clôture » (liste repliable des dates) ; erreurs côté écran : aucune date, > 60, une date passée, avant le début ou après
    la fin du stage. Si des réunions futures existent (`meetings.some(m => m.upcoming)`) : avertissement « Les n réunions à venir
    seront annulées et remplacées (invitations Teams annulées) ». Envoi : `firstStartAt = toIso(date, heure)` (instant local du
    navigateur → `toISOString()`), `customStarts` idem → `svc.planMeetings` → `saved(list)` + toast `INTERNSHIPS.MEETINGS.PLANNED`.
  - **add** : Date + Heure + Durée → `svc.addMeeting` → `saved(list)` + toast `INTERNSHIPS.MEETINGS.ADDED`.
  - Rappel sous le formulaire : « Contactez l'encadrant avant de planifier : les réunions sont figées une fois planifiées (il peut
    seulement reporter une réunion avant la suivante). Vous êtes l'organisateur Teams ; l'encadrant est invité. »

- [ ] **Step 7 : Bloc « Réunions de suivi »** — `rh-internship-meetings` : `input internship: Internship`, `input archived: boolean` ;
  `meetings = signal<InternshipMeeting[]>([])` chargé par `svc.meetings(id)` à l'init (et quand l'id change) ; `canManage =
  canManageMeetings(internship, archived, has)`. En-tête : titre « Réunions de suivi », compteur, boutons (si `canManage`)
  « Planifier » (aucune réunion non annulée) ou « Replanifier » + « Ajouter une réunion ». Sans réunion : « Aucune réunion de suivi
  planifiée ». Une ligne par réunion (ordre chronologique, annulées grisées) :
  - libellé (`meetingLabelKey`, badge « Clôture » si `isFinal`), date + heure locales (`localeDateTime`), durée ;
  - badge statut (`MEETING_STATUS_VARIANTS`, libellés `INTERNSHIPS.MEETINGS.STATUS.*`) ;
  - lien Teams « Rejoindre » (`<a [href]="joinUrl" target="_blank" rel="noopener">`) si `joinUrl` et non annulée ;
  - badge synchro (`SYNC_VARIANTS`, libellés `INTERNSHIPS.MEETINGS.SYNC.*`, info-bulle `syncError`) + bouton « Réessayer la
    synchronisation » si `FAILED` ou `PENDING` et `canManage` → `svc.resyncMeeting` ;
  - report : « Reportée du {{from}} — {{reason}} (par X) » si `postponedFrom` ;
  - retour : texte du retour (par X, le …) ; sinon si `feedbackDue` : badge « Retour attendu » + « {{n}} relance(s) » ;
  - annulation : « Annulée le … par X — motif » ;
  - action « Annuler » si `canManage && m.upcoming` : confirmation intégrée avec motif facultatif (≤ 900) → `svc.cancelMeeting` ;
    message serveur affiché tel quel (ex. réunion de clôture non annulable).
  Toute réponse de liste remplace `meetings`. Erreurs : `errorMessage(err)` en bandeau du bloc.

- [ ] **Step 8 : Carte et dossier** — `rh-internship-card` : sous les appréciations, `<rh-internship-meetings [internship]="s"
  [archived]="archived()" />` puis `<rh-questionnaire-answers [internshipId]="s.id" />`. `intern-dossier.component.ts` : l'action
  `close` n'utilise plus `cardConfirm` mais `closing = signal<Internship | null>(null)` (le type de `cardConfirm` devient
  `'resume' | 'reopen'`) ; `<rh-close-internship-dialog [internship]="closing()" (closed)="closing.set(null)" (done)="onClosed($event)" />`
  dans le HTML ; `onClosed` remplace le dossier par la réponse et ferme le dialogue. L'entrée `confirming` de la carte devient
  `'resume' | 'reopen' | null` (la clé `INTERNSHIPS.ACTIONS.CONFIRM_CLOSE` n'est plus utilisée).

- [ ] **Step 9 : i18n FR / EN** — `INTERNSHIPS.MEETINGS.*` : TITLE (« Réunions de suivi »), EMPTY, PLAN (« Planifier »), REPLAN, ADD
  (« Ajouter une réunion »), PLAN_TITLE, ADD_TITLE, FREQUENCY, FREQ.{WEEKLY « Chaque semaine », BIWEEKLY « Toutes les deux semaines »,
  MONTHLY « Chaque mois », CUSTOM « Dates libres »}, FIRST_DATE, TIME, DURATION, MINUTES, CUSTOM_ADD, PREVIEW (« {{n}} réunion(s) du
  {{from}} au {{to}} ; la dernière est la réunion de clôture »), TOO_MANY, IN_PAST, BEFORE_START, AFTER_END, NO_DATE, REPLACE_WARNING,
  ORGANIZER_HINT, NUMBER (« Réunion n° {{n}} »), FINAL (« Réunion de clôture »), FINAL_BADGE (« Clôture »), JOIN (« Rejoindre »),
  STATUS.{PLANNED « Planifiée », POSTPONED « Reportée », DONE « Terminée », CANCELLED « Annulée »}, SYNC.{OK « Synchronisée Teams »,
  PENDING « Synchronisation en attente », FAILED « Échec de synchronisation », DISABLED « Teams non configuré »}, RESYNC (« Réessayer la
  synchronisation »), POSTPONED_FROM, FEEDBACK, FEEDBACK_DUE (« Retour attendu »), REMINDERS (« {{n}} relance(s) »), CANCELLED_BY, CANCEL,
  CANCEL_REASON, CANCEL_CONFIRM, PLANNED (toast), ADDED, CANCELLED_TOAST, RESYNCED ;
  `INTERNSHIPS.CLOSE_DIALOG.*` : TITLE, TEXT, NO_QUESTIONNAIRE, SUBMIT ; `INTERNSHIPS.QUESTIONNAIRES.*` : TITLE, SUPERVISOR, HR, YES, NO,
  RATING (« {{n}} / 5 »), REQUIRED, MISSING (« Réponse obligatoire »), BY.

- [ ] **Step 10 : Tests unitaires et build partiel**

```bash
cd /c/Temp/rhf-stg
npx ng test --watch=false --include='src/app/modules/internships/**/*.spec.ts' 2>&1 | tail -15
npx ng build --configuration development 2>&1 | grep -E "ERROR|error TS" | head
```
Expected : specs vertes (dont `meeting-schedule.spec.ts`, `questionnaire-validation.spec.ts`) ; build sans erreur.

---

## Task 11 : rh-frontend — administration des questionnaires, stagiaires dans « Profils », guide ; commit

**Files:** Create `modules/admin/intern-question-sets-admin.component.ts`, `modules/profiles/sections/profiles-interns-section.component.ts` ;
Modify `modules/admin/internship-settings-admin.component.ts`, `modules/profiles/profile-list.component.{ts,html}`,
`shared/guide/help-content.ts`, i18n.

- [ ] **Step 1 : Administration des questionnaires** — `app-intern-question-sets-admin` (gaté `ADMIN_LISTS` comme la carte « Stages »),
  inséré dans `internship-settings-admin.component.ts` sous la section de l'horizon (texte de l'horizon complété : « utilisé par le
  tableau de bord des stages, actuellement masqué »). Contenu :
  - deux sections « Questionnaires encadrant (réunion de clôture) » et « Questionnaires RH (clôture du stage) » ; tableau par section :
    Libellé, Type de stage (`typeLabel` ou « Tous les types »), Département (`departmentLabel` ou « Tous les départements »), Questions
    (nombre), Actif (badge), actions Modifier / Supprimer (confirmation intégrée : « Les réponses déjà données sont conservées ») ;
  - bouton « Nouveau questionnaire » par section ; aide : « Le questionnaire appliqué est le plus précis : type + département, puis type,
    puis département, puis « tous ». Un seul questionnaire actif par combinaison. » ;
  - éditeur (`app-daf-modal`, taille large) : Public (fixé par la section), Libellé*, Type de stage (`daf-select` :
    `getListValues('INTERNSHIP_TYPE')` + option vide « Tous les types »), Département (`daf-select` searchable : `ref.getDepartments()`
    sans pays = tout le périmètre, libellé « Département — Pays » via `svc.refPays`/le libellé renvoyé ; option vide « Tous les
    départements »), Actif (`daf-toggle`), Questions : une ligne par question — Libellé*, Type (`daf-select` sur `QUESTION_KINDS`,
    libellés `INTERNSHIPS.ADMIN.QUESTION_SETS.KIND.*`), Obligatoire (`daf-toggle`), Choix (si CHOICE : une `textarea`, un choix par ligne,
    2 à 20), Monter / Descendre / Retirer ; « Ajouter une question » ; contrôles côté écran identiques au serveur (libellé ≤ 255,
    1 à 50 questions, libellé de question ≤ 500, choix) ; Enregistrer → `createQuestionSet` / `updateQuestionSet` ; 409 affiché
    (`errorMessage`) ;
  - rechargement de la liste après chaque écriture.

- [ ] **Step 2 : Section « Stagiaires en cours » de la page Profils** — `rh-profiles-interns-section` (standalone, OnPush) :
  `input search: string`, `input department: string | undefined`, `input pays: string | undefined` ; charge
  `InternshipService.activeProfiles({ search, department, pays })` (`toObservable` + `debounceTime(300)` + `switchMap`, échec = section
  vide sans bandeau) ; rendu si la liste n'est pas vide : en-tête repliable « Stagiaires en cours ({{n}}) » ; grille de cartes (même
  gabarit visuel que `rh-profile-grid-card`, en plus compact) : Prénom Nom, `daf-badge` « Stagiaire » (variant `info`), matricule
  `STG-…`, département, pays (si plusieurs pays), « Encadrant : X », période (`startDate` → `effectiveEndDate`) ; clic (et Entrée) →
  `router.navigate(dossierLink(internId))`.
  `profile-list.component.ts` :

```ts
  /** V1.1 : stagiaires En cours visibles avec un code de lecture stages (InternshipController /active-profiles). */
  readonly canSeeInterns = computed(() => this.userStore.permissions().some(p => INTERNS_PAGE.includes(p)));
  /** Filtres sans objet pour un stagiaire (statut, grade, contrat, embauche) : la section se masque, comme le serveur
   *  écarte les utilisateurs sans profil dès qu'un de ces filtres est posé. */
  readonly internsApplicable = computed(() => {
    const f = this.filters();
    return this.canSeeInterns() && !f.status && !f.grade && !f.contract && !f.hireDate;
  });
```
  (injecter `UserStore` si la classe ne l'a pas déjà ; nom réel du filtre « période d'embauche » : `hireDate` dans `queryParams()`.)
  `profile-list.component.html` : juste après la `daf-search-toolbar` et le bandeau d'erreur, avant `@if (isGrid())` :

```html
  @if (internsApplicable()) {
    <rh-profiles-interns-section
      [search]="searchText()" [department]="filters().department" [pays]="paysParam()" />
  }
```

- [ ] **Step 3 : Aide** — `help-content.ts`, onglet « Stages » : retirer les entrées sur le tableau de bord et le planning ; ajouter :
  numérotation `STG-TN-2026-001` / `ST-TN-2026-001` (par pays et par année) ; documents dès la création ; réunions de suivi (le RH
  contacte l'encadrant puis planifie, réunions figées, Teams, l'encadrant reporte avant la réunion suivante et donne son retour,
  relances 1 h puis chaque jour à 9 h, questionnaire de clôture) ; clôture avec questionnaire RH ; questionnaires configurables (Admin ›
  Stages, le plus précis s'applique) ; stagiaires en cours dans « Profils ». Clés FR / EN.

- [ ] **Step 4 : i18n FR / EN** — `INTERNSHIPS.ADMIN.QUESTION_SETS.*` (TITLE, HINT, SUPERVISOR_SECTION, HR_SECTION, NEW, EDIT, LABEL, TYPE,
  ALL_TYPES, DEPARTMENT, ALL_DEPARTMENTS, ACTIVE, QUESTIONS, QUESTION_LABEL, KIND.{TEXT « Texte libre », RATING_1_5 « Note de 1 à 5 »,
  YES_NO « Oui / Non », CHOICE « Choix dans une liste »}, REQUIRED, CHOICES, CHOICES_HINT, ADD_QUESTION, UP, DOWN, REMOVE, DELETE_CONFIRM,
  SAVED, DELETED, ERRORS.*) ; `PROFILES.INTERNS.*` (TITLE « Stagiaires en cours ({{n}}) », BADGE « Stagiaire », SUPERVISOR, PERIOD, OPEN).

- [ ] **Step 5 : Build, tests, commit (Tasks 9 à 11)**

```bash
cd /c/Temp/rhf-stg
npx ng build --configuration development 2>&1 | tail -15           # Expected: build OK
npx ng test --watch=false --include='src/app/modules/internships/**/*.spec.ts' 2>&1 | tail -15
git add src/app/modules/internships/internship.model.ts src/app/modules/internships/internship.service.ts \
  src/app/modules/internships/internship-access.ts src/app/modules/internships/internships.routes.ts \
  src/app/modules/internships/form/intern-new-page.component.ts src/app/modules/internships/form/pending-documents.ts \
  src/app/modules/internships/form/pending-documents.spec.ts src/app/modules/internships/form/pending-documents-block.component.ts \
  src/app/modules/internships/meetings/meeting-schedule.ts src/app/modules/internships/meetings/meeting-schedule.spec.ts \
  src/app/modules/internships/meetings/internship-meetings.component.ts src/app/modules/internships/meetings/meeting-plan-modal.component.ts \
  src/app/modules/internships/questionnaires/questionnaire-validation.ts src/app/modules/internships/questionnaires/questionnaire-validation.spec.ts \
  src/app/modules/internships/questionnaires/questionnaire-form.component.ts src/app/modules/internships/questionnaires/questionnaire-answers.component.ts \
  src/app/modules/internships/dossier/close-internship-dialog.component.ts src/app/modules/internships/dossier/internship-card.component.ts \
  src/app/modules/internships/dossier/intern-dossier.component.ts src/app/modules/internships/dossier/intern-dossier.component.html \
  src/app/modules/admin/intern-question-sets-admin.component.ts src/app/modules/admin/internship-settings-admin.component.ts \
  src/app/modules/profiles/sections/profiles-interns-section.component.ts src/app/modules/profiles/profile-list.component.ts \
  src/app/modules/profiles/profile-list.component.html src/app/layout/hr-shell.component.ts src/app/shared/permission-labels.const.ts \
  src/app/shared/guide/guide-pages.ts src/app/shared/guide/help-content.ts public/assets/i18n/fr.json public/assets/i18n/en.json
git status --short
git commit -m "feat(internships): V1.1 - reunions de suivi Teams, cloture avec questionnaire RH, questionnaires configurables, creation avec documents, menu reduit, stagiaires en cours dans Profils

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```
`git status --short` (avant le commit) ne doit lister que ces fichiers ; après, plus rien sous `src/app` ni `public/`.

---


## Task 12 : shell — réunions dans « Mes stagiaires » (report, retour, questionnaire) et calendrier d'accueil

**Rappel : `proxy.conf.json`, `src/environments/environment.ts` et `src/environments/environment.development.ts` sont modifiés
localement et ne doivent JAMAIS être commités ni restaurés.** `git add` uniquement avec les chemins listés au Step 8.

**Files:** Create `src/app/pages/self-service/intern-meetings.ts`, `intern-meetings.spec.ts`,
`components/my-intern-meetings.component.ts` ; Modify `pages/self-service/my-interns.service.ts`,
`components/my-interns-drawer.component.ts`, `self-service.component.ts`, `core/events/event.model.ts`, `core/events/event.service.ts`,
`pages/home/home.ts`, `pages/home/calendar/calendar.types.ts`, `public/assets/i18n/{fr,en,ar}.json`.

- [ ] **Step 1 : Service** (`my-interns.service.ts`)

```ts
export type MyMeetingStatus = 'PLANNED' | 'POSTPONED' | 'DONE' | 'CANCELLED';
/** `MeetingDto` de rh-service (mêmes champs que le RH ; `postponeLimit` = borne EXCLUSIVE du report). */
export interface MyMeeting {
  id: number; internshipId: number; seq: number; startAt: string; endAt: string; durationMinutes: number; isFinal: boolean;
  status: MyMeetingStatus; organizerName: string | null; joinUrl: string | null;
  postponedFrom: string | null; postponeReason: string | null; cancelReason: string | null; cancelledAt: string | null;
  feedbackText: string | null; feedbackAt: string | null; reminderCount: number;
  upcoming: boolean; feedbackDue: boolean; postponeLimit: string | null; timeZone: string;
}
export type MyQuestionKind = 'TEXT' | 'RATING_1_5' | 'YES_NO' | 'CHOICE';
export interface MyQuestion { id: number; order: number; label: string; kind: MyQuestionKind; choices: string[]; required: boolean; }
export interface MyQuestionnaire { setId: number | null; label: string | null; questions: MyQuestion[]; }
export interface MyAnswer { questionId: number; text: string | null; number: number | null; }
```
  et dans `MyInternsService` (`private root = \`${environment.rhApiUrl}/api/hr/internships\``) :
```ts
  meetings(internshipId: number): Observable<MyMeeting[]> {
    return this.http.get<MyMeeting[]>(`${this.root}/my-interns/${internshipId}/meetings`, { withCredentials: true });
  }
  postpone(meetingId: number, startAt: string, reason: string): Observable<MyMeeting[]> {
    return this.http.post<MyMeeting[]>(`${this.root}/my-meetings/${meetingId}/postpone`, { startAt, reason }, { withCredentials: true });
  }
  feedback(meetingId: number, text: string, answers: MyAnswer[]): Observable<MyMeeting[]> {
    return this.http.post<MyMeeting[]>(`${this.root}/my-meetings/${meetingId}/feedback`, { text, answers }, { withCredentials: true });
  }
  questionnaire(meetingId: number): Observable<MyQuestionnaire> {
    return this.http.get<MyQuestionnaire>(`${this.root}/my-meetings/${meetingId}/questionnaire`, { withCredentials: true });
  }
```

- [ ] **Step 2 : Logique pure + spec** (`intern-meetings.ts`)

```ts
import type { BadgeVariant } from '@khalilrebhiitec/daf360';
import { MyAnswer, MyMeeting, MyMeetingStatus, MyQuestion } from './my-interns.service';

export const MEETING_VARIANTS: Record<MyMeetingStatus, BadgeVariant> = {
  PLANNED: 'info', POSTPONED: 'warning', DONE: 'success', CANCELLED: 'neutral',
};
export const FEEDBACK_MAX = 4000;
export const REASON_MAX = 1000;

export type PostponeError = 'NOT_UPCOMING' | 'PAST' | 'SAME' | 'TOO_LATE' | null;

/** Même borne que MeetingRules.postponeLimit (le serveur fait foi) : > maintenant, ≠ actuelle, < `postponeLimit`. */
export function postponeError(m: Pick<MyMeeting, 'upcoming' | 'startAt' | 'postponeLimit'>, chosen: Date, now = new Date()): PostponeError {
  if (!m.upcoming || !m.postponeLimit) return 'NOT_UPCOMING';
  if (chosen.getTime() <= now.getTime()) return 'PAST';
  if (chosen.getTime() === new Date(m.startAt).getTime()) return 'SAME';
  if (chosen.getTime() >= new Date(m.postponeLimit).getTime()) return 'TOO_LATE';
  return null;
}

/** Libellés des questions obligatoires sans réponse (même règle que QuestionnaireRules côté serveur). */
export function missingRequired(questions: MyQuestion[], answers: MyAnswer[]): string[] {
  const byId = new Map(answers.map(a => [a.questionId, a]));
  return questions.filter(q => q.required && !filled(q, byId.get(q.id))).map(q => q.label);
}

/** Réponses à envoyer : textes nettoyés, vides retirées. */
export function toPayload(questions: MyQuestion[], answers: MyAnswer[]): MyAnswer[] {
  const byId = new Map(answers.map(a => [a.questionId, a]));
  return questions.filter(q => filled(q, byId.get(q.id))).map(q => {
    const a = byId.get(q.id)!;
    return isText(q) ? { questionId: q.id, text: a.text!.trim(), number: null } : { questionId: q.id, text: null, number: a.number };
  });
}

function isText(q: MyQuestion): boolean { return q.kind === 'TEXT' || q.kind === 'CHOICE'; }
function filled(q: MyQuestion, a: MyAnswer | undefined): boolean {
  if (!a) return false;
  return isText(q) ? !!a.text?.trim() : a.number !== null && a.number !== undefined;
}
```
  `intern-meetings.spec.ts` : `postponeError` — réunion non `upcoming` → `NOT_UPCOMING` ; date passée → `PAST` ; égale au début actuel →
  `SAME` ; égale à la borne → `TOO_LATE` (borne exclusive) ; une minute avant → `null` ; `missingRequired` / `toPayload` (mêmes cas que
  la spec rh-frontend : texte blanc = vide, NON = 0 rempli, nettoyage).

- [ ] **Step 3 : Composant des réunions** — `app-my-intern-meetings` (standalone, OnPush, Tailwind + `daf-badge`, `daf-button`,
  `daf-multi-date-picker`, `daf-time-picker`, `daf-select` — mêmes imports que les modales du Self-Service) :
  `input internshipId: number`, `input editable: boolean` (dossier non archivé), `output changed()`. Charge `svc.meetings(id)` à l'init.
  - Liste chronologique : « Réunion n° n » ou « Réunion de clôture », date + heure locales (`internLocale`), durée, badge statut
    (`MEETING_VARIANTS`, `SELF_SERVICE.INTERNS.MEETINGS.STATUS.*`), lien « Rejoindre sur Teams » (`target="_blank" rel="noopener"`) si
    `joinUrl` et non annulée, « Reportée du … — motif » si `postponedFrom`, « Annulée » + motif, votre retour (texte, le …) s'il est donné.
  - **Reporter** (si `editable && m.upcoming`) : formulaire intégré sous la ligne — Date (`daf-multi-date-picker` simple) + Heure
    (`daf-time-picker`, pas de 15 min) + Motif* (`textarea`, ≤ 1000) ; borne affichée : « Choisissez une date avant le {{limit}} »
    (`postponeLimit` formatée « dd/MM/yyyy à HH:mm », et pour la dernière réunion « au plus tard le {{lastDay}} » = veille de la borne) ;
    `postponeError` bloque côté écran avec le message traduit ; envoi `svc.postpone(m.id, new Date(...).toISOString(), reason)` →
    liste remplacée, `changed.emit()`, message « Réunion reportée — le RH est prévenu ».
  - **Donner mon retour** (si `editable && m.feedbackDue`) : badge « Retour attendu » (+ « {{n}} relance(s) » si `reminderCount`) ;
    formulaire intégré — Votre retour* (`textarea`, ≤ 4000, compteur) ; si `m.isFinal` : `svc.questionnaire(m.id)` puis, si `setId`,
    titre + questions (TEXT : `textarea` ; RATING_1_5 : pastilles 1..5 ; YES_NO : Oui / Non ; CHOICE : `daf-select`), obligatoires
    marquées « * » ; `missingRequired` bloque ; envoi `svc.feedback(m.id, text, toPayload(...))` → liste remplacée, `changed.emit()`,
    message « Merci, votre retour est enregistré — les relances s'arrêtent ».
  - Erreurs serveur : `problemDetail(err) ?? translate('SELF_SERVICE.INTERNS.MEETINGS.ERROR')`, affichées sous le formulaire concerné.
  - Aucune réunion : « Aucune réunion de suivi planifiée pour ce stage ».

- [ ] **Step 4 : Drawer** — `my-interns-drawer.component.ts`, mode détail, entre les champs et « Mon appréciation » :

```html
          <div class="flex flex-col gap-2 border-t border-outline-variant pt-4">
            <span class="text-sm font-medium text-on-surface">{{ 'SELF_SERVICE.INTERNS.MEETINGS.TITLE' | translate }}</span>
            <app-my-intern-meetings [internshipId]="m.internshipId" [editable]="!m.archived" (changed)="changed.emit()" />
          </div>
```
  (`MyInternMeetingsComponent` dans `imports`.)

- [ ] **Step 5 : Lien des notifications** — `self-service.component.ts` : dans l'abonnement existant `tabFromUrl`, lire
  `const internship = Number(params.get('internship'));` et, si entier > 0, `this.pendingInternship.set(internship)`. Nouveau :

```ts
  /** ?internship=ID (notifications des réunions de suivi) : ouvre le détail dès que la liste « Mes stagiaires » est là. */
  private readonly pendingInternship = signal<number | null>(null);
  private readonly openInternshipFromUrl = effect(() => {
    const id = this.pendingInternship();
    const list = this.myInterns();
    if (id == null || !list.length) return;
    untracked(() => {
      this.pendingInternship.set(null);
      if (list.some(m => m.internshipId === id)) this.openIntern(id);
      this.router.navigate([], { queryParams: { internship: null }, queryParamsHandling: 'merge', replaceUrl: true });
    });
  });
```
  (Nom réel du signal de la liste : `myInterns` — relevé le 2026-12-18 ; `openIntern` existe.)

- [ ] **Step 6 : Calendrier d'accueil** —
  `core/events/event.model.ts` :
```ts
/** A follow-up meeting of an internship the user supervises or organised (rh V157), for the home calendar. */
export interface MyInternMeetingEvent {
  id: number; internshipId: number; internName: string; reference: string;
  startAt: string; endAt: string; isFinal: boolean; status: 'PLANNED' | 'POSTPONED' | 'DONE'; joinUrl: string | null;
  role: 'SUPERVISOR' | 'ORGANIZER';
}
```
  `core/events/event.service.ts` :
```ts
  /** The caller's internship follow-up meetings (supervisor or organiser) in [from, to] — no permission involved. */
  getMyInternMeetings(from: string, to: string): Observable<MyInternMeetingEvent[]> {
    return this.http.get<MyInternMeetingEvent[]>(
      `${environment.rhApiUrl}/api/hr/internships/my-meetings/calendar`,
      { params: { from, to }, withCredentials: true }
    );
  }
```
  `pages/home/calendar/calendar.types.ts` : `CalendarEvent` gagne `/** Opened on click (Teams join link of a follow-up meeting). */ link?: string;`.
  `pages/home/home.ts` : `const HR_EVENT_PREFIXES = ['itw-', 'msn-', 'cng-', 'jf-', 'stm-'] as const;` ; dans `loadCalendarEvents`,
  après les entretiens, même fusion indépendante et tolérante aux pannes :
```ts
    // Internship follow-up meetings (rh V157): as supervisor or as the HR organiser. Same failure-tolerant merge.
    this.eventService.getMyInternMeetings(from, to)
      .pipe(takeUntilDestroyed(this.destroyRef), catchError(() => of([] as MyInternMeetingEvent[])))
      .subscribe(meetings => {
        const ev = meetings.map(m => this.toInternMeetingEvent(m));
        this.calendarEvents.update(cur => [...cur.filter(e => !e.id.startsWith('stm-')), ...ev]);
      });
```
```ts
  /** A follow-up meeting as a « réunion » cell: hour, kind, intern; the click opens Teams. */
  private toInternMeetingEvent(m: MyInternMeetingEvent): CalendarEvent {
    const d = new Date(m.startAt);
    const hour = d.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
    const kind = this.translate.instant(m.isFinal ? 'HOME.CALENDAR.INTERN_MEETING_FINAL' : 'HOME.CALENDAR.INTERN_MEETING');
    return { id: `stm-${m.id}`, type: 'reunion', title: `${hour} · ${kind} · ${m.internName}`, date: d, link: m.joinUrl ?? undefined };
  }
```
  et `onEventClick(event: CalendarEvent): void { if (event.link) window.open(event.link, '_blank', 'noopener'); }`.

- [ ] **Step 7 : i18n** (`fr.json`, `en.json`, `ar.json` = clés anglaises) — `SELF_SERVICE.INTERNS.MEETINGS.*` : TITLE (« Réunions de
  suivi »), EMPTY, NUMBER (« Réunion n° {{n}} »), FINAL (« Réunion de clôture »), JOIN (« Rejoindre sur Teams »), STATUS.{PLANNED, POSTPONED,
  DONE, CANCELLED}, POSTPONED_FROM, CANCELLED, POSTPONE (« Reporter »), NEW_DATE, NEW_TIME, REASON, LIMIT (« Choisissez une date avant le
  {{limit}} »), LIMIT_LAST (« Au plus tard le {{day}} (fin du stage) »), ERR_PAST, ERR_SAME, ERR_TOO_LATE, ERR_REASON, POSTPONED_OK,
  FEEDBACK (« Donner mon retour »), FEEDBACK_DUE (« Retour attendu »), REMINDERS (« {{n}} relance(s) »), FEEDBACK_TEXT, FEEDBACK_HINT,
  QUESTIONNAIRE (« Questionnaire de fin de stage »), REQUIRED, MISSING, YES, NO, FEEDBACK_OK, YOUR_FEEDBACK, SUBMIT, CANCEL, ERROR ;
  `HOME.CALENDAR.INTERN_MEETING` (« Suivi de stage »), `HOME.CALENDAR.INTERN_MEETING_FINAL` (« Clôture de stage »).

- [ ] **Step 8 : Tests, build, commit**

```bash
cd /c/Temp/shell-stg
npx ng test --watch=false --include='src/app/pages/self-service/intern-meetings.spec.ts' 2>&1 | tail -15
npx ng build --configuration development 2>&1 | tail -15           # Expected: build OK
git add src/app/pages/self-service/intern-meetings.ts src/app/pages/self-service/intern-meetings.spec.ts \
  src/app/pages/self-service/components/my-intern-meetings.component.ts src/app/pages/self-service/my-interns.service.ts \
  src/app/pages/self-service/components/my-interns-drawer.component.ts src/app/pages/self-service/self-service.component.ts \
  src/app/core/events/event.model.ts src/app/core/events/event.service.ts src/app/pages/home/home.ts \
  src/app/pages/home/calendar/calendar.types.ts public/assets/i18n/fr.json public/assets/i18n/en.json public/assets/i18n/ar.json
git status --short
git commit -m "feat(self-service): Mes stagiaires - reunions de suivi, report avant la reunion suivante, retour et questionnaire de cloture ; calendrier d'accueil

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
git status --short
```
Expected : avant le commit, `git status --short` liste les fichiers ci-dessus en `M`/`A` **et** `proxy.conf.json` +
`src/environments/environment.ts` + `src/environments/environment.development.ts` en ` M` non indexés ; après le commit, il ne reste que
ces trois fichiers locaux (toujours modifiés, jamais commités).

---

## Task 13 : vérification de bout en bout (local)

- [ ] **Step 1 : Images rh-service + rh-frontend depuis les worktrees, cron de relance à chaque minute.** Noms réels des conteneurs :
  `docker ps --format '{{.Names}}'` (relevé le 2026-12-18 : `daf360-rh-backend-dev`, `daf360-rh-frontend-dev`). Sauvegarder d'abord
  les fichiers du conteneur (pas de volume sur `/app/uploads`) :

```bash
S=C:/Users/ITEC2/AppData/Local/Temp/claude/7c0d6717f464a694/2510d266-f6aa-4f79-aaa7-8670d205f18b/scratchpad
MSYS_NO_PATHCONV=1 docker cp daf360-rh-backend-dev:/app/uploads "$S/uploads-backup-stg11"
cat > "$S/compose.internships-cron.yml" <<'EOF'
# E2E only: reminder job every minute (default: every 15 min). Dropped after the run.
services:
  daf360-rh-backend:
    environment:
      APP_INTERNSHIPS_REMINDER_CRON: "0 * * * * *"
EOF
cd /c/Users/ITEC2/OneDrive/Documents/projects
docker compose -f docker-compose.dev.yml -f "$S/compose.internships.yml" -f "$S/compose.internships-cron.yml" up -d --build daf360-rh-backend daf360-rh-frontend
MSYS_NO_PATHCONV=1 docker cp "$S/uploads-backup-stg11/." daf360-rh-backend-dev:/app/uploads
docker logs daf360-rh-backend-dev 2>&1 | grep -iE "error|exception|Started" | head
```
Expected : « Started », aucune erreur Hibernate (colonnes de V157 = entités). V157 déjà appliquée (Task 0).

- [ ] **Step 2 : Parcours API** — script `$S/stg11_e2e.py` (même socle que `$S/int_e2e.py` : `mint_jwt2.py PEM uid perms scope`, `q.sh`
  pour lire / préparer la base ; n'affiche que des ids, statuts, codes HTTP et identifiants STG/ST). Utilisateurs (ceux du parcours V1) :
  R = 24 (5 codes stages + `ADMIN_LISTS`), M = 26 (VIEW + MANAGE, sans réunions ni `ADMIN_LISTS`), V = 32 (VIEW), S = 28 (encadrant,
  aucun code), S2 = 27, O = 34 (5 codes, pays 53), N = un collaborateur sans aucun code stages. **Ne jamais modifier ni supprimer les
  dossiers 7 et 8 (créés par l'utilisateur).** Étapes et attendus :
  1. **Numérotation** : R crée un dossier pays 179 → matricule `STG-TN-2026-003` (après les deux renumérotés), stage `ST-TN-2026-003` ;
     O crée un dossier pays 53 → `STG-EG-2026-001` / `ST-EG-2026-001` ; deux créations en parallèle (threads) → numéros distincts ;
     les dossiers 7 et 8 lus en `GET` : `STG-TN-2026-001` / `-002` ;
  2. **Documents à la création** (parcours du formulaire) : création puis `POST /interns/{id}/documents` avec `internshipId` = le 1er stage
     pour 2 fichiers → 201 et 201, le dossier liste 2 documents rattachés au stage ;
  3. **Planification** : stage A (S encadrant, du lendemain à +90 j) ; R `POST /internships/{A}/meetings/plan`
     `{WEEKLY, firstStartAt: lendemain 10:00 heure de Tunis, 60}` → n réunions (≈ 13), la dernière `isFinal`, toutes `syncStatus = DISABLED`
     (Graph non configuré), historique `MEETINGS_PLANNED`, une notification in-app pour S (`SELECT COUNT(*) FROM notifications WHERE user_id = 28
     AND title LIKE N'Réunions de suivi planifiées%'` = 1) ; M → 403 ; V `GET …/meetings` → 200 ; O `GET` → 404 ; durée 10 → 400 ;
     première date passée → 400 ;
  4. **Ajout / annulation** : R ajoute une réunion après la dernière → elle devient finale, l'ancienne ne l'est plus ; R annule cette
     nouvelle finale (la précédente est à venir) → 200, la précédente redevient finale ; `POST /meetings/999999/cancel` → 404 ;
  5. **Report** : S `GET /my-interns/{A}/meetings` → la liste avec `postponeLimit` ; S reporte la réunion 1 avant la 2 → 200, `POSTPONED` ;
     après la 2 → 400 (message « précéder la réunion suivante ») ; S2 → 404 ; R a une notification « Réunion de suivi reportée% » ;
  6. **Relances** : préparer la réunion 1 comme terminée depuis 2 h (`UPDATE internship_meetings SET start_at = DATEADD(hour,-3,SYSDATETIMEOFFSET()),
     end_at = DATEADD(hour,-2,SYSDATETIMEOFFSET()), status = 'PLANNED' WHERE id = …`) ; S retour sur une réunion future → 422 ; attendre
     ≤ 90 s → `status = 'DONE'`, `reminder_count = 1`, notification « Retour attendu% » pour S, aucune ligne
     `No TO recipients found for event=INTERN_MEETING_FEEDBACK_REMINDER` dans `docker logs daf360-rh-backend-dev --since 10m` ; puis
     `last_reminder_at = DATEADD(day,-1,SYSDATETIMEOFFSET())` → au passage suivant `reminder_count = 2` **si** l'heure de Tunis est ≥ 9 h
     (sinon vérifier qu'il reste à 1 et le noter) ; S `POST /my-meetings/{1}/feedback {text: "RAS"}` → 200 ; un passage plus tard le compteur
     ne bouge plus ; R a « Retour encadrant reçu% » ; second retour → 422 ;
  7. **Questionnaires (admin)** : R crée un jeu SUPERVISOR pour le type PFE (tous départements) avec 2 questions obligatoires (TEXT,
     RATING_1_5) → 201 ; un second jeu actif identique → 409 ; un jeu HR « tous » avec 1 question YES_NO obligatoire → 201 ; M
     `GET /question-sets` → 403 ;
  8. **Réunion de clôture** : (stage A de type PFE) préparer toutes les réunions restantes comme passées (SQL, en gardant l'ordre) ;
     S `GET /my-meetings/{finale}/questionnaire` → 2 questions ; `GET` sur une non finale → `setId` null ; retour sur la finale sans
     réponses → 400 « Réponses obligatoires manquantes » ; avec réponses → 200 ; R `GET /internships/{A}/questionnaires` → 2 réponses
     encadrant ;
  9. **Clôture** : R `GET /internships/{A}/hr-questionnaire` → 1 question ; `close` sans réponse → 400 et le stage reste ouvert ; avec
     `{answers:[{questionId, number: 1}]}` → 200, statut COMPLETED, historique `CLOSED` + `HR_QUESTIONNAIRE`, 1 réponse RH ;
  10. **Annulation de stage** : stage B avec 3 réunions futures → `cancel` (motif) → les 3 réunions `CANCELLED`, historique `MEETING_CANCELLED` ;
  11. **Calendrier** : S `GET /my-meetings/calendar?from=…&to=…` (mois courant + suivant ≤ 62 j) → réunions de A non annulées, `role = SUPERVISOR` ;
      R → `role = ORGANIZER` ; période de 70 j → 400 ;
  12. **Profils** : stage C commençant aujourd'hui (En cours) → R `GET /active-profiles` le contient (`matricule` STG-TN-…) ; `department` =
      libellé de son département → présent ; autre libellé → absent ; V → 200 ; N → 403 ; dossier C archivé → absent ;
  13. **Archivage** : dossier A archivé → S retour / report → 409 ; plus de relance (`reminderCandidates` exclut) ;
  14. **Audit** : `SELECT table_name, action, COUNT(*) FROM audit_trail WHERE table_name IN ('internship_meetings','internship_meeting_plans',
      'intern_question_sets','intern_questions','intern_question_answers') GROUP BY table_name, action` non vide.
  Sortie dans `$S/stg11_e2e.out` ; tout doit être vert (les ids créés dans `$S/stg11_e2e_created.json`).

- [ ] **Step 3 : Builds Docker de production des fronts** (sans les lancer) :

```bash
cd /c/Temp/rhf-stg && docker build -f dockerfile -t rhf-stg-check . 2>&1 | tail -5
cd /c/Temp/shell-stg && docker build -f dockerfile -t shell-stg-check . 2>&1 | tail -5
docker image rm rhf-stg-check shell-stg-check
```
Expected : les deux builds aboutissent (le build du shell embarque ses fichiers d'environnement locaux — c'est une vérification, rien
n'est commité). Navigateur : **non vérifiable** (connexion Microsoft) — le dire dans le rapport.

- [ ] **Step 4 : Nettoyage et retour au cron normal** — script `$S/stg11_e2e_cleanup.sql` (scratchpad, pas dans le dépôt) qui supprime,
  pour les seuls ids de `$S/stg11_e2e_created.json` (jamais 7 ni 8), dans l'ordre : `intern_question_answers`, `internship_meetings`,
  `internship_meeting_plans`, `internship_history`, `intern_documents`, `internships`, `interns` ; les jeux de questions créés
  (`intern_question_sets`, questions en cascade) ; les notifications `WHERE entity_type = 'INTERNSHIP' AND entity_id IN (…)` ; puis
  `docker exec` pour effacer `/app/uploads/hr/interns/<ids>`. Les séquences ne sont PAS remises à zéro (numéros jamais réutilisés).
  Relancer le backend sans la surcharge de cron :

```bash
cd /c/Users/ITEC2/OneDrive/Documents/projects
docker compose -f docker-compose.dev.yml -f "$S/compose.internships.yml" up -d daf360-rh-backend
docker exec daf360-rh-backend-dev printenv APP_INTERNSHIPS_REMINDER_CRON || echo "cron par défaut"
```

---

## Self-review (couverture du design V1.1)

- **Décision 1 / §1 numérotation** : clé (type, pays, année), code ISO-2 de `pays.iso_code` contrôlé avant de consommer un numéro (422
  explicite), format `STG-{CC}-{AAAA}-{NNN}` / `ST-…`, 4 chiffres au-delà de 999, colonnes NVARCHAR(30) → Tasks 0, 1 ; données
  existantes : renumérotées (écart assumé avec le design, décision 1 du plan) → Task 0 ; E2E Task 13 étape 1.
- **Décision 2 / §2 documents à la création** : bloc multi-fichiers (un type par fichier) dans le formulaire, envoi après création vers
  le 1er stage, échec d'envoi n'annulant pas le dossier, message listant les fichiers non envoyés dans le dossier → Task 9 ; E2E étape 2.
- **Décision 3 / §3 réunions** : modèle `internship_meetings` (+ `graph_organizer_email`, `cancelled_*`, `PENDING`) et
  `internship_meeting_plans` → Tasks 0, 2 ; planifier (fréquences, mensuel « dernier jour si absent », CUSTOM, dernière = clôture, un
  événement Teams par réunion, organisateur = RH, invité = encadrant), réunions figées, ajout, annulation Teams, replanification des
  futures → Tasks 2, 3 ; report (borne « avant la suivante » / fin du stage, durée conservée, motif, Teams, notification, historique) et
  retour (obligatoire, questionnaire encadrant à la clôture) → Task 5 ; relances 1 h puis chaque jour 9 h heure du pays, in-app + e-mail,
  arrêts (retour, réunion annulée, stage annulé, dossier archivé) → Tasks 2, 6 ; questionnaire RH à la clôture → Task 4 ; synchronisation
  FAILED + « Réessayer », DISABLED en local → Tasks 3, 10 ; calendrier du shell (encadrant ou organisateur, lien Teams) → Tasks 7, 12 ;
  questionnaires par public / type / département, le plus spécifique, un actif par combinaison → Tasks 0, 4, 11 ; droit
  `RH_MANAGE_INTERN_MEETINGS` (rôles ayant `RH_MANAGE_INTERNS`), administration `ADMIN_LISTS` → Tasks 0, 3, 8 ; 4 notifications avec
  règles, destinataires in-app ET `email_routing_recipients` → Task 0 (+ `MeetingNotifier`, Task 3).
- **API du design** : chaque ligne du tableau → Task 8 (`/internships/{id}/meetings`, `/meetings/plan`, ajout, `/meetings/{mid}/cancel|resync`,
  `/questionnaires`, `/hr-questionnaire`, `close {answers}`, `/my-interns/{id}/meetings`, `/my-meetings/{mid}/postpone|feedback|questionnaire`,
  `/my-meetings/calendar`, `/question-sets…`) ; ajouté : `/active-profiles` (§5).
- **Décision 4 / §4 menu** : 3 entrées retirées, routes tableau de bord / planning retirées (code back conservé), `stages` → liste, route
  « nouveau » conservée → Task 9.
- **Décision 5 / §5 Profils** : stagiaires En cours du périmètre, badge Stagiaire, matricule, département, encadrant, filtres nom /
  département / pays, clic → dossier, droit stages requis, aucun compte créé → Tasks 7, 11 ; E2E étape 12.
- **Écrans** : rh-frontend (bloc réunions, dialogue de clôture, bloc questionnaires, admin questionnaires, création avec documents, menu,
  profils) → Tasks 9 à 11 ; shell (réunions, Reporter avec borne affichée, Donner mon retour + questionnaire, calendrier) → Task 12.
- **Tests du design** : génération par fréquence (`MeetingScheduleTest`, `meeting-schedule.spec.ts`), borne de report (`MeetingRulesTest`,
  `intern-meetings.spec.ts`), choix du questionnaire (`QuestionnaireRulesTest`), relances 1 h / quotidien / arrêt (`MeetingRulesTest`,
  `InternMeetingServiceTest`, `InternMeetingReminderJobTest`), numérotation par pays (`InternSequenceServiceTest`), Graph simulé
  (`MeetingSyncTest`), suite complète (Task 8), V157 appliquée deux fois (Task 0), E2E local en mode DISABLED (Task 13).
- **Placeholders** : aucun `TBD`. Les « … » restants sont des corps de méthodes décrits dans la phrase qui les suit (`listSets`, `answers`,
  méthodes de `MeetingNotifier`), des valeurs de test calculées à l'exécution (E2E) ou des listes d'ids construites par les scripts.
- **Cohérence des noms** : `MeetingStatus` (4), `MeetingSyncStatus` (4, dont PENDING), `MeetingFrequency` (4), `QuestionAudience` (2),
  `QuestionKind` (4) identiques dans V157 (CHECK), Java et TS ; `InternshipEvent` = CHECK V157 = type TS ; code
  `RH_MANAGE_INTERN_MEETINGS` identique en SQL, `PermissionCatalog`, `InternAccess.MEETINGS`, `INTERN_PERMS.MEETINGS`, libellés ;
  `MeetingDto` ↔ `InternshipMeeting` (rh-frontend) ↔ `MyMeeting` (shell) ; codes d'événement de notification identiques en V157 et
  `MeetingNotifier` ; préfixe `stm-` ajouté à `HR_EVENT_PREFIXES`.
