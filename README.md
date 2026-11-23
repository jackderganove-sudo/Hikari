# Hikari

Inoffizieller Crunchyroll-Client (Android zuerst, später iOS/Linux über Kotlin Multiplatform).
Nicht mit Crunchyroll verbunden.

## Stand Phase 1

Login + Profilauswahl, Home (Hero, Weiterschauen, Watchlist, Beliebt), Suche, Serien-Detail
(Staffeln, Folgen mit Fortschritt, Watchlist), Einstellungen, Demo-Modus. **Kein Player.**

## Module

| Modul | Art | Inhalt |
| --- | --- | --- |
| `:core:model` | KMP (jvm) | Domain-Modelle |
| `:core:api` | KMP (jvm) | Ktor-Client, `ClientProfile`, Auth/`TokenManager`, Endpunkte, Fehler, `ResponseShapeRecorder` |
| `:core:data` | KMP (jvm + android) | Session, Credential-Cache, Room-Cache (pro Konto/Profil), DataStore, Demo-Daten, Koin |
| `:app` | Android | Compose/Material 3 Expressive, Theme/Motion, Screens; `src/debug` = Entwickler-Tools |

Für iOS kommt später nur `iosArm64()` in den `:core`-Modulen dazu (+ Keychain-`SecretStore`).

## Bauen

```bash
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk
./gradlew :core:api:jvmTest :core:data:jvmTest   # Unit-Tests (Mock-Server)
./gradlew :app:assembleDebug                      # app/build/outputs/apk/debug/app-debug.apk
```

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
