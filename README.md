# AutoBanSync

**AutoBanSync** ist ein hochleistungsfähiges, asynchrones Paper-Plugin für Minecraft-Server (API-Version 1.21.11), das deine lokale Server-Sperrliste automatisch mit einer zentralen REST-API / einem Webpanel synchronisiert. 

Es ermöglicht globale Moderation, indem es Sperren (Bans, Tempbans und Mutes) in Echtzeit vom Server an die API überträgt und regelmäßig die globale Liste abruft.

---

## Features

* **Vollständig Asynchron:** Keine Lags oder Aussetzer auf dem Server während des Netzwerkaustauschs.
* **Bi-direktionale Synchronisation:**
  * **Fetch:** Lädt externe Sperren automatisch in festgelegten Intervallen herunter und setzt sie lokal um.
  * **Push:** Ermöglicht das Bannen, temporäre Bannen und Muten direkt im Spiel mit automatischer Übertragung an die API.
* **Zentrales Reason-System (AdvancedBan-ähnlich):** Vordefinierte Moderationsgründe in `reasons.yml` mit individueller Konfiguration für Ban/Tempban/Mute.
* **Vollständig anpassbare Nachrichten:** Alle Nachrichten in `messages.yml` mit Platzhaltern, Farbcodes, Hex-Farben und mehrzeiligen Nachrichten.
* **Umfassende Befehlsunterstützung:** `/autobansync` mit Subcommands sowie Standalone-Befehle `/ban`, `/tempban`, `/mute`, `/banreasons`, `/baninfo`, `/playerinfo`, `/playerlogin`, `/banlog`.
* **Präzises Entbannen (Unban-Sync):** Wenn ein Eintrag aus der API entfernt wird, wird der betroffene Spieler (falls er vom Plugin gebannt wurde) automatisch entbannt.
* **Passby & Blacklist:**
  * **Passby-Liste:** Schützt bestimmte Spieler/UUIDs vor automatischen API-Sperren.
  * **Blacklist:** Kicked/Bannt gelistete Spieler direkt beim Betreten des Servers.
* **Intelligente Tempban-Behandlung:** Ablaufdaten basieren auf dem ursprünglichen API-Timestamp, nicht auf dem Sync-Zeitpunkt – verhindert versehentliche Verlängerung bei jedem Sync.
* **Actionbar-Benachrichtigungen & Sounds:** Visuelle und akustische Bestätigung bei Bans/Mutes für den ausführenden Moderator.
* **Spieler-Datenbank (SQLite/MySQL):** Speichert Spieler-Profile, Login/Logout-Historie, IP-Historie und Spielzeit.
* **Alt-Account Erkennung:** Findet alternative Accounts basierend auf gemeinsamen IP-Adressen.
* **Lokale Ban-Datenbank (SQLite):** Speichert lokale Ban-IDs und Metadaten für Ban-Screens und Audit-Logs.
* **Multi-Server Sync (MySQL):** Bei Nutzung einer gemeinsamen MySQL-Datenbank werden neue Bans anderer Server in Echtzeit erkannt und lokal angewendet (Local Ban Listener).
* **Automatische Config-Aktualisierung:** Fehlende Default-Werte werden beim Start automatisch hinzugefügt, bestehende Werte bleiben erhalten.
* **Standard Java HTTP-Client:** Nutzt moderne Java 21 Features ohne schwere externe Abhängigkeiten (nur Google Gson, Adventure API & HikariCP).

---

## Installation

1. Lade die neueste `.jar`-Datei von AutoBanSync herunter.
2. Platziere die Datei im `plugins/`-Ordner deines Minecraft-Servers (Paper 1.21.11 wird empfohlen).
3. Starte den Server einmalig neu, um die Konfigurationsdateien (`config.yml`, `reasons.yml`, `messages.yml`) zu generieren.
4. Öffne `plugins/AutoBanSync/config.yml` und trage deine API-Endpunkte sowie deinen API-Token ein.
5. Passe optional `reasons.yml` und `messages.yml` an deine Bedürfnisse an.
6. Führe `/autobansync reload` oder `/banreasons reload` im Spiel oder in der Konsole aus.

