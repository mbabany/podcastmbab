# 09 — Pubs insérées : versions propres, comparaison, empreintes, saut de segments

## Objectif
Supprimer les pubs **insérées par le serveur** (insertion dynamique, ou DAI), qu'elles soient lues par un comédien ou **par l'animateur lui-même** : l'expérience montre qu'une bonne partie des pubs « lues par l'animateur » sont des enregistrements collés dynamiquement. Les pubs réellement enregistrées dans l'émission relèvent de la spec 10.

## Résultats de l'expérience du 30/11/2026 (6 podcasts)
| Podcast | Hébergeur | Mécanisme | Solution |
|---|---|---|---|
| Dunc'd On, 99% Invisible, This American Life | Simplecast | pubs insérées si l'URL contient les paramètres AdsWizz `awCollectionId` / `awEpisodeId` | **retirer ces paramètres** : version d'origine, durée égale à celle du flux |
| Zach Lowe Show (The Ringer) | Megaphone | pubs différentes à **chaque** requête (y compris pré-roll lu par l'animateur) | **comparer 2 téléchargements** |
| French History Podcast | Art19 | pubs selon le client ; ~2 min identiques pour tous (pub insérée de 71 s, pub lue par l'animateur de 57 s) | comparaison **+ bibliothèque d'empreintes** (blocs identiques entre épisodes) |
| Grands dossiers de l'Histoire (F. Ferrand) | Audiomeans | aucune insertion, aucune pub | — |

Toutes les insertions observées conservent les trames MP3 de l'émission **à l'identique** : la comparaison se fait sur les trames, à l'octet près, en moins d'une seconde.

## Étape 1 — Nettoyage d'URL (v0.4)
`AudioUrls.clean(url)` est appliqué à l'URL audio au moment de lire, de télécharger ou de lire les chapitres ID3. L'URL du flux reste intacte en base.
1. **Intermédiaires de mesure** (`pdst.fm`, `dts.podtrac.com`, `mgln.ai`, `pfx.vpixl.com`, `prefix.up.audio`, `pscrb.fm`, `tracking.swap.fm`, `chtbl.com`, `op3.dev`…) : ils ne font que rediriger, et l'URL réelle est écrite dans leur chemin. On les retire, y compris en chaîne (jusqu'à 4 relevés sur This American Life). Réglage « Contourner les intermédiaires de mesure », activé par défaut.
2. **Simplecast** (`*.simplecastaudio.com`) : on retire les paramètres `aw*`. Réglage « Version sans pubs insérées », activé par défaut.
3. **Repli** : si l'hébergeur refuse l'URL nettoyée (erreur 4xx), le téléchargement repart avec l'URL d'origine. Un téléchargement interrompu n'est jamais repris avec une autre URL, car les deux versions du fichier diffèrent.
4. Effet secondaire utile : sur une version propre, les chapitres ID3 et JSON sont alignés avec l'audio.

## Étape 2 — Comparaison de deux téléchargements (v0.5)
- Après chaque téléchargement, pour les hébergeurs sans version propre connue (Megaphone, Art19…) : second téléchargement avec un autre User-Agent et sans cookies. Autorisé en données mobiles par défaut (réglage « Autoriser en données mobiles »), désactivable (« Comparer avec un second téléchargement »).
- Les deux fichiers sont découpés en trames MP3, avec l'empreinte de chaque trame hors en-tête. On cherche les blocs communs par k-grammes de 8 trames, puis on garde une chaîne croissante de blocs.
- Une zone d'un fichier sans équivalent dans l'autre est une pub **si elle fait au moins 10 s**. En dessous, ce sont des artefacts de jonction : petites différences au point de collage, présentes des deux côtés, jusqu'à 3,4 s mesurés sur Bill Simmons. En v0.6.0, le seuil de 3 s faisait sauter ces artefacts « de 4 s » à la place des pubs.
- La seconde version est demandée avec le User-Agent d'Apple Podcasts : sur Bill Simmons, c'est la paire (app, Apple) qui révèle le plus de pubs différentes. Megaphone sert en grande partie les mêmes pubs à une même IP, et la bibliothèque rattrape le reste (blocs de 23 à 51 s retrouvés entre deux épisodes).
- Le fichier gardé est le plus court, sauf si l'épisode est déjà entamé ou en lecture (positions sauvegardées). Ses zones de pub deviennent des segments `dai` (confiance 0,9 : saut automatique), et toutes les zones (des deux versions) entrent dans la bibliothèque comme pubs confirmées.
- Contrôle : contenu commun proche de `itunes:duration`, sinon des pubs communes restent probablement (étape 3).

## Étape 3 — Bibliothèque d'empreintes (v0.5)
- Les blocs de 3 s ou plus **identiques entre deux épisodes différents** du même podcast, ou entre podcasts, sont des candidats : pubs répétées ou génériques.
- Chaque bloc est stocké sous la forme de la suite des empreintes de ses trames (`ad_fingerprint` : podcastId?, empreintes, durée, statut), quelques Ko.
- Statut : `ad` (confirmé ou appris), `jingle` (à garder, jamais sauté), `unknown` (à confirmer). **Par défaut, un bloc commun de 20 s ou plus est une pub (`ad`, sautée automatiquement) et un bloc plus court un générique (`jingle`, gardé)**. Le seuil est réglable de 5 à 90 s (`sharedAdMinSec`). Il valait 30 s en v0.5.1, mais les spots Ringer mesurés font 23 à 29 s ; l'utilisateur peut inverser (« Garder » / « C'est une pub »). `unknown` reste réservé aux détections futures (transcription, spec 10). Réponse « C'est une pub » / « Garder » depuis le lecteur, la page d'épisode ou la bibliothèque ; elle s'applique à tous les épisodes.
- **Corbeille d'analyse** : supprimer un téléchargement le déplace dans `filesDir/analysis/` (caché), au plus 2 par podcast (les plus anciens sont effacés). Les empreintes de trames (`filesDir/frames/`, ~300 Ko/h) sont gardées pour tous les épisodes analysés. « Vider la corbeille » (Bibliothèque de pubs) supprime définitivement les fichiers audio ; « Réinitialiser » oublie la bibliothèque.
- **Initialisation à l'abonnement** : l'app demande « Analyser les pubs de ce podcast ? ». Si oui : téléchargement des 3 derniers épisodes en corbeille d'analyse, empreintes, blocs communs. Les épisodes déjà téléchargés avant la v0.5 sont analysés au démarrage.
- Ensuite, un seul téléchargement suffit : chaque épisode téléchargé est comparé à la bibliothèque, et les correspondances `ad` deviennent des segments `fingerprint`.
- Limite : fichiers réencodés d'un seul tenant (Audiomeans, radios), où les blocs ne sont pas identiques à l'octet. Il faudra une empreinte audio robuste (spectrale, tolérante), à faire avec la spec 10.

