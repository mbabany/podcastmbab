# 01 — Architecture

## Stack
| Domaine | Choix |
|---------|-------|
| Langage / UI | Kotlin, Jetpack Compose, Material 3 |
| SDK | minSdk 26, target/compile 35 |
| Lecture | Media3 ExoPlayer + `MediaSessionService` |
| Persistance | Room (données), DataStore Preferences (réglages) |
| Réseau | OkHttp, kotlinx.serialization (JSON), `XmlPullParser` (RSS) |
| Tâches de fond | WorkManager |
| Images | Coil |
| DI | Manuelle : `AppContainer` créé dans `PodcastMbabApp` |
| Transcription (P4) | whisper.cpp via NDK/CMake + JNI |

## Couches
```
ui (Compose screens + ViewModels)
   │  StateFlow
   ▼
data/repo  (PodcastRepository, DownloadRepository, ChapterRepository, SettingsRepository, AdRepository)
   │
   ├── data/db      (Room DAOs)
   └── data/remote  (ITunesApi, RssParser, ChapterJsonParser)

player/  PlaybackService ◄── MediaController ── ui/player
         SkipEngine, AudioEffects, PositionSaver
ads/     AdClassifier, Transcriber, AdDetectionWorker  (P4)
```

## Schéma Room (v1)
```
podcast(id PK, feedUrl UNIQUE, title, author, artworkUrl, description,
        subscribedAt, lastRefreshAt,
        speedOverride REAL NULL, skipIntroSecOverride INT NULL, skipOutroSecOverride INT NULL)

episode(id PK, podcastId FK, guid, title, description(HTML), pubDate, durationMs,
        audioUrl, chaptersUrl NULL, imageUrl NULL,
        positionMs, playedAt NULL, completed BOOL,
        downloadState(ENUM none|queued|running|done|failed), downloadProgress, localPath NULL)
        UNIQUE(podcastId, guid)

chapter(id PK, episodeId FK, idx, startMs, endMs, title, imageUrl NULL, url NULL,
        source ENUM(json|id3|description), isAd BOOL)

ad_segment(id PK, episodeId FK, startMs, endMs,
           source ENUM(chapter|manual|dai|transcript|model), confidence REAL, enabled BOOL)

transcript_segment(episodeId FK, startMs, endMs, text)   -- P4
```

## Décisions
- **D1** Pas de Hilt : projet mono-module, l'injection manuelle suffit.
- **D2** Le service de lecture est la source de vérité de la position ; il persiste lui-même (`PositionSaver`), l'UI ne fait que l'afficher.
- **D3** Le saut (intro/pubs) est fait dans le service (`SkipEngine`), pas l'UI, pour fonctionner écran éteint.
- **D4** Les fichiers téléchargés vont dans `filesDir/episodes/{episodeId}.{ext}` (privé, pas de permission stockage).
