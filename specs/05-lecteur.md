# 05 — Lecteur

## Objectif
Lecture fiable en arrière-plan, reprise exacte, contrôles rapides, vitesse et volume boost.

## User stories
- Je mets en pause, ferme l'app, la rouvre demain : ça reprend exactement là.
- J'avance de 30 s / recule de 15 s (valeurs réglables), y compris depuis la notification et mes écouteurs.
- J'écoute à 1,7× et ce podcast-là toujours à 1,3×.
- J'amplifie un podcast trop faible et je baisse celui qui est trop fort, chacun avec son propre réglage.

## Comportement
- **Service** : `PlaybackService : MediaSessionService` + ExoPlayer, attributs audio `CONTENT_TYPE_SPEECH`, gestion du focus audio, pause si casque débranché (`setHandleAudioBecomingNoisy(true)`).
- **Reprise** : `PositionSaver` écrit `positionMs` toutes les 5 s pendant la lecture, et immédiatement à pause / stop / changement d'épisode / `onTaskRemoved`. Au chargement, `seekTo(positionMs)`.
  - Option « reculer de 3 s à la reprise » si pause > 5 min (contexte).
  - Si `positionMs ≥ durée − 30 s` → épisode marqué terminé, prochain lancement repart à 0.
- **Avance / recul** : `seekForward(X)` / `seekBack(Y)` ; X ∈ {5,10,15,30,45,60,90}, Y idem ; défaut X=30, Y=15.
- **Mini-lecteur système** (notification, écran de verrouillage, réglages rapides) : boutons −Y s / ▶︎❚❚ / +X s. Ce sont des commandes de session personnalisées ; « précédent / suivant » ne sont pas proposés au système, si bien qu'Android 13+ place −Y/+X dans ces emplacements. Icônes et libellés suivent les réglages X/Y ; boutons média « suivant/précédent » des écouteurs mappés sur avance/recul (réglable).
- **Vitesse** : 0,5× à 3,0× pas 0,1, `PlaybackParameters(speed, pitch=1)`. Priorité : override podcast > défaut global. Le temps restant affiché tient compte de la vitesse.
- **Volume** : de −15 dB à +15 dB, global ou surchargé par podcast (`volumeDbOverride`). Au-dessus de 0 : `LoudnessEnhancer(audioSessionId)` (gain en mB), ré-attaché si `audioSessionId` change. En dessous de 0 : atténuation via `Player.volume = 10^(dB/20)`. La fenêtre Volume du lecteur propose « Seulement pour ce podcast ». Option « Normaliser les voix » via `DynamicsProcessing` (API ≥ 28) : compresseur + limiteur.
- **Mini-lecteur** : persistant en bas des écrans, pochette + titre + play/pause ; tap → lecteur plein écran.
- **File d'attente** : « Lire ensuite » / « Ajouter à la file » ; enchaînement automatique (réglable).
- **Minuterie de sommeil** : 15/30/45/60 min ou fin d'épisode/chapitre.

## Écran plein
```
┌──────────────────────────────┐
│          ┌────────┐          │
│          │ ▣ art  │          │
│          └────────┘          │
│  Titre de l'épisode          │
│  § Chapitre 3 : L'interview  │
│ ──●──|────|────■■──|──────── │  | = chapitres, ■ = pubs
│ 12:04                 -36:10 │
│  ⏮§   ⟲15   ▶︎/❚❚   30⟳   §⏭ │
│ [1.5×] [🔊+6dB] [☰ Chap.] [⏾] │
└──────────────────────────────┘
```

## Critères d'acceptation
- **AC1** Après pause puis kill de l'app, la reprise se fait à ±1 s de la position de pause.
- **AC2** Sans pause explicite (kill pendant lecture), la perte est ≤ 5 s.
- **AC3** ⟲/⟳ déplacent exactement de Y/X s, bornés à [0, durée].
- **AC4** La vitesse override d'un podcast s'applique automatiquement à ses épisodes.
- **AC5** Le volume (négatif ou positif) s'applique immédiatement ; la valeur par podcast prime sur la valeur globale et suit l'épisode suivant.
- **AC6** La lecture continue écran éteint ; contrôles disponibles dans la notification et sur l'écran de verrouillage.
- **AC7** Débrancher le casque met en pause.
- **AC8** Le mini-lecteur Android (notification / écran de verrouillage) affiche reculer de Y s, lecture/pause et avancer de X s, et ces boutons déplacent la lecture de Y / X secondes.
- **AC9** Une erreur réseau au lancement est retentée une fois automatiquement, sans message ; si la capture du streaming échoue encore, l'épisode est lu directement depuis son URL. Sinon le message indique la cause (ex. « HTTP 403 »).
