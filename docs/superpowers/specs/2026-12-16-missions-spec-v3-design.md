# Missions — v3 : alignement sur la « Spécification fonctionnelle – Module Gestion des missions »

Date : 2026-12-16 · Branche `feature/missions-spec-v3` (local, pas poussée) dans `C:\Temp\rh-v3` (rh-service),
`C:\Temp\rhf-v3` (rh-frontend), `C:\Temp\shell-v3` (shell), `C:\Temp\factf-v3` (facturation-frontend),
`C:\Temp\sql-v3` (daf360-sql).
Point de départ : circuit v2 (`2026-12-15-missions-workflow-v2-design.md`), fusionné dans main/master.
Source : `Specification Gestion des missions (1).docx` (fournie par l'utilisateur, §1 à §11, RG01 à RG13).

## Décisions de l'utilisateur (2026-12-16)
1. Droits **par rôle** (pas utilisateur par utilisateur) : l'administrateur crée les rôles voulus et les attribue.
2. Justificatifs **stockés en local** (`app.storage-path`, comme les justificatifs d'absence) ; SharePoint plus tard.
3. Tout ce qui n'est pas dans la spécification est **supprimé** : demandes de modification / d'annulation du
   collaborateur (onglet « Demandes des collaborateurs »), annulation de mission par le RH, onglet « Demandes » de
   Frais des missions, responsable de mission, adresse, avance.
4. **Pas de contrôle à quatre yeux sur la décision RH** (le créateur peut valider). **Quatre yeux côté finance** :
   l'utilisateur qui a soumis les frais ne peut pas les valider ni les refuser.
5. Frais **modifiables après « Validé financièrement »** : toute modification les remet en **Brouillon** (à
   resoumettre). Pendant « En attente de validation financière », ils sont verrouillés.
6. Les missions existantes sont **converties** automatiquement (voir « Migration des données »).

## Statuts

Deux statuts distincts (§8.2) :

**Mission** (`missions.status`)

| Code | Libellé | Signification |
|---|---|---|
| `PENDING_VALIDATION` | En attente de validation RH | Créée ou reportée, en attente de décision RH |
| `VALIDATED` | Validée | Approuvée ; frais saisissables |
| `REFUSED` | Refusée | Rejetée (motif obligatoire) ; aucun frais possible |
| `COMPLETED` | Terminée | Validée, date de retour passée (automatique, RG13) |

**Frais** (`missions.expense_status`, NULL = aucun frais saisi, affiché « Non saisis »)

| Code | Libellé |
|---|---|
| `DRAFT` | Brouillon |
| `PENDING_FINANCE` | En attente de validation financière |
| `FINANCE_VALIDATED` | Validé financièrement |

Transitions :

| Action | Avant | Après | Saisie obligatoire | Droit |
|---|---|---|---|---|
| Créer | — | `PENDING_VALIDATION` | — | `RH_CREATE_MISSION` |
| Valider | `PENDING_VALIDATION` | `VALIDATED` (+ notification) | — | `RH_VALIDATE_MISSION` |
| Refuser | `PENDING_VALIDATION` | `REFUSED` | motif | `RH_REFUSE_MISSION` |
| Reporter | `PENDING_VALIDATION`, `VALIDATED` | `PENDING_VALIDATION` | nouvelles dates + motif | `RH_POSTPONE_MISSION` |
| Modifier | `PENDING_VALIDATION` (tout), `VALIDATED` (sauf collaborateur et dates : passer par Reporter) | inchangé | — | `RH_EDIT_MISSION` |
| Terminer (job) | `VALIDATED` et `end_date < aujourd'hui` | `COMPLETED` | — | système |
| Enregistrer les frais | mission `VALIDATED`/`COMPLETED`, frais NULL/`DRAFT`/`FINANCE_VALIDATED` | `DRAFT` | — | `RH_MANAGE_MISSION_BILLETERIE` |
| Soumettre les frais | `DRAFT` (≥ 1 ligne) | `PENDING_FINANCE` | — | `RH_MANAGE_MISSION_BILLETERIE` |
| Valider les frais | `PENDING_FINANCE` | `FINANCE_VALIDATED` | — | `FACT_APPROVE_MISSION_COST`, ≠ soumetteur |
| Refuser les frais | `PENDING_FINANCE` | `DRAFT` | motif | `FACT_APPROVE_MISSION_COST`, ≠ soumetteur |

Report d'une mission validée dont les frais sont `PENDING_FINANCE` : les frais reviennent en `DRAFT` (ils sortent
de la file finance, RG01/RG03). Des frais `FINANCE_VALIDATED` restent tels quels. À la revalidation, le
collaborateur est renotifié avec les nouvelles dates (RG09).

## Données — migration `V155__missions_spec_v3.sql` (daf360-sql, db-rh)
Re-exécutable, appliquée **avant** rh-service.
- `missions` : nouvelles colonnes `expense_status`, `expense_currency` (char 3), `expense_submitted_by`,
  `expense_submitted_at`, `decided_by`, `decided_at`, `decision_reason` ; `CK_Mission_Status` = les 4 codes ;
  `CK_Mission_ExpenseStatus`. Colonnes v1/v2 conservées (non lues) : `hr_*`, `request_validated_*`, `cancelled_*`,
  responsable, adresse.
- `mission_expense_lines` (nouvelle) : `id`, `mission_id`, `category` (`TRANSPORT`, `LODGING`, `MEALS`,
  `PER_DIEM`, `OTHER` — §5.2), `description`, `amount` decimal(18,4) > 0, `expense_date`, `comment`,
  `attachment_path`, `attachment_name`, `attachment_content_type`, `created_by/at`, `updated_by/at`.
  Le total est calculé (somme des lignes), jamais stocké.
- `mission_changes` (nouvelle, RG02/RG10) : `id`, `mission_id`, `field`, `old_value`, `new_value`,
  `actor_user_id`, `created_at`. Une ligne par champ modifié (création exclue), y compris les dates d'un report.
- `mission_status_history` : nouvelle colonne `kind` (`MISSION` par défaut, `EXPENSES`) pour tracer aussi les
  décisions sur les frais (RG04, RG12). Le motif va dans `notes`.
- `mission_expenses` (fiche à champs fixes v1/v2) : convertie en lignes puis plus lue ; table conservée.
- `mission_change_requests` : plus lue ; table conservée.

### Migration des données
| Ancien statut | Mission | Frais |
|---|---|---|
| `PENDING_VALIDATION` | `PENDING_VALIDATION` | NULL |
| `PENDING_HR` | `VALIDATED` | `DRAFT` si une fiche existe, sinon NULL |
| `PENDING_FINANCE` | `VALIDATED` | `PENDING_FINANCE` |
| `APPROVED` | `VALIDATED`, ou `COMPLETED` si `end_date` passée | `FINANCE_VALIDATED` |
| `REJECTED_FINANCE` | `VALIDATED` | `DRAFT` |
| `REJECTED_HR`, `CANCELLED` | `REFUSED` (`decision_reason` = ancien motif) | inchangé |

`decided_by/at` repris de `request_validated_*` puis `hr_validated_*` ; `expense_submitted_by/at` de
`hr_validated_*`. Montants de `mission_expenses` → lignes datées du `start_date`, devise → `expense_currency` :
`ticket_cost` → TRANSPORT (compagnie + n° billet), `lodging_cost` → LODGING (hôtel), `mission_allowance` →
PER_DIEM, `visa_fees` / `insurance_fees` / `other_fees` → OTHER (libellé). L'avance n'est pas une dépense : non
reprise.

### Permissions (§2.2, axe 2)
| Action de la spécification | Code |
|---|---|
| Ajouter une mission | `RH_CREATE_MISSION` (existant) |
| Consulter les missions | `RH_VIEW_MISSIONS` / `RH_VIEW_ALL_MISSIONS` (existants, voir périmètre) |
| Modifier une mission | `RH_EDIT_MISSION` (nouveau) |
| Valider une mission | `RH_VALIDATE_MISSION` (nouveau) |
| Refuser une mission | `RH_REFUSE_MISSION` (nouveau) |
| Reporter une mission | `RH_POSTPONE_MISSION` (nouveau) |
| Affecter et valider les frais | `RH_MANAGE_MISSION_BILLETERIE` (existant, libellé renommé) |
| Valider / refuser les frais (finance) | `FACT_APPROVE_MISSION_COST` (existant) |

V155 accorde EDIT / VALIDATE / REFUSE / POSTPONE aux rôles qui ont `RH_MANAGE_MISSION_BILLETERIE` (ceux qui
validaient en v2), et EDIT aux rôles qui ont `RH_CREATE_MISSION`.

**Périmètre (axe 1)**, combiné à chaque action (§2.2, RG07) :
- `RH_VIEW_ALL_MISSIONS` → missions des pays du rôle ; rôle en mode `ALL` = **toutes les missions**, mode
  `LIST`/`OWN` = **missions par pays** ;
- sinon `RH_VIEW_MISSIONS` ou `RH_CREATE_MISSION` → **missions personnelles** = créées par l'utilisateur
  (la v2 incluait aussi celles dont il est collaborateur ou responsable : retiré, conforme au §2.2).
- Finance : missions des pays du rôle (déjà en v2).
Une action hors périmètre répond 404 (la mission « n'existe pas » pour l'utilisateur).

## Notification (§3.3, §7, RG06, RG09)
L'événement `MISSION_APPROVED` (V154) est **déplacé de l'approbation finance vers la validation RH**, et renvoyé à
chaque revalidation. Libellé « Mission validée ». Variables : `{employeeName} {title} {type} {destination}
{startDate} {endDate} {duration} {details} {actorName}`. V155 réécrit les modèles in-app / e-mail uniquement s'ils
contiennent encore la variable v2 `{ticket}` (pour ne pas écraser un modèle personnalisé).

## API rh-service (`/api/hr/missions`)
Supprimés : `/pending-validation`, `/{id}/request-validate`, `/{id}/request-reject`, `/pending-hr`,
`/{id}/hr-validate`, `/{id}/hr-reject`, `/{id}/cancel`, `/change-requests…`, `/my/{id}/change-request`,
`/my/{id}/cancel-request`, `PUT /{id}/expenses` (fiche fixe).

| Méthode | Chemin | Droit |
|---|---|---|
| GET | `` (filtres `employeeId, paysId, scope, from, to, status`) | VIEW / VIEW_ALL / CREATE |
| GET | `/calendar?from&to&…mêmes filtres` | idem |
| GET | `/{id}` (détail + historique statuts + modifications + lignes de frais) | idem ou BILLETERIE / finance |
| POST | `` | CREATE |
| PUT | `/{id}` | EDIT |
| POST | `/{id}/validate` | VALIDATE |
| POST | `/{id}/refuse` `{reason}` | REFUSE |
| POST | `/{id}/postpone` `{startDate,endDate,reason}` | POSTPONE |
| GET | `/expenses` (missions `VALIDATED`/`COMPLETED` du périmètre) | BILLETERIE |
| PUT | `/{id}/expenses` `{currency, lines[]}` → `DRAFT` | BILLETERIE |
| POST | `/{id}/expenses/submit` | BILLETERIE |
| POST | `/{id}/expenses/lines/{lineId}/attachment` (multipart) | BILLETERIE |
| GET | `/{id}/expenses/lines/{lineId}/attachment` | BILLETERIE ou finance |
| GET | `/pending-finance` | finance |
| POST | `/{id}/finance-approve` / `/{id}/finance-reject` `{notes}` (motif obligatoire au refus) | finance |
| GET | `/my`, `/my/{id}`, `/my/calendar` | collaborateur : missions `VALIDATED`/`COMPLETED` uniquement |

Justificatifs : `{app.storage-path}/missions/{missionId}/{lineId}-{uuid}.{ext}`, types pdf/jpg/png, 10 Mo max,
même code que les justificatifs d'absence ; supprimés du disque quand la ligne est supprimée.

`PresenceStatusJob` (06:00) : `ON_MISSION` calculé sur `VALIDATED`/`COMPLETED` (au lieu de `APPROVED`) ;
un nouveau `MissionCompletionJob` (00:15) passe `VALIDATED` → `COMPLETED` quand `end_date < aujourd'hui`
(historique, acteur NULL).

## Écrans

### rh-frontend — menu RH › Missions (§2.1)
- **Gestion des missions** (`/rh/missions`) : liste (colonnes §3.1 : collaborateur, pays, type, destination,
  départ, retour, objet, créée par, statut, actions) en tableau / cartes ; filtres collaborateur, pays, type,
  période, statut ; montre `PENDING_VALIDATION` et `VALIDATED` par défaut. **Boutons Valider / Refuser / Reporter /
  Modifier dans la carte et la ligne**, selon les droits et le statut (c'était la demande initiale). Bascule
  **Calendrier** : grille mensuelle maison (pas de dépendance), navigation mois par mois, une barre par mission sur
  sa période, couleur nationale / internationale, refusées affichées (masquables par le filtre Statut), clic →
  détail. Formulaire de création (§3.2) : collaborateur, pays de rattachement (lecture seule, du collaborateur),
  type, pays de destination, ville, départ, retour, objet, commentaire.
- **Historique des missions** (`/rh/missions/historique`) : toutes les missions du périmètre, tous statuts, avec
  créée par et décidée par ; le détail montre la chronologie complète (statuts + modifications champ par champ,
  ancienne → nouvelle valeur). Lecture seule.
- **Frais des missions** (`/rh/missions/frais`, l'ancien `/rh/billeterie` redirige) : missions `VALIDATED` /
  `COMPLETED` (colonnes §5.1 : collaborateur, destination, type, dates, durée, statut des frais, total, devise).
  Éditeur : choix de la devise (TND, EUR, USD, EGP), lignes (type, description, montant, date, justificatif,
  commentaire), total automatique, **Enregistrer en brouillon** / **Soumettre pour validation** ; motif du
  dernier refus finance affiché. Onglets « Demandes » et « Demandes des collaborateurs » supprimés.

### facturation-frontend — Financier › Validations des dépenses › Missions (§6)
Colonnes §6.1 (collaborateur, pays, destination, type, dates, total, devise, soumis par, statut) ; détail ligne
par ligne avec ouverture des justificatifs ; Valider / Refuser (motif obligatoire). Le refus renvoie en brouillon.

### shell — Self-Service › Missions (§7)
Lecture seule : objet, type, destination, départ, retour, durée, statut, commentaire, pour les missions validées
ou terminées. Boutons de demande de modification / d'annulation supprimés.

## Nettoyage
- daf360-sql : `git rm` des deux scripts de test locaux arrivés dans master avec la v2
  (`one-off/hr/2026-12-16_local_accept_mission_request.sql`, `..._local_reassign_mission_employee.sql`).
- Libellés FR/EN, pages d'aide (guide) et libellés de permissions mis à jour.

## Tests
- rh-service : tests unitaires `MissionService` (chaque transition autorisée / refusée, périmètre personnel / pays
  / tous, quatre yeux finance, report avec frais en attente, modification tracée, notification à chaque
  validation, job de clôture) ; suite complète (18 échecs préexistants connus sur main).
- V155 appliquée en local, puis vérification de la conversion sur les missions locales.
- Parcours API complet en local avec des JWT de test (créer → valider → reporter → revalider → frais brouillon →
  soumettre → refus finance → corriger → soumettre → valider finance → modifier → brouillon).
- Fronts : build Docker de production (jamais `ng build` dans un dépôt servi). Navigateur non vérifiable
  (connexion Microsoft).

## Ordre de déploiement
1. daf360-sql V155 (hr) · 2. rh-service · 3. rh-frontend, shell, facturation-frontend. Reconnexion des
utilisateurs (nouvelles permissions dans le jeton).