---

## Konfiguration

### `config.yml` (Hauptkonfiguration)

```yaml
enabled: true

# API Endpunkte
api-url: "https://deine-domain.de/api/bans"
api-create-url: "https://deine-domain.de/api/create-ban"

# Authentifizierung
api-token: "DEIN_PERSOENLICHER_TOKEN_HIER"

# Synchronisations-Einstellungen
sync-interval-minutes: 10
sync-on-startup: true
auto-sync-enabled: true
connect-timeout-seconds: 10
read-timeout-seconds: 10
max-entries: 1000

# Server-Name (wird an API gesendet)
server-name: "In-Game"

# Nachrichten & Präfixe
ban-reason-prefix: "[AutoBanSync] "
kick-message: "Du wurdest auf Basis einer verifizierten Server-Meldung gebannt."

# Standard-Dauer für /ban Befehl (wenn kein @reason mit eigener Dauer verwendet wird)
# Formate: 5m, 2h, 3d, 1w (leer = permanent)
default-ban-duration: "30d"
debug-mode: false

# Ausnahmen & Direkt-Blacklist
passby-players: []
blacklist-players: []

# Datenbank Einstellungen (SQLite oder MySQL/MariaDB)
database:
  # Typ: "sqlite" oder "mysql"
  type: "sqlite"
  
  # SQLite Einstellungen (nur bei type: sqlite)
  sqlite:
    # Dateiname der SQLite Datenbank (im Plugin-Ordner)
    file: "playerdata.db"
  
  # MySQL/MariaDB Einstellungen (nur bei type: mysql)
  mysql:
    host: "localhost"
    port: 3306
    database: "autobansync"
    username: "root"
    password: ""
    # Zusätzliche JDBC Parameter
    parameters: "useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
    # Connection Pool Einstellungen (HikariCP)
    pool:
      max-size: 10
      min-idle: 2
      connection-timeout: 30000
      idle-timeout: 600000
      max-lifetime: 1800000

  # Local Ban Listener Einstellungen (nur bei MySQL für Multi-Server Sync)
  local-ban-listener:
    # Intervall in Sekunden, in dem die Datenbank auf neue Bans geprüft wird
    interval-seconds: 5

# Spieler-Datenbank Einstellungen
player-database:
  # Login/Logout-Historie aktivieren
  track-sessions: true
  # IP-Historie aktivieren
  track-ips: true
  # Maximale Anzahl Sessions pro Spieler (0 = unbegrenzt)
  max-sessions-per-player: 0
  # Automatische Bereinigung alter Sessions (Tage, 0 = deaktiviert)
  cleanup-old-sessions-days: 90
```

### `reasons.yml` (Vordefinierte Moderationsgründe)

Jeder Grund kann individuell für **ban**, **tempban** und **mute** konfiguriert werden:

```yaml
reasons:
  Hacking:
    display-name: "&cHacking"
    ban:
      enabled: true
      reason: "&cVerwendung unerlaubter Modifikationen"
    tempban:
      enabled: true
      reason: "&cVerwendung unerlaubter Modifikationen"
      duration: "30d"
    mute:
      enabled: false

  Beleidigung:
    display-name: "&6Beleidigung"
    ban:
      enabled: false
    tempban:
      enabled: false
    mute:
      enabled: true
      reason: "&cBeleidigung anderer Spieler"
  # ... weitere Gründe
```

