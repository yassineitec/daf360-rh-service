# Gestion des stages — V1.1 (évolutions demandées le 2026-12-18)

Complète `2026-12-18-internships-v1-design.md` (V1 implémentée, branche `feature/internships`, non poussée). Même
branche et mêmes worktrees : `C:\Temp\rh-stg`, `C:\Temp\rhf-stg`, `C:\Temp\shell-stg`, `C:\Temp\sql-stg`.
Migration : **V157** (V156 = stages V1, jamais déployée ailleurs qu'en local — on ne la modifie plus).

## Décisions de l'utilisateur
1. **Numérotation par pays** : stagiaire `STG-TN-2026-001`, stage `ST-TN-2026-001` — code pays (ISO-2 du pays de
   rattachement), année, séquence sur 3 chiffres **par pays et par année**.
2. **Documents dès la création** : le formulaire « Nouveau dossier stagiaire » contient le même bloc documents que le
   dossier (plusieurs fichiers, un type par fichier), envoyés juste après la création du dossier.
3. **Réunions de suivi encadrant** (détail ci-dessous), synchronisées avec **Teams/Outlook** via le service existant
   `GraphCalendarService` (celui des entretiens ; permission Graph `Calendars.ReadWrite.All` déjà accordée), et visibles
   dans le **calendrier du shell**. Gérées par le RH avec un **nouveau droit** `RH_MANAGE_INTERN_MEETINGS`.
   Relances du retour : 1 h après la fin, puis chaque jour à 9 h (heure du pays), in-app + e-mail, jusqu'au retour.
4. **Pages masquées** : « Tableau de bord », « Nouveau dossier stagiaire » et « Planning des stages » retirés du menu ;
   le bouton « Ajouter un stagiaire » de la liste ouvre toujours le formulaire de création ; les routes du tableau de bord
   et du planning sont retirées (le code back reste, non exposé dans le menu).
5. **Profils des employés** : les stagiaires dont le stage est **En cours** apparaissent dans la page « Profils » avec un
   badge **Stagiaire** ; un clic ouvre le dossier stagiaire. Aucun compte ni dossier collaborateur n'est créé.

## 1. Numérotation
- `intern_sequences` : clé (`kind`, `pays_id`, `year`) au lieu de (`kind`, `year`). Code pays = colonne ISO-2 de `pays`
  (à vérifier : `code`/`iso2`) ; à défaut, erreur explicite à la création.
- Format `STG-{CC}-{AAAA}-{NNN}` / `ST-{CC}-{AAAA}-{NNN}` (au-delà de 999 : 4 chiffres, pas de troncature). Colonnes
  `matricule` / `reference` passent à NVARCHAR(30).
- Données existantes : la table locale est vide (nettoyée après le test de bout en bout) — pas de renumérotation.

## 2. Documents à la création
Front uniquement : le formulaire de création réutilise le composant d'ajout de documents ; à l'enregistrement, création
du dossier puis envoi des fichiers un par un (`POST /interns/{id}/documents`, `internshipId` = le 1er stage) ; un échec
d'envoi n'annule pas le dossier — le dossier s'ouvre avec un message listant les fichiers non envoyés.

## 3. Réunions de suivi
### Modèle (V157)
- `internship_meetings` : `id`, `internship_id`, `seq` (1..n), `start_at` / `end_at` (DATETIMEOFFSET), `is_final`
  (réunion de clôture = la dernière), `status` (PLANNED | POSTPONED | DONE | CANCELLED — « DONE » = date de fin passée,
  calculé par le job), `organizer_user_id` (RH qui planifie, invité), `graph_event_id`, `join_url`, `sync_status`
  (OK | FAILED | DISABLED) + `sync_error`, `postponed_from` (ancien début), `postpone_reason`, `postponed_by/at`,
  `feedback_text`, `feedback_by/at`, `last_reminder_at`, `reminder_count`, `created_by/at`, `updated_by/at`.
- `internship_meeting_plans` : la planification du RH (première date, heure, durée, fréquence WEEKLY | BIWEEKLY |
  MONTHLY | CUSTOM, dates libres, fin = fin effective/prévue du stage) — conservée pour l'historique.
- Questionnaires : `intern_question_sets` (`audience` SUPERVISOR | HR, `type_value_id` nullable = tous types,
  `department_id` nullable = tous départements, `label`, `active`), `intern_questions` (`set_id`, `order`, `label`,
  `kind` TEXT | RATING_1_5 | YES_NO | CHOICE, `choices` JSON, `required`), `intern_question_answers`
  (`internship_id`, `audience`, `question_id`, `question_label` copié, `kind`, `answer_text` / `answer_number`,
  `answered_by/at`). Choix du questionnaire applicable : le plus spécifique (type + département, puis type seul, puis
  département seul, puis « tous ») ; un seul questionnaire actif par combinaison et par public.
- Droit `RH_MANAGE_INTERN_MEETINGS` accordé aux rôles qui ont `RH_MANAGE_INTERNS`. Administration des questionnaires :
  `ADMIN_LISTS` (comme l'horizon).
- Notifications : événements `INTERN_MEETING_PLANNED` (encadrant), `INTERN_MEETING_POSTPONED` (RH organisateur),
  `INTERN_MEETING_FEEDBACK_REMINDER` (encadrant, in-app + e-mail), `INTERN_MEETING_FEEDBACK_GIVEN` (RH organisateur) —
  règles de routage + destinataires e-mail (leçon des missions : `email_routing_recipients` obligatoire).

### Règles
- **Planifier** (RH, droit `RH_MANAGE_INTERN_MEETINGS`, stage non annulé/non archivé) : génère les réunions de la
  première date jusqu'à la fin du stage selon la fréquence (MONTHLY = même jour du mois, dernier jour si absent ;
  CUSTOM = liste de dates/heures) ; la dernière est `is_final`. Chaque réunion = un événement Teams distinct (pas de
  récurrence Graph, pour pouvoir reporter une occurrence) dans l'agenda du RH organisateur, invités : encadrant (+ RH
  organisateur). Les réunions sont **figées** une fois planifiées : le RH peut ensuite ajouter une réunion, en annuler
  une (annulation Teams) ou replanifier les réunions futures non tenues ; il ne modifie pas une réunion passée.
