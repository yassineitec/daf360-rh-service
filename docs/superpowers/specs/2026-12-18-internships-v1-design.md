# Gestion des stages — V1 (design)

Date : 2026-12-18 · Branche `feature/internships` (local) dans `C:\Temp\rh-stg` (rh-service), `C:\Temp\rhf-stg`
(rh-frontend), `C:\Temp\shell-stg` (shell), `C:\Temp\sql-stg` (daf360-sql).
Source : « Spécification fonctionnelle – Module Gestion des stages – Version Basic (V1), mise à jour du 16/12/2026 »
(`C:\Users\ITEC2\Downloads\Specification Gestion des stages V1.docx`) — §1 à §9, RG1 à RG7, 8 décisions validées.
Consigne utilisateur : **tout ce qui est dans le document doit être implémenté** ; rien de ce qui est « hors périmètre V2 ».

## Décisions de l'utilisateur (2026-12-17)
1. **Référentiel séparé** : tables `interns` (stagiaire, matricule propre) et `internships` (stages, plusieurs par
   stagiaire — RG1). Pas de compte utilisateur, pas de dossier collaborateur, aucun lien avec la paie.
2. **Encadrant** : rubrique **Self-Service › « Mes stagiaires »** (shell). Tout collaborateur affecté comme encadrant y voit
   ses stagiaires (lecture seule) et saisit l'**appréciation encadrant**. Aucune permission : l'affectation suffit.
3. **Droits par rôle**, dans le **périmètre pays du rôle** : `RH_VIEW_INTERNS` (consulter), `RH_MANAGE_INTERNS` (créer,
   modifier, clôturer, statuts manuels, archiver, ajouter des documents), `RH_DELETE_INTERN_DOCUMENTS` (supprimer un
   document), `RH_SET_INTERNSHIP_END_DATE` (date effective de fin — « RH ou Responsable RH »). Paramètres (listes,
   horizon) : droits d'administration existants.
4. **Identifiants** : matricule stagiaire `STG-AAAA-NNNN`, identifiant de stage `ST-AAAA-NNNN` (séquences annuelles
   globales, attribuées à la création, uniques, jamais réutilisées).
5. **Documents** : stockage **local** (`app.storage-path`, comme les justificatifs de mission) ; SharePoint plus tard.
6. **Archivage** : un dossier archivé disparaît de la liste par défaut ; filtre « Afficher les archivés » ; il reste
   consultable (RG5). Désarchivage possible par `RH_MANAGE_INTERNS`.
7. **Planning des stages** : écran avec deux vues — **colonnes par statut** (§4.4) et **frise mensuelle** (une barre par stage).
8. **Gratification** : montant dans la **devise du pays** du stagiaire (devise de référence du pays, ex. TND / USD).

## Modèle de données — migration `V156__internships.sql` (daf360-sql, db-rh)
(V155 est réservée par la branche missions non fusionnée.)