**Felder pro Grund:**
- `display-name` – Anzeigename in Tab-Completion und Listen (Farbcodes unterstützt)
- `ban.enabled` – Ob dieser Grund für `/ban` verfügbar ist
- `ban.reason` – Der eigentliche Ban-Grund (Platzhalter: `{player}`, `{staff}`, `{date}`, `{server}`, `{id}`, `{type}`, `{duration}`)
- `tempban.enabled` – Ob dieser Grund für `/tempban` verfügbar ist
- `tempban.reason` – Der Tempban-Grund
- `tempban.duration` – Standard-Dauer für Tempban (z.B. `30d`, `7d`, `1w`)
- `mute.enabled` – Ob dieser Grund für `/mute` verfügbar ist
- `mute.reason` – Der Mute-Grund

### `messages.yml` (Alle Nachrichten)

Vollständig anpassbare Nachrichten mit Platzhaltern:

```yaml
messages:
  prefix: "&8[&cAutoBanSync&8] &r"

  ban-success:
    - "{prefix}&aSpieler &e{player} &awurde permanent gebannt."
    - "{prefix}&7Grund: &f{reason}"
    - "{prefix}&7Von: &f{staff} &7| Ban-ID: &f{id}"

  tempban-success:
    - "{prefix}&aSpieler &e{player} &awurde für &e{duration} &agebannt."
    - "{prefix}&7Grund: &f{reason}"
    - "{prefix}&7Von: &f{staff} &7| Ban-ID: &f{id}"

  mute-success:
    - "{prefix}&aSpieler &e{player} &awurde permanent gemutet."
    - "{prefix}&7Grund: &f{reason}"
    - "{prefix}&7Von: &f{staff} &7| Mute-ID: &f{id}"

  broadcast-ban:
    - "{prefix}&c&lBAN &8| &e{player} &7wurde permanent gebannt."
    - "{prefix}&7Grund: &f{reason}"
    - "{prefix}&7Von: &f{staff} &7| Ban-ID: &f{id}"

  broadcast-tempban:
    - "{prefix}&c&lTEMPBAN &8| &e{player} &7wurde für &e{duration} &7gebannt."
    - "{prefix}&7Grund: &f{reason}"
    - "{prefix}&7Von: &f{staff} &7| Ban-ID: &f{id}"

  broadcast-mute:
    - "{prefix}&e&lMUTE &8| &e{player} &7wurde permanent gemutet."
    - "{prefix}&7Grund: &f{reason}"
    - "{prefix}&7Von: &f{staff} &7| Mute-ID: &f{id}"

  kick-ban: "&cDu wurdest permanent vom Server gebannt.\n&7Grund: &f{reason}\n&7Von: &f{staff}\n&7Datum: &f{date}\n&7Server: &f{server}\n&7Ban-ID: &f{id}"

  kick-tempban: "&cDu wurdest temporär vom Server gebannt.\n&7Grund: &f{reason}\n&7Dauer: &f{duration}\n&7Von: &f{staff}\n&7Datum: &f{date}\n&7Server: &f{server}\n&7Ban-ID: &f{id}"

  kick-mute: "&cDu wurdest permanent gemutet.\n&7Grund: &f{reason}\n&7Von: &f{staff}\n&7Datum: &f{date}\n&7Server: &f{server}\n&7Mute-ID: &f{id}"

  # ... weitere Nachrichten (error-*, usage-*, info-*, baninfo-*, playerinfo-*, banlog-*, etc.)
```

**Unterstützte Platzhalter:**
- `{player}` – Spielername
- `{reason}` – Ban/Mute-Grund
- `{duration}` – Dauer (bei Tempban)
- `{staff}` – Name des Moderators
- `{date}` – Aktuelles Datum (Format: dd.MM.yyyy HH:mm:ss)
- `{server}` – Server-Name aus config.yml
- `{id}` – Grund-ID (oder "custom" bei manuellen Gründen)
- `{type}` – Art der Aktion (ban, tempban, mute)
- `{prefix}` – Plugin-Prefix aus messages.yml

