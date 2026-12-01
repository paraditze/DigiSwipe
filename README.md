# DigiSwipe

Räum deine Galerie auf – ein Bild nach dem anderen.
**Nach links wischen = löschen, nach rechts = behalten.**

## Funktionen

- Beim ersten Start: Galerie-Zugriff, Lösch-Berechtigung („Medienverwaltung“) und Wahl des Lösch-Modus
- Alle Bilder **und Videos** nacheinander als Karte (Videos laufen stumm, Tippen schaltet den Ton an)
- Wischen oder Buttons: ✕ löschen · ↶ rückgängig · ✓ behalten
- **Papierkorb**: Gelöschtes wird 7 Tage aufbewahrt (einstellbar 1/3/7/14/30 Tage), danach endgültig gelöscht.
  Wiederherstellen einzeln oder alles auf einmal
- **Sofort löschen** als Alternative (Einstellungen)
- Behaltene Elemente tauchen nicht erneut auf (Fortschritt zurücksetzbar)

Mindestens Android 11. Mit erteilter „Medienverwaltung“ (Android 12+) fragt Android nicht bei jedem Wisch nach;
ohne sie werden Lösch-Wische gesammelt und alle 10 Elemente mit einer System-Abfrage bestätigt.

## Download

Jeder Push auf `main` baut automatisch eine signierte APK + AAB und legt sie unter
[Releases](../../releases) ab.

## Eigener Signatur-Schlüssel (für Play Store & Updates)

Ohne Secrets wird mit dem öffentlichen Schlüssel aus `signing/` signiert – gut zum Testen, **nicht** für den Play Store.
Für eigene Signierung unter *Settings → Secrets and variables → Actions* anlegen:

| Secret | Inhalt |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 digiswipe-release.jks` |
| `KEYSTORE_PASSWORD` | Keystore-Passwort |
| `KEY_ALIAS` | `digiswipe` |
| `KEY_PASSWORD` | Key-Passwort (bei PKCS12 = Keystore-Passwort) |

Achtung: Wechselt der Schlüssel, muss die bereits installierte App einmal deinstalliert werden.

## Lokal bauen

```bash
./gradlew assembleRelease
```
