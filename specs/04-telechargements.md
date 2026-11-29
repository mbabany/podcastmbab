# 04 — Téléchargements

## Objectif
Écouter hors ligne et permettre l'analyse audio (phase 4).

## User stories
- Je télécharge un épisode et vois la progression.
- Les nouveaux épisodes de certains podcasts se téléchargent automatiquement en Wi-Fi.
- Les épisodes terminés sont supprimés automatiquement pour libérer de l'espace.

## Comportement
- `DownloadWorker` (WorkManager, unique par épisode) : OkHttp, écriture dans `filesDir/episodes/{id}.part` puis renommage atomique.
- Reprise : header `Range` si `.part` existe et le serveur renvoie 206.
- Progression publiée via `setProgress` + colonne `downloadProgress` (0–100), notification de premier plan.
- Contraintes : réseau requis ; si réglage « Wi-Fi seulement » → `UNMETERED`.
- Lecture : si `localPath` existe → URI fichier, sinon URL distante (streaming).
- Auto-download (réglage par podcast, désactivé par défaut) : après refresh, enfile les nouveaux épisodes.
- Auto-suppression (réglage global, activé par défaut) : supprime le fichier quand l'épisode est terminé (+24 h de grâce).

## Cas limites
- Espace insuffisant → échec, état `failed`, message.
- Annulation → supprime `.part`, état `none`.
- Suppression d'un fichier en cours de lecture → bascule en streaming à la même position.

## Critères d'acceptation
- **AC1** La progression s'affiche et atteint 100 % ; l'icône passe à « téléchargé ».
- **AC2** Un épisode téléchargé se lit en mode avion.
- **AC3** Un téléchargement interrompu reprend sans repartir de zéro (si Range supporté).
- **AC4** « Wi-Fi seulement » empêche le téléchargement en données mobiles.
- **AC5** Un épisode terminé téléchargé est supprimé après 24 h si l'auto-suppression est active.