## Streaming analysé (v0.6)
- **Principe** : à la lecture d'un épisode non téléchargé, l'app fait **une seule requête** vers l'hébergeur, ce qui fige une version assemblée, et télécharge cette version en entier en arrière-plan (`filesDir/stream/`). Le lecteur lit ce même fichier pendant qu'il arrive (`CaptureDataSource`, URI `pmcache://<id>`) : les octets analysés sont exactement ceux qu'on entend.
- **Dès ~3 Mo reçus** (~3 min d'audio, quelques secondes en pratique) : la bibliothèque est appliquée au début du fichier, ce qui couvre le pré-roll.
- **Capture complète** : analyse complète (comparaison avec une seconde version, si autorisée sur le réseau actuel, et blocs communs). Les coupures du milieu sont connues bien avant d'être atteintes.
- **Simplecast** : la version capturée est déjà sans pubs (URL nettoyée).
- **Données** : pas de double téléchargement pour l'écoute. L'épisode entier est toutefois téléchargé même si on n'en écoute qu'une partie. Réglage « Streaming analysé » (activé par défaut) pour revenir au streaming classique.
- **Démarrage paresseux** : la capture ne commence qu'à l'ouverture par le lecteur (pas pour toute la file d'attente).
- **Réutilisation** : une capture complète est relue directement à la reprise de l'écoute. « Télécharger » adopte la capture sans nouveau transfert. Au-delà de 5 captures, les plus anciennes vont dans la corbeille d'analyse (ou sont supprimées).
- **Streaming classique** (réglage désactivé) : chapitres « pub » et pubs manuelles seulement. Les segments `dai` / `fingerprint` ne s'appliquent pas, car la version change à chaque requête.

## Étape 4 — Moteur de saut de segments (v0.5)
- `ad_segment(id, episodeId, startMs, endMs, source = chapter|manual|dai|fingerprint|transcript|model, confidence, enabled)`.
- `SkipEngine` observe la position toutes les 250 ms (et à chaque `onPositionDiscontinuity`). En entrant dans un segment actif, saut à `endMs`, plus une snackbar « Pub sautée (0:47) · Annuler » pendant 5 s.
- Politique par source :

  | Source | Comportement |
  |---|---|
  | `chapter` (chapitre `isAd`) | automatique si `skipAdChapters` |
  | `manual` | toujours automatique |
  | `dai`, `fingerprint` | automatique si confiance ≥ 0,8 |
  | `transcript`, `model` | selon `skipDetectedAds` : automatique, ou bouton « Passer la pub ▶▶ » |
- Un segment n'est sauté qu'une fois par session. **Se placer soi-même dans une pub ne la fait pas sauter** : seek, « reculer », départ explicite (« Écouter » une pub, timestamp). Segments de même nature séparés de moins de 2 s fusionnés.
- **Petit bip** discret au saut (réglage « Son au saut d'une pub », activé par défaut).
- **Pub probable** (empreinte à confirmer) : pas de saut automatique ; le lecteur affiche « Passer / C'est une pub / Garder ».
- Page d'épisode : liste des pubs (début, fin, durée, origine, état) avec **Écouter** (lecture sans saut) et **Garder / Sauter**.
- **Annuler** : retour à `startMs`, segment ignoré pour la session. Après 3 annulations sur une même source pour un podcast, l'app propose de la désactiver pour ce podcast.
- **Marquage manuel** : menu ⋮ du lecteur › « Marquer une pub » (Début ici / Fin ici, ajustement ±5 s). Un segment manuel alimente la bibliothèque d'empreintes.
- Barre de progression : segments colorés (orange = automatique, pointillé = à confirmer). Liste des segments de l'épisode : début, fin, source, confiance, interrupteur, supprimer.

## Onglet Analyses (v0.6.1)
Sixième onglet de la barre du bas (seul le libellé de l'onglet actif s'affiche).
- **En cours** : captures de streaming analysé (progression en Mo), initialisations de podcast (WorkManager, tag `adbootstrap`), analyses d'épisodes en attente ou en cours.
- **Statistiques** : pubs repérées (nombre, durée) par méthode, analyses effectuées dont comparaisons, données consommées par les secondes versions, temps de calcul, contenu de la bibliothèque, corbeille d'analyse.
- **Par podcast** : hébergeur détecté, méthode appliquée, pubs trouvées, bouton « Analyser » (initialisation sur les 3 derniers épisodes).
- **Méthodes** : explication courte de chaque méthode.
- **Historique** : journal `ad_analysis_log` (base v6). Pour chaque analyse : date, type (téléchargement, streaming, début du streaming, initialisation), hébergeur, version sans pubs, comparaison et Mo, pubs insérées, reconnues, nouveaux blocs, durée sautée, temps de calcul, erreur. Lien vers les pubs de l'épisode.

## Critères d'acceptation
- **AC1** Les intermédiaires de mesure sont retirés, y compris en chaîne (URL réelles de 99% Invisible, This American Life, Zach Lowe et French History en test).
- **AC2** Pour Simplecast, les paramètres `aw*` sont retirés et les autres conservés ; aucun autre hébergeur n'est modifié.
- **AC3** Si l'URL nettoyée renvoie une erreur 4xx, le téléchargement réussit avec l'URL d'origine.
- **AC4** Chaque réglage (intermédiaires, version sans pubs) désactive son étape.
- **AC5** La comparaison de deux versions d'un épisode Megaphone retrouve pré-roll, coupures et post-roll, et ignore les artefacts de moins de 3 s.
- **AC6** Un bloc identique entre deux épisodes Art19 est enregistré dans la bibliothèque puis reconnu dans un troisième épisode, sur un seul téléchargement.
- **AC7** Un segment manuel [60 s, 120 s) est sauté ; « Annuler » revient à 60 s et le segment n'est plus sauté dans la session.
- **AC8** Un chapitre « Sponsor » est sauté si `skipAdChapters`, ignoré sinon. Un seek manuel dans un segment ne déclenche pas de saut.
- **AC9** Un bloc commun plus court que `sharedAdMinSec` (20 s) est classé générique et n'est pas sauté ; au-delà, il est sauté automatiquement et peut être gardé.
- **AC15** Les artefacts de jonction (zones < 10 s des deux côtés) ne sont jamais des pubs.
- **AC17** (v0.7) Empreinte du son : un passage réencodé (bruit, volume, décalage) présent dans deux épisodes est retrouvé ; 10 s minimum, ≤ 5 min ; ≥ seuil `sharedAdMinSec` = pub, sinon générique ; reconnu ensuite dans un autre épisode (60 % du motif au moins). Pas de doublon avec un segment déjà trouvé à l'octet près. Validé sur Zach Lowe Show : pub de 2:08 → 2:51 retrouvée dans les deux épisodes précédents.
- **AC21** (v0.7.6) Vitesse de l'empreinte du son : le fichier est décodé en 2 à 4 tranches de temps en parallèle (un extracteur, un décodeur et un calcul par tranche), recollées à leur place exacte (`Slices.join`, testé : une pub à cheval sur une jointure est retrouvée à la bonne position) ; FFT réelle de taille N/2 sur les seules fréquences utiles (99,999 % de bits identiques, calcul 3,6 → 2,3 s pour 97 min sur JVM). L'Historique affiche le temps de chaque étape (trames, seconde version et sa taille, comparaison, bibliothèque, son décodé, bibliothèque son, total).
- **AC20** (v0.7.4) La file d'analyse est vidée par un service au premier plan (type « traitement média » sur Android 15+, sinon « synchronisation de données »), avec une notification qui montre l'épisode et l'étape. Il est lancé quand l'app est visible (ouverture, « Analyser », téléchargement terminé app ouverte) et continue hors de l'app. Si Android refuse (app en arrière-plan sans exemption batterie, quota de premier plan épuisé), une tâche ordinaire prend le relais, et l'onglet Analyses le signale. L'onglet propose d'exempter l'app de l'optimisation de batterie (avec l'indication HONOR « Lancement d'applications »). Constat : sans premier plan, le décodage d'un épisode passait de moins d'une minute à environ 5 minutes en arrière-plan.
- **AC19** (v0.7.2) File d'analyse unique : une seule tâche WorkManager traite les épisodes en attente un par un (le plus récent d'abord), pour ne pas retarder les vrais téléchargements ; les comparaisons qui exigent le Wi-Fi sont reportées et la file reprend quand il revient. Chaque analyse et initialisation affiche son étape et sa progression (octets téléchargés, % de décodage), aussi dans l'onglet Téléchargés (« Pour l'analyse des pubs »). Bouton « Annuler » par analyse, « Tout annuler » ; une analyse annulée (état CANCELLED) n'est pas relancée automatiquement ; annuler un épisode n'arrête pas la file.
- **AC18** (v0.7.1) Les analyses en attente suivent les réglages actuels : changer « comparaison en données mobiles » remet en file les analyses et initialisations en attente avec la nouvelle exigence réseau (et relance celles qui ont été perdues). L'onglet Analyses dit la vraie raison de l'attente : « dans la file (une analyse à la fois) », « en attente du Wi-Fi », « en attente de réseau ». Les analyses tournent au premier plan (notification), sans limite de 10 min.
- **AC16** (v0.6.2) L'URL réellement téléchargée est retenue (`episode.sourceUrl`). Pour un hébergeur à version propre (Simplecast), un fichier pris avec pubs (avant le nettoyage, repli sur l'URL d'origine, origine inconnue et taille ≠ version propre) est comparé à la version propre : ses pubs deviennent des zones « comparaison » et la version propre le remplace s'il n'est pas commencé. Au premier lancement de la v0.6.2, ces fichiers sont réanalysés une fois. L'Historique dit pourquoi il y a eu comparaison ou non.
- **AC10** Supprimer un téléchargement le place en corbeille d'analyse (2 au plus par podcast) ; « Vider » le supprime définitivement.
- **AC11** À l'abonnement, l'analyse est proposée une fois ; si elle est acceptée, les blocs communs aux 3 derniers épisodes sont dans la bibliothèque.
- **AC12** En streaming analysé, le lecteur lit la capture pendant son téléchargement (y compris après un seek) et les segments `dai` / `fingerprint` s'appliquent. En streaming classique, seuls chapitres et pubs manuelles s'appliquent.
- **AC13** Une bibliothèque contenant le pré-roll le fait sauter en streaming analysé dès les premières secondes.
- **AC14** « Télécharger » un épisode entièrement capturé ne refait aucun transfert.

## Empreinte du son (v0.7)
Constat (Zach Lowe Show, 30/11) : une pub enregistrée de ~42 s revient vers 2:10 dans trois épisodes, mais **jamais identique à l'octet** : elle est intégrée à l'enregistrement puis réencodée avec l'épisode. Ni la comparaison ni la bibliothèque de trames ne la voient.

- **Calcul** (`ads/AudioPrint.kt`, `ads/AudioDecoder.kt`) : décodage MediaCodec au fil de l'eau, mono, rééchantillonné à 5512 Hz ; fenêtres de 1024 échantillons tous les 256 (≈ 46 ms) ; 33 bandes logarithmiques de 300 à 2000 Hz ; un mot de 32 bits par pas (méthode Haitsma-Kalker). Gardée dans `files/audioprints/<id>.pmap` (≈ 0,5 Mo pour 2 h), même après suppression de l'audio.
- **Recherche** (`AudioMatcher`) : votes par décalage à partir de demi-mots de 16 bits identiques, puis vérification du taux de bits différents sur des fenêtres de ~3 s (≤ 30 %), bords affinés à ~0,75 s, morceaux d'un même passage recollés.
- **Bibliothèque** : empreintes `method = audio` dans `ad_fingerprint` ; segments `AdSource.AUDIO` (mêmes règles que la bibliothèque de trames : saut auto si pub, « Garder » possible, valables seulement pour le fichier local ou la capture).
- **Marquage manuel** : une pub marquée à la main est apprise aussi en empreinte du son.
- **Mise à jour** : au premier lancement de la v0.7, l'empreinte du son des épisodes déjà présents est calculée (sans nouvelle comparaison réseau).
- **Réglage** : « Empreinte du son » (activé par défaut).
- **Limite** : une pub vraiment lue en direct, différente à chaque épisode, reste invisible (phase 4, transcription).
