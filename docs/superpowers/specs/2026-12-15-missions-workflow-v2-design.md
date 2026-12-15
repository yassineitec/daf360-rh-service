# Missions — circuit v2 (validation de la demande, page Missions à permissions, notification)

Date : 2026-12-15 · Branche `feature/missions-workflow-v2` (local) dans `C:\Temp\rh-mis` (rh-service),
`C:\Temp\rhf-mis` (rh-frontend), `C:\Temp\shell-mis` (shell), `C:\Temp\sql-mis` (daf360-sql).
État de départ : analyse du 2026-12-15 (mémoire `project-missions-module`).

## Décisions utilisateur
- « Missions en cours » → **« Missions »** ; visibilité par permissions : ses missions / toutes ; entités = **périmètre
  pays du rôle** + drapeaux de la barre. « Ses missions » = **créées par lui, ou dont il est le collaborateur, ou le
  responsable** (collaborateur).
- Page affiche **qui a créé** la mission.
- « Billeterie » → **« Frais des missions »**. Une mission créée arrive dans l'onglet **Demandes** « en attente de
  validation » ; la **billetterie** (RH_MANAGE_MISSION_BILLETERIE) la **valide** (→ À traiter) ou la **refuse** (motif).
- À traiter : saisie des frais puis **Soumettre pour approbation** (= validation RH existante → PENDING_FINANCE) ; la
  mission reste visible dans À traiter (« En attente d'approbation ») ; Finance la voit dans Validation des dépenses ›
  Missions (existant).
- Approbation finance → statut affiché **« Mission en cours »** ; **notification in-app + e-mail** au collaborateur
  concerné, avec les détails. (L'événement n'existait pas : MISSION_APPROVED supprimé en V91 faute de producteur.)
- Libre-service › Historique › onglet missions : **toutes les missions, tous statuts** (onglet renommé « Missions ») ;
  la popup « Mes missions » du Catalogue inchangée.
- Hypothèses validées par délégation : une mission approuvée **sort de À traiter après sa date de fin** ; onglet
  libre-service renommé « Missions ».

## Statuts
`PENDING_VALIDATION` (nouveau, à la création) → `PENDING_HR` (validée, à chiffrer) → `PENDING_FINANCE` → `APPROVED`
(« Mission en cours ») | `REJECTED_FINANCE`. Refus de la demande → `REJECTED_HR` (même statut final, note = motif).
Annulation par le planificateur : `PENDING_VALIDATION` ou `PENDING_HR`. Les missions déjà en `PENDING_HR` restent
« à chiffrer » (pas de reprise). Chevauchement : `PENDING_VALIDATION` bloque comme les autres statuts actifs.
Contrôle 4 yeux sur la validation de la demande (ni le collaborateur ni le planificateur).

## SQL — `db-rh/migration/V154__missions_workflow_v2.sql` (ré-exécutable)
- `CK_Mission_Status` recréée avec `PENDING_VALIDATION` ; DEFAULT du statut inchangé (le code pose le statut).
- Colonnes `missions.request_validated_by BIGINT NULL`, `request_validated_at DATETIMEOFFSET(6) NULL`.
- Permissions `RH_VIEW_MISSIONS` (accordée aux rôles ayant `RH_CREATE_MISSION`) et `RH_VIEW_ALL_MISSIONS` (accordée
  aux rôles ayant `RH_MANAGE_MISSION_BILLETERIE`).
- Événement `MISSION_APPROVED` (module RH, e-mail, entité `MISSION`), règle in-app + e-mail, destinataire `SUBJECT`.
  Variables : `{employeeName} {title} {startDate} {endDate} {destination} {responsable} {transport} {ticket} {hotel}
  {reservation} {cashPickupDate} {documentPickupDate} {actorName}`.

## rh-service
- `MissionStatus.PENDING_VALIDATION` ; création → PENDING_VALIDATION, trace « Mission planifiée ».
- `POST /{id}/request-validate` et `POST /{id}/request-reject` (billetterie, périmètre pays, 4 yeux ; refus motif
  obligatoire) ; `GET /pending-validation?paysId=` (file Demandes).
- Saisie/ajustement/validation des frais inchangés (PENDING_HR).
- `GET /api/hr/missions` (page Missions) : RH_VIEW_ALL_MISSIONS → toutes les missions du périmètre pays (× drapeaux
  `paysId`) ; sinon RH_VIEW_MISSIONS ou RH_CREATE_MISSION → créées par lui / collaborateur / responsable. Endpoint
  ouvert à ces trois permissions. `getById` : même règle de lecture en plus des règles actuelles.
- `GET /pending-hr` (À traiter) : PENDING_HR + PENDING_FINANCE + APPROVED dont `end_date >= aujourd'hui`.
- Finance approve/reject : périmètre pays (loadForDesk) — correction du trou de l'analyse.
- Approbation finance → `MISSION_APPROVED` (dispatchAfterCommit, subject = collaborateur, lien `/self-service`).
- `NotificationEntityType.MISSION`. `PermissionCatalog` + descriptions pour les 2 permissions.
- Tests unitaires MissionService (nouveau circuit, visibilité, 4 yeux, notification, périmètre finance).

## rh-frontend
- Libellés : menu/page « Missions » (ex « Missions en cours »), « Frais des missions » (ex « Billeterie »), statut
  APPROVED « Mission en cours », PENDING_VALIDATION « En attente de validation », PENDING_FINANCE « En attente
  d'approbation » dans À traiter.
- Routes/menu : `missions` + `missions/historique` accessibles avec RH_CREATE_MISSION | RH_VIEW_MISSIONS |
  RH_VIEW_ALL_MISSIONS ; bouton « Nouvelle mission » seulement avec RH_CREATE_MISSION.
- Page Missions : statuts ouverts = PENDING_VALIDATION, PENDING_HR, PENDING_FINANCE, APPROVED non terminée ;
  Historique = le reste (APPROVED terminée comprise). Colonne/ligne « Créée par » (cartes, tableau, détail).
- Frais des missions : onglet Demandes = missions en attente de validation (Valider / Refuser) + demandes des
  collaborateurs ; onglet À traiter = à chiffrer, en attente d'approbation, en cours.

## shell
- Historique › missions : tous statuts ; onglet renommé « Missions » ; libellés PENDING_VALIDATION / APPROVED.

## Plan (exécution)
1. SQL V154 + application locale. 2. rh-service (TDD) . 3. rh-frontend. 4. shell. 5. Conteneurs locaux + e2e API
   (création → demande → validation → frais → finance → notification) + contrôle écran. 6. Commits locaux (pas de push).
