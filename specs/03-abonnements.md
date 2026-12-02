# 03 — Abonnements & bibliothèque

## Objectif
Gérer les podcasts suivis et leurs épisodes, toujours à jour.

## User stories
- Je vois tous mes podcasts sous forme de grille (pas de rangée « Reprendre » : le mini-lecteur suffit, v0.6.2).
- J'ouvre un podcast et vois ses épisodes, du plus récent au plus ancien, avec leur état.
- Je tire vers le bas pour rafraîchir.
- Je vois un fil « Nouveautés » des épisodes publiés depuis mon abonnement, que je peux vider.

## Comportement
- **Parsing RSS** (`RssParser`) : `channel/title`, `itunes:author`, `itunes:image@href` | `image/url`, `description`;
  par `item` : `guid` (sinon `enclosure@url`), `title`, `description` | `content:encoded` (le plus long), `pubDate` (RFC 822), `itunes:duration` (`HH:MM:SS`, `MM:SS` ou secondes), `enclosure@url`, `itunes:image@href`, `podcast:chapters@url`.
- **Rafraîchissement** : manuel (pull-to-refresh) et périodique (`RefreshWorker`, toutes les 24 h par défaut, réglable de 1 h à 48 h, réseau requis). Upsert par `(podcastId, guid)` ; on ne touche jamais `positionMs`, `completed`, `downloadState` existants.
- **Nouveaux épisodes** : à l'abonnement, aucun épisode n'est marqué nouveau. Seuls les épisodes apparus lors d'un rafraîchissement ultérieur ont `isNew = true`.
- **Onglet Nouveautés** : liste les épisodes `inInbox = true`, c'est-à-dire arrivés lors d'un rafraîchissement après l'abonnement (jamais ceux présents à l'abonnement). Bouton « Tout effacer » (avec confirmation) et, par épisode, « Retirer des nouveautés » dans le menu ⋮. Indépendant de la pastille : ouvrir le podcast efface la pastille mais laisse l'épisode dans les Nouveautés.
- **Pastille** : sur la grille de la bibliothèque, chaque podcast affiche le nombre de ses nouveaux épisodes. Ouvrir le podcast efface la pastille (`isNew = false`) ; les épisodes restent étiquetés « Nouveau » pendant cette visite.
- **États d'épisode** : Nouveau (`isNew`), En cours (barre de progression + temps restant), Terminé (grisé, ✓), Téléchargé (icône ⬇︎ pleine).
- **Actions sur un épisode** : Lire, Télécharger / Supprimer le téléchargement, Marquer lu / non lu, Ouvrir le détail.
- **Désabonnement** : confirmation, supprime podcast, épisodes, chapitres, segments et fichiers téléchargés.

## Cas limites
- Épisode sans enclosure → ignoré.
- Dates invalides → `pubDate = 0`, trié en fin.
- Flux qui change de `guid` pour tous les épisodes → doublons possibles, acceptés en v1.
- Redirection HTTP 301 permanente du flux → mise à jour de `feedUrl`.

## Écrans
```
Bibliothèque                 Podcast
┌──────────────────────┐     ┌──────────────────────────────┐
│ ▣  ▣  ▣              │     │ ▣ Le Code a changé           │
│ ▣  ▣  ▣              │     │   France Inter  [⚙] [Désab.] │
│                      │     ├──────────────────────────────┤
│ [Biblio][Nouveaux][⚙]│     │ 12 nov · 48 min      ⬇  ▶    │
└──────────────────────┘     │ Titre épisode                │
                             │ ▓▓▓▓░░░░ 22 min restantes    │
                             └──────────────────────────────┘
```

## Critères d'acceptation
- **AC1** Le parseur extrait correctement titre, audio, durée (3 formats), date et `podcast:chapters` d'un flux d'exemple.
- **AC2** Un rafraîchissement n'écrase pas la position ni l'état de téléchargement.
- **AC3** Les épisodes sont triés par date décroissante.
- **AC4** Le désabonnement supprime aussi les fichiers téléchargés.
- **AC5** Le rafraîchissement périodique ajoute les nouveaux épisodes sans action utilisateur.
- **AC6** Juste après l'abonnement, aucun épisode n'est « Nouveau » et aucune pastille n'apparaît.
- **AC8** L'onglet Nouveautés est vide juste après un abonnement ; « Tout effacer » le vide ; « Retirer des nouveautés » retire un seul épisode.
- **AC7** Un rafraîchissement qui trouve N épisodes inédits affiche une pastille « N » sur le podcast ; elle disparaît dès qu'on ouvre le podcast.
- **AC9** La page d'un podcast propose deux filtres combinables : « Téléchargés » (fichier présent) et « Non lus » (épisodes non terminés, les épisodes commencés restent).