**Farben:** Unterstützt `&` (Legacy) und `&#RRGGBB` (Hex-Farben).
**Mehrzeilige Nachrichten:** Werden als YAML-Liste definiert (siehe `ban-success` oben).

---

## Befehle & Rechte

### Hauptbefehl: `/autobansync` (Alias: `/abs`)

| Befehl | Beschreibung | Rechte |
| :--- | :--- | :--- |
| `/autobansync status` | Zeigt den aktuellen Status & Zeit des letzten Syncs an | `autobansync.admin` |
| `/autobansync sync` | Führt sofort eine manuelle Synchronisation aus | `autobansync.admin` |
| `/autobansync reload` | Lädt die `config.yml` neu und startet den Timer neu | `autobansync.admin` |
| `/autobansync ban <Spieler> [@Grund\|Grund]` | Bannt einen Spieler permanent & sendet ihn an die API | `autobansync.ban` |
| `/autobansync tempban <Spieler> <Dauer> [@Grund\|Grund]` | Bannt einen Spieler temporär & sendet ihn an die API | `autobansync.ban` |
| `/autobansync mute <Spieler> [@Grund\|Grund]` | Synchronisiert einen Mute-Eintrag an die API | `autobansync.mute` |
| `/autobansync token` | Zeigt Informationen zur aktuellen API-Konfiguration | `autobansync.admin` |
| `/autobansync baninfo <Spieler\|Ban-ID>` | Zeigt Ban-Informationen an | `autobansync.ban` |
| `/autobansync unban <Spieler\|Ban-ID>` | Entbannt einen Spieler & löscht lokalen Eintrag | `autobansync.ban` |
| `/autobansync help` | Zeigt diese Hilfe an | `autobansync.admin` |

### Standalone-Befehle (kurz & direkt)

| Befehl | Beschreibung | Rechte |
| :--- | :--- | :--- |
| `/ban <Spieler> [@Grund\|Grund]` | Permanent bannen & an API syncen | `autobansync.ban` |
| `/tempban <Spieler> <Dauer> [@Grund\|Grund]` | Temporär bannen & an API syncen | `autobansync.ban` |
| `/mute <Spieler> [@Grund\|Grund]` | Mute an die API senden | `autobansync.mute` |
| `/banreasons <list\|reload>` | Verwaltet vordefinierte Gründe | `autobansync.admin` |
| `/baninfo <Spieler\|Ban-ID>` | Zeigt detaillierte Ban-Informationen (lokal + API-Sync-Status) | `autobansync.ban` |
| `/playerinfo <Spieler\|UUID>` | Zeigt umfassende Spieler-Infos (Profil, Spielzeit, Alt-Accounts) | `autobansync.ban` |
| `/playerlogin <Spieler\|UUID> [Limit]` | Zeigt Login/Logout-Historie mit IPs und Servern | `autobansync.ban` |
| `/banlog [Seite]` | Zeigt den lokalen Ban-Log (Audit-Log) an | `autobansync.admin` |
| `/banlog clear confirm` | Leert den lokalen Ban-Log (Audit-Log) | `autobansync.admin` |
| `/unban <Spieler\|Ban-ID>` | Entbannt einen Spieler & löscht lokalen Eintrag | `autobansync.ban` |

> **Berechtigungen:**
> - `autobansync.admin` – Vollzugriff (Standard: OP)
> - `autobansync.ban` – Bannen erlauben (Standard: OP)
> - `autobansync.mute` – Muten erlauben (Standard: OP)

### Grund-Syntax (`@Grund`)

Nutze `@` gefolgt vom Grund-Namen (Key aus `reasons.yml`) für vordefinierte Gründe:

```
/ban Steve @Hacking
/tempban Steve @Hacking
/mute Steve @Beleidigung
```

- **Tab-Completion** funktioniert: `/ban Steve @` → zeigt nur für Ban aktivierte Gründe
- **Teil-Eingaben** funktionieren: `/ban Steve @Hack` → vervollständigt zu `@Hacking`
- **Manuelle Gründe** funktionieren weiterhin: `/ban Steve "Cheaten auf dem Server"`

