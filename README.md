# podcastmbab

Lecteur de podcasts Android qui saute les pubs, avec un traitement **100 % local**.

- Spécifications : [`specs/`](specs/README.md). Les tests citent les critères d'acceptation (`// 06-chapitres AC3`).
- Stack : Kotlin, Jetpack Compose, Media3, Room, WorkManager. Détail dans [`specs/01-architecture.md`](specs/01-architecture.md).

## État d'avancement

| Phase | Contenu | État |
|-------|---------|------|
| 1 | Recherche iTunes, abonnements (pastilles de nouveautés), téléchargements (onglet dédié), lecteur (reprise, ±X/Y s, vitesse, volume −15/+15 dB par podcast), chapitres, sauvegarde | ✅ compilé, testé (Robolectric) |
| 2 | Réglages, saut des N premières / dernières secondes | ✅ compilé |
| 3 | Saut des pubs par segments (chapitres « sponsor », marquage manuel) | à faire |
| 4 | Pubs lues par l'animateur : whisper.cpp + heuristique, puis modèle | à faire |

## Compiler

Avec Android Studio : ouvrir le dossier, puis *Run*.

En ligne de commande, il faut le SDK Android (platform 35) et `ANDROID_HOME` défini :

```bash
./gradlew assembleDebug      # APK : app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest  # tests unitaires
```

## Organisation du code

```
app/src/main/java/com/podcastmbab/
  data/db/       Room : podcast, episode, chapter
  data/remote/   iTunes, RssParser, chapitres (JSON P2.0, ID3 CHAP, timestamps de la description)
  data/repo/     repositories, DataStore (réglages), DownloadWorker, RefreshWorker
  player/        PlaybackService (Media3), SkipEngine, AudioEffects, PlayerConnection
  ui/            écrans Compose (recherche, bibliothèque, podcast, épisode, lecteur, réglages)
```

## Installer une mise à jour

Installe le nouvel APK **par-dessus** l'ancien, sans désinstaller : tous les builds sont signés avec la même clé
(`app/signing/`), donc tes abonnements, ta progression et tes réglages sont conservés.
Avant de désinstaller ou de changer de téléphone : Réglages › Sauvegarde › Exporter.
