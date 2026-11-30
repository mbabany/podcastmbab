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

## Onglet « Téléchargés »
Accessible depuis la barre du bas. Il liste tous les épisodes dont l'état n'est pas `NONE`.
- **En cours** : d'abord les téléchargements en cours (barre de progression et %), puis ceux en attente (« réseau ou Wi-Fi requis »), puis les échecs (bouton Réessayer). Chaque ligne a un bouton Annuler.
- **Téléchargés** : triés par date de publication. Chaque ligne affiche la date de publication de l'épisode, la taille du fichier, la durée et l'état d'écoute (restant ou écouté), avec un bouton Lire et un bouton Supprimer le fichier.
- En-tête : l'espace total utilisé, et un bouton « Tout supprimer » avec confirmation.
- Un toucher sur une ligne ouvre le détail de l'épisode.
- Supprimer un fichier ne touche pas à la progression ni au statut écouté. Par défaut, le fichier part dans la **corbeille d'analyse** (spec 09 étape 3) : caché, au plus 2 par podcast, suppression définitive depuis Réglages › Bibliothèque de pubs.

```
┌──────────────────────────────┐
│ Téléchargements              │
│ En cours (2)                 │
│ ▣ Épisode 12  ▓▓▓▓░░ 64 %  ✕ │
│ ▣ Épisode 11  En attente   ✕ │
│ Téléchargés (3)  [Tout supp.]│
│ 412 Mo utilisés              │
│ ▣ Ép. 10 · 98 Mo · 48 min ▶ 🗑│
└──────────────────────────────┘
```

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
- **AC6** L'onglet Téléchargés affiche les téléchargements en cours avec leur progression, puis les épisodes téléchargés avec leur taille et l'espace total.
- **AC7** Supprimer un fichier depuis l'onglet conserve la position d'écoute et le statut « écouté ».
- **AC8** Annuler, Réessayer et Tout supprimer agissent sur l'état et les fichiers et sont reflétés immédiatement.