### Dauer-Formate für Tempbans
- `5m` – 5 Minuten
- `2h` – 2 Stunden  
- `3d` – 3 Tage
- `1w` – 1 Woche
- `30s` – 30 Sekunden

### `/banreasons` Commands

| Befehl | Beschreibung |
| :--- | :--- |
| `/banreasons list [ban\|tempban\|mute]` | Zeigt verfügbare Gründe für den Typ an (Standard: ban) |
| `/banreasons reload` | Lädt `reasons.yml` und `messages.yml` neu |

### `/baninfo` Command

Zeigt detaillierte Informationen zu einem Ban-Eintrag aus der lokalen Datenbank:
- Ban-ID, Typ, Grund, Staff, Datum, Server, Dauer, API-Sync-Status
- Akzeptiert Spielername, UUID oder Ban-ID (Format: `ABS-YYYYMMDD-NNNN`)

### `/playerinfo` Command

Zeigt umfassende Spieler-Informationen:
- Aktueller Name, UUID, Gesamtspielzeit (inkl. aktueller Session)
- **Alt-Account Erkennung:** Listet alle Spieler mit gemeinsamen IPs, sortiert nach Anzahl gemeinsamer IPs
- Markiert gebannte Alt-Accounts rot mit `[GEBANNT]` Tag

### `/playerlogin` Command

Zeigt Login/Logout-Historie eines Spielers:
- Login-Zeit, Logout-Zeit (oder "Aktiv"), Dauer, IP-Adresse, Server-Name
- Optional Limit (Standard: 20, Max: 100)

### `/banlog` Command

Verwaltet den lokalen Ban-Log (Audit-Log):
- `/banlog clear confirm` – Leert die komplette lokale Ban-Datenbank (unwiderruflich!)

### `/unban` Command

Entbannt einen Spieler und löscht den zugehörigen Eintrag aus der lokalen Ban-Datenbank:
- Akzeptiert Spielername, UUID oder Ban-ID (Format: `ABS-YYYYMMDD-NNNN`)
- Entfernt den Ban aus der Bukkit BanList
- Löscht den Eintrag aus der lokalen SQLite-Datenbank (`bans.db`)
- Sendet Broadcast-Nachricht an alle Online-Spieler
- **Hinweis:** Der Eintrag wird **nicht** automatisch von der API gelöscht (API-seitiges Unban muss separat im Webpanel erfolgen)

---

## API Schnittstelle (JSON-Format)

### 1. Bans Abrufen (`GET` auf `api-url`)
Erwartetes JSON-Format der API:
```json
{
  "version": 1,
  "generated_at": "2026-10-15T12:00:00Z",
  "entries": [
    {
      "uuid": "069a79f4-44e9-4726-a5be-fef90e38aaf5",
      "username": "Gamer123",
      "reason": "Hacking / Cheating",
      "timestamp": 1700000000,
      "entry_id": "101",
      "ban_type": "ban",
      "duration_seconds": 0,
      "server_name": "Lobby-1"
    }
  ]
}
```

**Felder:**
- `uuid` – UUID des Spielers (optional, aber empfohlen)
- `username` – Spielername (erforderlich)
- `reason` – Ban-Grund
- `timestamp` – Unix-Timestamp (Millisekunden) wann der Ban erstellt wurde
- `entry_id` – Eindeutige ID des Eintrags in der API
- `ban_type` – `ban`, `tempban` oder `mute`
- `duration_seconds` – Dauer in Sekunden (0 = permanent)
- `server_name` – Ursprungsserver (informativ)