- **Reporter** (encadrant, depuis « Mes stagiaires », réunion PLANNED/POSTPONED pas encore commencée) : nouvelle date
  > maintenant et **< début de la réunion suivante** (dernière réunion : ≤ fin du stage, fin de journée) ; durée
  conservée ; motif obligatoire ; mise à jour de l'événement Teams ; notification au RH organisateur ; historique.
- **Retour** (encadrant, réunion terminée) : texte obligatoire ; pour la réunion de clôture, le **questionnaire
  encadrant** applicable doit aussi être rempli (réponses obligatoires selon `required`). Le retour arrête les relances.
- **Relances** (job toutes les 15 min) : réunion terminée sans retour → 1ʳᵉ relance ≥ 1 h après la fin, puis une par
  jour à partir de 9 h (heure du pays), in-app + e-mail, jusqu'au retour ; pas de relance sur réunion annulée, stage
  annulé ou dossier archivé.
- **Questionnaire RH** : rempli par le RH lors de la **clôture** du stage (`close`) — la clôture exige les réponses
  obligatoires du questionnaire RH applicable (s'il en existe un).
- **Synchronisation Teams** : en cas d'échec Graph, la réunion est enregistrée avec `sync_status = FAILED` et un bouton
  « Réessayer la synchronisation » côté RH ; si Graph n'est pas configuré (local), `DISABLED` sans erreur.
- **Calendrier du shell** : le flux du calendrier d'accueil inclut les réunions de suivi de l'utilisateur (comme
  encadrant ou comme RH organisateur), avec le lien Teams.

### API (`/api/hr/internships`)
| Méthode | Chemin | Droit |
|---|---|---|
| GET | `/internships/{id}/meetings` | VIEW (RH) |
| POST | `/internships/{id}/meetings/plan` | MEETINGS |
| POST | `/internships/{id}/meetings` (ajout ponctuel) | MEETINGS |
| POST | `/meetings/{mid}/cancel` · `/meetings/{mid}/resync` | MEETINGS |
| GET | `/internships/{id}/questionnaires` (réponses encadrant + RH) | VIEW |
| GET | `/internships/{id}/hr-questionnaire` (questions applicables) | MANAGE |
| POST | `/internships/{id}/close` `{answers[]}` (étend la clôture V1) | MANAGE |
| GET | `/my-interns/{internshipId}/meetings` · POST `/my-meetings/{mid}/postpone` `{startAt, reason}` · POST `/my-meetings/{mid}/feedback` `{text, answers[]}` · GET `/my-meetings/{mid}/questionnaire` | encadrant du stage |
| GET | `/my-meetings/calendar?from&to` | utilisateur courant (encadrant ou organisateur) |
| GET/POST/PUT/DELETE | `/question-sets…` (admin) | ADMIN_LISTS |

## 4. Menu
rh-frontend : retirer les entrées « Tableau de bord », « Nouveau dossier stagiaire », « Planning des stages » et les
routes tableau de bord / planning ; la route de création reste (bouton de la liste) ; l'entrée du groupe « Stages »
ouvre la liste des stagiaires.

## 5. Page « Profils des employés »
La liste des profils (rh-service + rh-frontend, à localiser) ajoute les stagiaires **En cours** du périmètre pays :
nom, matricule STG-…, département, encadrant, badge **Stagiaire** ; filtres existants appliqués quand ils ont un sens
(nom, département, pays) ; clic → `/rh/stages/stagiaires/{id}`. Droit requis pour les voir : `RH_VIEW_INTERNS` en plus du
droit de la page Profils.

## Écrans
- **rh-frontend** : dossier stagiaire › carte du stage : bloc « Réunions de suivi » (planifier, liste avec statut,
  lien Teams, état de synchro, report et retour affichés, ajouter / annuler / réessayer) ; dialogue de clôture avec le
  questionnaire RH ; bloc « Questionnaires » (réponses encadrant et RH) ; Admin › Stages : gestion des questionnaires
  (par public, type de stage, département ; questions ordonnées, types, obligatoire) ; création avec documents ; menu
  réduit ; profils avec stagiaires.
- **shell** : « Mes stagiaires » › détail : réunions (date, lien Teams, statut), **Reporter** (date/heure + motif, avec
  la borne « avant la réunion suivante » affichée), **Donner mon retour** (texte + questionnaire pour la réunion de
  clôture) ; calendrier d'accueil : réunions de suivi.

## Tests
Unitaires (génération des dates par fréquence, borne de report, choix du questionnaire, relances : 1 h / quotidien /
arrêt, numérotation par pays) ; Graph simulé ; suite complète ; V157 appliquée deux fois ; test de bout en bout local
(Graph en mode DISABLED en local si non configuré).
