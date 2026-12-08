# MQA Identify – Android FLAC MQA Scanner

Native Android-App in **Kotlin** und **Jetpack Compose (Material 3, Dark/Light Mode)** zur zweistufigen Erkennung und Bereinigung von MQA-kodierten `.flac`-Dateien.

## Funktionen
- **Zweistufige MQA-Erkennung**:
  - **Stufe 1 (Schnellcheck)**: Nativer FLAC-Parser (`FlacMetadataParser`) prüft `STREAMINFO` (Samplerate, Bittiefe, Kanäle) und `VORBIS_COMMENT` (`ENCODER=MQA`, `MQAENCODER`).
  - **Stufe 2 (Deep Audio Sample Analysis)**: Decodiert maximal die ersten ~4 Sekunden bit-exakt über `org.jflac:jflac-codec:1.5.2` (mit Android `MediaExtractor` + `MediaCodec` als Fallback), berechnet `left xor right` und sucht das 36-Bit MQA Sync-Word `0xbe0498c88` über die Bit-Positionen `16..23` (inkl. Provenance-Auswertung für **MQA Studio**).
- **Storage Access Framework (SAF)**: Rekursiver Scan beliebiger Musikordner auf internem Speicher oder SD-Karte inklusive Unterordnern.
- **Scan-Ansicht**: Fortschrittsbalken, Anzahl gescannter FLACs, Anzahl gefundener MQA-Dateien und Abbrechen-Button.
- **Bereinigung & Export**: Mehrfachauswahl („Alle auswählen“), endgültiges Löschen mit Sicherheitsabfrage, Verschieben in einen Zielordner sowie Export der Trefferliste als `.txt`, `.csv` oder `.pdf`.

## Build & Tests
Dieses Projekt verwendet Gradle 8.9 / AGP 8.7.2 / Kotlin 2.0.21 (`compileSdk = 35`, `minSdk = 26`, JDK 17).

1. **Android Studio (empfohlen)**: Projektordner öffnen – Android Studio lädt Gradle und das Android SDK automatisch.
2. **Kommandozeile** (mit installiertem JDK 17+, Android SDK & Gradle):
   ```bash
   gradle wrapper --gradle-version 8.9
   ./gradlew testDebugUnitTest
   ./gradlew assembleDebug
   ```