### 2. Ban Erstellen (`POST` auf `api-create-url`)
Das Plugin sendet folgende JSON-Struktur mit einem optionalen `Authorization: Bearer <token>` Header:
```json
{
  "username": "Gamer123",
  "uuid": "069a79f4-44e9-4726-a5be-fef90e38aaf5",
  "ban_type": "tempban",
  "duration_seconds": 3600,
  "reason": "Griefing",
  "server_name": "In-Game"
}
```

---

## Datenbank-Schema

### SQLite (Standard)
- **playerdata.db** – Spieler-Profile, Sessions, IPs
- **bans.db** – Lokale Ban-Einträge mit IDs

### MySQL (Optional, für Multi-Server)
Bei Nutzung von MySQL mit gemeinsamer Datenbank:
- Alle Server teilen sich `player_data`, `player_sessions`, `player_ips`, `local_bans`
- **Local Ban Listener** prüft alle 5 Sekunden (konfigurierbar) auf neue Bans anderer Server und wendet sie lokal an
- Ermöglicht echtes Multi-Server Ban-Sync ohne API-Latenz

---

## Kompilieren & Bauen

Das Projekt wird mit **Maven** gebaut (Java 21 erforderlich):

```bash
git clone https://github.com/Airushmeos/AutoBanSync.git
cd AutoBanSync
mvn clean package
```
Die fertige `.jar`-Datei befindet sich anschließend unter `target/`.

---

## Changelog

### v1.2.0 (Aktuell)
- **Neues zentrales Reason-System** (AdvancedBan-ähnlich) mit `reasons.yml` und `messages.yml`
- Vordefinierte Gründe mit `@Grund`-Syntax für `/ban`, `/tempban`, `/mute`
- Individuelle Konfiguration pro Grund für Ban/Tempban/Mute (enabled, reason, duration)
- Vollständig anpassbare Nachrichten mit Platzhaltern, Hex-Farben, mehrzeiligen Nachrichten
- Tab-Completion filtert Gründe basierend auf Command-Typ (ban/tempban/mute)
- Neuer Befehl `/banreasons` (list, reload)
- **Spieler-Datenbank** (SQLite/MySQL): Profile, Sessions, IPs, Spielzeit
- **Alt-Account Erkennung** via gemeinsamer IPs (`/playerinfo`)
- **Lokale Ban-Datenbank** (SQLite): Ban-IDs im Format `ABS-YYYYMMDD-NNNN`
- **Multi-Server Sync** via Local Ban Listener (nur MySQL)
- **Neue Commands:** `/baninfo`, `/playerinfo`, `/playerlogin`, `/banlog`, `/unban`
- Automatische Erstellung der Config-Dateien beim ersten Start
- Automatische Config-Aktualisierung (fehlende Defaults werden hinzugefügt)
- Fehlerhafte Config-Einträge verursachen keinen Plugin-Absturz
- Paper API 1.21.11 Support
- Java 21 Baseline
- Maven Build System
- Verbesserte Tempban-Logik (API-Timestamp-basierte Expiry-Berechnung)
- Actionbar-Benachrichtigungen & Sounds bei Bans/Mutes
- Standalone-Befehle `/ban`, `/tempban`, `/mute`, `/banreasons`, `/baninfo`, `/playerinfo`, `/playerlogin`, `/banlog`, `/unban`
- Automatisches Unbannen bei API-Eintrag-Entfernung
- Passby- & Blacklist-Support
- HikariCP Connection Pool für MySQL
- Broadcast-Nachrichten für Ban/Tempban/Mute
- Kick-Nachrichten mit vollständigen Details (Ban-ID, Datum, Server, etc.)

### v1.1.6
- Paper API 1.21.11 Support
- Java 21 Baseline
- Maven Build System
- Verbesserte Tempban-Logik (API-Timestamp-basierte Expiry-Berechnung)
- Actionbar-Benachrichtigungen & Sounds bei Bans/Mutes
- Standalone-Befehle `/ban`, `/tempban`, `/mute`
- Automatisches Unbannen bei API-Eintrag-Entfernung
- Passby- & Blacklist-Support