- `interns` : `id`, `pays_id` (pays de rattachement = pays du créateur sélectionné dans le formulaire, défaut pays de
  l'utilisateur), `matricule` (unique), `last_name`, `first_name`, `phone`, `email`, `id_number` (CIN/passeport),
  `birth_date`, `address`, `school_value_id` (liste « Établissement », nullable) + `school_label` (saisie libre),
  `specialty`, `study_level_value_id` (liste « Niveau d'études »), `academic_year` (ex. « 2026-2027 »),
  `archived` (bit), `archived_at`, `archived_by`, `created_by/at`, `updated_by/at`.
- `internships` : `id`, `intern_id`, `reference` (unique `ST-AAAA-NNNN`), `type_value_id` (liste « Type de stage » :
  PFE, stage d'été, stage d'initiation, stage de perfectionnement), `subject`, `department_id` (→ `departments`, RG3),
  `supervisor_user_id` (→ Users, collaborateur actif, RG4), `start_date`, `end_date` (prévue), `actual_end_date`
  (effective), `stipend_amount` decimal(18,3), `stipend_currency`, `comment`, `manual_status` (NULL | SUSPENDED |
  CANCELLED), `manual_status_reason`, `manual_status_by/at`, `closed` (bit, clôture manuelle → Terminé), `closed_by/at`,
  `hr_appraisal`, `hr_appraisal_by/at`, `supervisor_appraisal`, `supervisor_appraisal_at`, `created_by/at`, `updated_by/at`.
  CHECK `end_date > start_date` ; `actual_end_date >= start_date`.
- `intern_documents` : `id`, `intern_id` (RG7, obligatoire), `internship_id` (nullable — document lié à un stage précis),
  `type_value_id` (liste « Type de document stagiaire » : CV, copie CIN/passeport, convention de stage, attestation
  d'assurance, lettre d'affectation, rapport de stage, attestation de fin de stage), `file_name`, `content_type`,
  `size_bytes`, `storage_path`, `uploaded_by/at`, `deleted` (suppression logique, fichier effacé du disque).
- `intern_sequences` : `kind` (INTERN | INTERNSHIP), `year`, `last_value` — attribution sous verrou.
- `internship_history` : `id`, `internship_id`, `event` (CREATED, UPDATED, STATUS_MANUAL, STATUS_MANUAL_REMOVED,
  CLOSED, END_DATE_SET, HR_APPRAISAL, SUPERVISOR_APPRAISAL, ARCHIVED, UNARCHIVED, DOCUMENT_ADDED, DOCUMENT_DELETED),
  `details`, `actor_user_id`, `created_at` — trace des actions (RG6, consultation dans le dossier).
- Paramètre « horizon prochainement » : `hr_settings` (clé/valeur, créée si absente) clé `INTERNSHIP_UPCOMING_DAYS`,
  défaut 15 — modifiable dans l'administration.
- Listes paramétrables (types + valeurs initiales, par pays = non) : `INTERNSHIP_TYPE`, `STUDY_LEVEL`
  (Licence 1-3, Master 1-2, Ingénieur 1-3, Doctorat, BTS, Autre), `SCHOOL` (vide au départ, alimentée par l'admin),
  `INTERN_DOCUMENT_TYPE`.
- Permissions : les 4 codes accordés aux rôles qui ont déjà la gestion des collaborateurs (à confirmer à
  l'implémentation : rôles ayant le droit de créer un collaborateur) + Administrateur.

## Statut (§5) — calculé, jamais stocké tel quel
```
si manual_status = CANCELLED  → Annulé
si manual_status = SUSPENDED  → Suspendu
fin = actual_end_date sinon end_date
si closed ou aujourd'hui > fin → Terminé
si aujourd'hui < start_date    → En préparation
sinon                          → En cours
```
- Statuts manuels prioritaires (décision 2) ; seul `RH_MANAGE_INTERNS` les pose ou les retire (motif obligatoire pour
  poser).
- Clôture manuelle (§4.5 « passer le stage au statut Terminé ») = `closed = 1`, réouvrable par le RH.
- Calcul en SQL et en Java avec la même règle (filtres et indicateurs côté base). Date du jour = fuseau du pays.

## API rh-service (`/api/hr/internships`)
| Méthode | Chemin | Droit |
|---|---|---|
| GET | `/interns` (filtres `q` nom/prénom, `typeId`, `departmentId`, `supervisorId`, `status`, `from`, `to` — chevauchement de période, `archived`, `paysId`) → une ligne par stagiaire avec son stage le plus récent (décision 1) | VIEW |
| GET | `/interns/{id}` (dossier : identité, académique, tous les stages, documents, historique) | VIEW |
| POST | `/interns` (blocs A + B + C → stagiaire + 1er stage) | MANAGE |
| PUT | `/interns/{id}` (A + B) | MANAGE |
| POST | `/interns/{id}/internships` (nouveau stage pour un stagiaire existant, RG1) | MANAGE |
| PUT | `/internships/{id}` (bloc C) | MANAGE |
| POST | `/internships/{id}/suspend` `{reason}` · `/cancel` `{reason}` · `/resume` | MANAGE |
| POST | `/internships/{id}/close` · `/reopen` | MANAGE |
| PUT | `/internships/{id}/actual-end-date` `{date}` (null = effacer) | END_DATE |
| PUT | `/internships/{id}/hr-appraisal` `{text}` | MANAGE |
| POST | `/interns/{id}/archive` · `/unarchive` | MANAGE |
| GET | `/documents` (écran « Documents et conventions » : tous les documents du périmètre, filtres type / stagiaire / stage) | VIEW |
| POST | `/interns/{id}/documents` (multipart `file`, `typeId`, `internshipId?`) | MANAGE |
| GET | `/documents/{docId}` (téléchargement) | VIEW |
| DELETE | `/documents/{docId}` | DELETE_DOCS |
| GET | `/planning?from&to` (stages du périmètre qui chevauchent la fenêtre, avec statut) | VIEW |
| GET | `/dashboard` (total ventilé par statut, en cours, à venir, terminés, par département, par type, débutent / finissent dans l'horizon) | VIEW |
| GET/PUT | `/settings` (`upcomingDays`) | admin existant |
| GET | `/supervisors` (collaborateurs actifs du périmètre — même règle que les missions) | MANAGE |
| GET | `/my-interns` · `/my-interns/{internshipId}` · PUT `/my-interns/{internshipId}/appraisal` `{text}` | aucun droit — l'appelant doit être l'encadrant du stage |

Règles transverses : hors périmètre pays → 404 ; sans le droit → 403 ; erreurs en ProblemDetail (`detail`) ; contrôles §4.2
(obligatoires, fin > début, encadrant actif, période obligatoire, email valide) ; documents pdf/jpg/png/doc/docx ≤ 10 Mo
avec vérification de signature ; un dossier archivé est en lecture seule (sauf désarchivage).

## Écrans
### rh-frontend — menu RH › Stages (§3)
- **Tableau de bord** : cartes Total (ventilé par statut), En cours, À venir, Terminés ; répartition par département et
  par type (barres) ; listes « commencent prochainement » / « se terminent prochainement » (horizon paramétré).
- **Liste des stagiaires** : colonnes §4.1 (Matricule, Nom et prénom, Établissement, Type, Département, Encadrant, Début,
  Fin, Statut) ; filtres nom/prénom, type, département, encadrant, statut, période (calendrier du / au) ; actions
  ajouter, consulter, modifier, archiver ; « Afficher les archivés ».
- **Nouveau dossier stagiaire** : formulaire en 3 blocs (A personnel, B académique, C stage) avec les contrôles §4.2 ;
  établissement = liste ou saisie libre.
- **Dossier stagiaire** (depuis la liste) : identité, académique, stages (historique complet, stage courant en tête) avec
  actions de stage (modifier, suspendre / annuler / reprendre, clôturer / rouvrir, date effective de fin, appréciation RH,
  lecture de l'appréciation encadrant), documents du dossier, historique des actions ; « Nouveau stage » (RG1) ;
  archiver / désarchiver.
- **Documents et conventions** : tous les documents du périmètre, filtres, ajouter (choix du stagiaire), consulter,
  télécharger, supprimer selon le droit.
- **Planning des stages** : vue colonnes par statut + vue frise mensuelle (navigation mois, une barre par stage, couleur
  par statut, clic → dossier).
- **Administration** : paramètre « Horizon prochainement (jours) » ; les 4 listes via le gestionnaire de listes existant.

### shell — Self-Service › « Mes stagiaires »
Liste des stages dont l'utilisateur est l'encadrant (stagiaire, établissement, type, sujet, département, dates, statut),
détail en lecture seule, saisie / modification de l'**appréciation encadrant** (distincte de l'appréciation RH, qu'il ne
voit pas). Visible seulement si l'utilisateur encadre au moins un stage.

## Hors périmètre (V2, non implémenté)
Présences / absences, indemnités et paie, grille de compétences, workflow de demande de stage, signature électronique,
génération automatique des conventions et attestations (l'attestation de fin de stage est un document déposé).

## Tests
- rh-service : tests unitaires (statut calculé — toutes les branches dont priorité manuelle et date effective ;
  séquences ; contrôles de saisie ; périmètre / droits 403-404 ; encadrant ; documents ; indicateurs) ; suite complète
  (18 échecs préexistants connus).
- V156 appliquée en local (deux fois : ré-exécutable).
- Parcours API de bout en bout en local avec JWT de test (RH, RH sans droit de date, encadrant, autre pays).
- Fronts : build de développement + build Docker de production ; pas de test navigateur (connexion Microsoft).

## Déploiement
1. daf360-sql V156 (hr) · 2. rh-service · 3. rh-frontend + shell. Reconnexion des utilisateurs (nouvelles permissions).
