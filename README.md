# Hikari

Inoffizieller Crunchyroll-Client für Android (iOS/iPadOS in Arbeit) auf Basis von Kotlin Multiplatform.

> **Inoffiziell.** Hikari ist ein privates Projekt und steht in keiner Verbindung zu Crunchyroll, LLC
> oder Sony. „Crunchyroll“ ist eine Marke ihrer Inhaber. Zum Ansehen ist ein **eigenes Crunchyroll-Abo**
> nötig. Hikari **umgeht kein DRM**: Videos werden ausschließlich vom DRM-System des Geräts entschlüsselt
> (Widevine über Android), es werden keine Schlüssel ausgelesen, nichts aufgenommen und **nichts
> heruntergeladen**. Im Repository sind keine Crunchyroll-Logos oder -Artworks enthalten.
>
> *Unofficial client, not affiliated with Crunchyroll, LLC or Sony. Requires your own Crunchyroll
> subscription. No DRM circumvention, no key extraction, no recording, no downloads.*

## Stand

- **Phase 1:** Login + Profilauswahl (PIN-geschützte Profile), Home, Suche, Serien-Detail, Einstellungen, Demo-Modus.
- **Phase 2:** Player (Media3, Widevine L1, Skip-Events, nächste Folge, Gesten, Bild-in-Bild, Fortschritts-Sync).
- **Phase 3a:** „Meine Liste“ (Watchlist, Verlauf, Gesehen), optionale AniList-Synchronisation.
- **Phase 3b:** ASS-Untertitel mit libass, optionales Upscaling (Anime4K, FSR 1) über Widevine L3.
- **In Arbeit:** iOS/iPadOS-App in SwiftUI auf dem gemeinsamen KMP-Kern (Installation per Feather, iOS 18+).

## Module

| Modul | Art | Inhalt |
| --- | --- | --- |
| `:core:model` | KMP | Domain-Modelle |
| `:core:api` | KMP | Ktor-Client, `ClientProfile`, Auth/`TokenManager`, Endpunkte, Fehler, `ResponseShapeRecorder`, AniList |
| `:core:data` | KMP (jvm + android) | Session, Credential-Cache, Room-Cache (pro Konto/Profil), DataStore, Bibliothek, AniList-Sync, Demo-Daten, Koin |
| `:app` | Android | Compose/Material 3 Expressive, Screens, Player, Upscaling; `src/debug` = Entwickler-Tools |
| `:libass-native` | Android-Bibliothek | libass aus Quellcode (Submodul `libass-cmake`), FriBidi als eigene `libfribidi.so` |

## Bauen

```bash
git clone --recurse-submodules https://github.com/jackderganove-sudo/Hikari.git
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
./gradlew :core:api:jvmTest :core:data:jvmTest :app:testDebugUnitTest   # Unit-Tests
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

Für `:libass-native` werden Android-NDK 30, CMake 3.22, autoconf/automake/libtool, gettext/autopoint,
perl, meson/ninja und **gperf** benötigt. Optional in `local.properties`: `ANILIST_CLIENT_ID=<eigene ID>`
(nie einchecken; ohne ID richtet man AniList in der App geführt ein).

## Sicherheit

- Passwort: nur im Speicher, geht direkt in den Token-Request, wird danach überschrieben.
- Refresh-Token + Konto/Profil-IDs: AES-GCM mit Android-Keystore-Schlüssel, `noBackupFilesDir`, Backups aus.
- Access-Token nur im Speicher; Token-Typen mit redigiertem `toString()`; kein HTTP-Logging; Redirects aus.
- Client-Kennung (Android-TV-App) wird zur Laufzeit aus `crunchy-labs/artifacts` geladen, am Commit fixiert
  und gecacht; die letzte funktionierende Version bleibt als Fallback. Debug-Builds: manueller Override.

## PIN-geschützte Profile

Ist ein Profil PIN-geschützt (`multiprofile.is_pin_protected`, Token-Claim `validation_hints = ["Provide-Pin"]`),
sperrt Crunchyroll alle profilbezogenen Endpunkte (`watch-history`, `playheads`, `home_feed`, Watchlist-Status)
mit `403 content.*_v2.forbidden`. Hikari fragt die PIN deshalb beim Login, nach einem Neustart (falls das Token
sie wieder verlangt) und beim Profilwechsel ab:
`POST /auth/v1/{profile_id}/passtoken` → Pass-Token → `refresh_token_profile_id` mit Header `CrPassToken`.
Die PIN wird nie gespeichert; pro Eingabe gibt es genau einen Versuch. Bis die PIN bestätigt ist, kommt
„Weiterschauen“ aus den Watchlist-Playheads. (Verhalten nachvollzogen aus smirgol/plugin.video.crunchyroll, kein Code übernommen.)

## Player (Phase 2)

- `/playback/v3/{id}/tv/android_tv/play` mit derselben `ClientProfile`-Identität wie der Login, DASH + Widevine über Media3.
- Lizenz: Bearer + `X-Cr-Content-Id` + `X-Cr-Video-Token`, Antwort binär oder JSON/base64. Nur der Android-CDM entschlüsselt.
- Stream-Lease: Keepalive per PATCH, Freigabe per DELETE im App-Scope (`NonCancellable`), verwaistes Token wird beim nächsten Start freigegeben.
- Fortschritt lokal alle 12 s, Account-Sync höchstens alle 45 s sowie bei Pause/Spulen/Beenden.
- Media3-Logging ist app-weit aus (keine Manifest-/Lizenz-URLs im Logcat).
- Soft-Subs (ASS) über libass als eigene Ebene über dem Video (funktioniert mit L1); Hardsub bleibt Standard.
- Upscaling (Aus/Automatisch/Immer) nur über Widevine L3, da die GPU-Shader das Bild lesen müssen; unter 20 % Akku oder bei Überhitzung pausiert es mit Hinweis.
- Demo-Video: „Tears of Steel“ © Blender Foundation, CC BY 3.0.

## Debug-Werkzeuge (nur Debug-Build)

- Profil → Entwickler → **API-Struktur**: Schlüssel/Typen der letzten Antworten, bei Fehlern der Fehlercode.
- **Endpunkte testen**: nur lesende Varianten problematischer Endpunkte + Token-Claim-Namen.
- Während der Entwicklung: `adb shell run-as dev.emil.hikari.debug cat files/api-shapes.txt`

## Nach dem ersten echten Login prüfen

Die Antwortformate sind aus Protokoll-Referenzen nachgebaut und mit erfundenen Fixtures getestet.
Im Debug-Build unter Profil → Entwickler → **API-Struktur** stehen die Schlüssel/Typen der echten Antworten
(ohne Werte). Damit Fixtures/DTOs abgleichen, v. a. Watchlist, Watch-History und `cms/objects`.

## Referenzen

Protokollverhalten verstanden aus der Doku von MarkPronkin/sumi (keine Lizenz → nichts übernommen),
crunchy-labs/crunchyroll-rs (Apache-2.0) und crunchy-labs/artifacts. Code ist eigenständig geschrieben.
Eingebundene Fremdkomponenten und ihre Lizenzen: App → Profil → Über Hikari → Open-Source-Lizenzen
(Quelle: `app/src/main/assets/licenses/`, `libass-native/NOTICE.md`).

## Lizenz

Hikari steht unter der **GNU General Public License v3.0** (siehe `LICENSE`). Fremdkomponenten behalten
ihre eigenen Lizenzen (u. a. MIT, ISC, FTL, zlib, LGPL-2.1 für FriBidi als dynamisch gelinkte Bibliothek).
