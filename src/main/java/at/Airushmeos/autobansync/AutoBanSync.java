package at.Airushmeos.autobansync;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import net.kyori.adventure.text.Component;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.jetbrains.annotations.NotNull;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.*;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.Optional;
import java.util.Date;

public final class AutoBanSync extends JavaPlugin implements Listener {

    // ============ Reason System Models ============

    /**
     * Represents a single reason configuration for a specific action (ban/tempban/mute)
     */
    public static class ReasonAction {
        private boolean enabled = false;
        private String reason = "";
        private String duration = "";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
        public String getDuration() { return duration; }
        public void setDuration(String duration) { this.duration = duration; }
    }

    /**
     * Represents a complete reason entry with configurations for all three actions
     */
    public static class Reason {
        private String key;
        private String displayName;
        private ReasonAction ban = new ReasonAction();
        private ReasonAction tempban = new ReasonAction();
        private ReasonAction mute = new ReasonAction();

        public String getKey() { return key; }
        public void setKey(String key) { this.key = key; }
        public String getDisplayName() { return displayName; }
        public void setDisplayName(String displayName) { this.displayName = displayName; }
        public ReasonAction getBan() { return ban; }
        public void setBan(ReasonAction ban) { this.ban = ban; }
        public ReasonAction getTempban() { return tempban; }
        public void setTempban(ReasonAction tempban) { this.tempban = tempban; }
        public ReasonAction getMute() { return mute; }
        public void setMute(ReasonAction mute) { this.mute = mute; }

        public ReasonAction getAction(String actionType) {
            return switch (actionType.toLowerCase()) {
                case "ban" -> ban;
                case "tempban" -> tempban;
                case "mute" -> mute;
                default -> null;
            };
        }

        public boolean isEnabledFor(String actionType) {
            ReasonAction action = getAction(actionType);
            return action != null && action.isEnabled();
        }

        public String getReasonFor(String actionType) {
            ReasonAction action = getAction(actionType);
            return action != null ? action.getReason() : "";
        }

        public String getDurationFor(String actionType) {
            ReasonAction action = getAction(actionType);
            return action != null ? action.getDuration() : "";
        }
    }

    /**
     * Manages loading and accessing reasons.yml and messages.yml
     */
    public static class ReasonConfigManager {
        private final AutoBanSync plugin;
        private final Map<String, Reason> reasons = new ConcurrentHashMap<>();
        private final Map<String, String> messages = new ConcurrentHashMap<>();
        private final Map<String, List<String>> multiLineMessages = new ConcurrentHashMap<>();

        private static final Pattern HEX_PATTERN = Pattern.compile("&#([A-Fa-f0-9]{6})");
        private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");

        public ReasonConfigManager(AutoBanSync plugin) {
            this.plugin = plugin;
            loadConfigs();
        }

        public void loadConfigs() {
            reasons.clear();
            messages.clear();
            multiLineMessages.clear();

            loadReasons();
            loadMessages();
        }

        private void loadReasons() {
            // Always save default resource to ensure latest version (overwrites if different)
            plugin.saveResource("reasons.yml", true);

            org.bukkit.configuration.file.YamlConfiguration reasonsConfig =
                    org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                            plugin.getDataFolder().toPath().resolve("reasons.yml").toFile()
                    );

            org.bukkit.configuration.ConfigurationSection reasonsSection = reasonsConfig.getConfigurationSection("reasons");
            if (reasonsSection == null) {
                plugin.getLogger().warning("Keine 'reasons' Sektion in reasons.yml gefunden!");
                return;
            }

            for (String key : reasonsSection.getKeys(false)) {
                org.bukkit.configuration.ConfigurationSection reasonSection = reasonsSection.getConfigurationSection(key);
                if (reasonSection == null) continue;

                Reason reason = new Reason();
                reason.setKey(key);
                reason.setDisplayName(colorize(reasonSection.getString("display-name", key)));

                // Load ban config
                org.bukkit.configuration.ConfigurationSection banSection = reasonSection.getConfigurationSection("ban");
                if (banSection != null) {
                    ReasonAction banAction = new ReasonAction();
                    banAction.setEnabled(banSection.getBoolean("enabled", false));
                    banAction.setReason(colorize(banSection.getString("reason", "")));
                    banAction.setDuration(banSection.getString("duration", ""));
                    reason.setBan(banAction);
                }

                // Load tempban config
                org.bukkit.configuration.ConfigurationSection tempbanSection = reasonSection.getConfigurationSection("tempban");
                if (tempbanSection != null) {
                    ReasonAction tempbanAction = new ReasonAction();
                    tempbanAction.setEnabled(tempbanSection.getBoolean("enabled", false));
                    tempbanAction.setReason(colorize(tempbanSection.getString("reason", "")));
                    tempbanAction.setDuration(tempbanSection.getString("duration", ""));
                    reason.setTempban(tempbanAction);
                }

                // Load mute config
                org.bukkit.configuration.ConfigurationSection muteSection = reasonSection.getConfigurationSection("mute");
                if (muteSection != null) {
                    ReasonAction muteAction = new ReasonAction();
                    muteAction.setEnabled(muteSection.getBoolean("enabled", false));
                    muteAction.setReason(colorize(muteSection.getString("reason", "")));
                    muteAction.setDuration(muteSection.getString("duration", ""));
                    reason.setMute(muteAction);
                }

                reasons.put(key.toLowerCase(), reason);
            }

            plugin.getLogger().info("Geladene Gründe: " + reasons.size());
        }

        private void loadMessages() {
            // Always save default resource to ensure latest version (overwrites if different)
            plugin.saveResource("messages.yml", true);

            org.bukkit.configuration.file.YamlConfiguration messagesConfig =
                    org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(
                            plugin.getDataFolder().toPath().resolve("messages.yml").toFile()
                    );

            org.bukkit.configuration.ConfigurationSection messagesSection = messagesConfig.getConfigurationSection("messages");
            if (messagesSection == null) {
                plugin.getLogger().warning("Keine 'messages' Sektion in messages.yml gefunden!");
                return;
            }

            for (String key : messagesSection.getKeys(false)) {
                Object value = messagesSection.get(key);
                if (value instanceof List<?> list) {
                    List<String> lines = new ArrayList<>();
                    for (Object obj : list) {
                        if (obj instanceof String s) {
                            lines.add(colorize(s));
                        }
                    }
                    multiLineMessages.put(key, lines);
                } else if (value instanceof String s) {
                    messages.put(key, colorize(s));
                }
            }

            plugin.getLogger().info("Geladene Nachrichten: " + messages.size() + " (einzeilig) + " + multiLineMessages.size() + " (mehrzeilig)");
        }

        public void reload() {
            loadConfigs();
        }

        public Reason getReason(String key) {
            return reasons.get(key.toLowerCase());
        }

        public Collection<Reason> getAllReasons() {
            return reasons.values();
        }

        public List<Reason> getReasonsForAction(String actionType) {
            return reasons.values().stream()
                    .filter(r -> r.isEnabledFor(actionType))
                    .toList();
        }

        public String getMessage(String key) {
            return messages.getOrDefault(key, "");
        }

        public List<String> getMultiLineMessage(String key) {
            return multiLineMessages.getOrDefault(key, List.of());
        }

        public String formatMessage(String template, Map<String, String> placeholders) {
            String result = colorize(template);
            for (Map.Entry<String, String> entry : placeholders.entrySet()) {
                // Colorize placeholder values as well (e.g., display-name from reasons.yml)
                String value = colorize(entry.getValue());
                result = result.replace("{" + entry.getKey() + "}", value);
            }
            return result;
        }

        public List<String> formatMultiLineMessage(String key, Map<String, String> placeholders) {
            List<String> lines = getMultiLineMessage(key);
            List<String> result = new ArrayList<>();
            for (String line : lines) {
                result.add(formatMessage(line, placeholders));
            }
            return result;
        }

        public void sendMessage(CommandSender sender, String key, Map<String, String> placeholders) {
            List<String> lines = getMultiLineMessage(key);
            if (!lines.isEmpty()) {
                for (String line : lines) {
                    sender.sendMessage(net.kyori.adventure.text.Component.text(formatMessage(line, placeholders)));
                }
            } else {
                String msg = getMessage(key);
                if (!msg.isEmpty()) {
                    sender.sendMessage(net.kyori.adventure.text.Component.text(formatMessage(msg, placeholders)));
                }
            }
        }

        public void broadcastMessage(String key, Map<String, String> placeholders) {
            List<String> lines = getMultiLineMessage(key);
            if (!lines.isEmpty()) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    for (String line : lines) {
                        p.sendMessage(net.kyori.adventure.text.Component.text(formatMessage(line, placeholders)));
                    }
                }
            } else {
                String msg = getMessage(key);
                if (!msg.isEmpty()) {
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        p.sendMessage(net.kyori.adventure.text.Component.text(formatMessage(msg, placeholders)));
                    }
                }
            }
        }

        private String colorize(String input) {
            if (input == null) return "";
            // Convert hex colors &#RRGGBB
            String result = HEX_PATTERN.matcher(input).replaceAll(m -> "§x§" +
                    m.group(1).chars().mapToObj(c -> "§" + (char) c).reduce("", String::concat));
            // Convert legacy color codes & to §
            return result.replace('&', '§');
        }

        public Map<String, String> createPlaceholders(String player, String reason, String duration,
                                                       String staff, String server, String id, String type) {
            Map<String, String> placeholders = new HashMap<>();
            placeholders.put("player", player);
            placeholders.put("reason", reason);
            placeholders.put("duration", duration);
            placeholders.put("staff", staff);
            placeholders.put("date", java.time.LocalDateTime.now().format(DATE_FORMATTER));
            placeholders.put("server", server);
            placeholders.put("id", id);
            placeholders.put("type", type);
            placeholders.put("prefix", getMessage("prefix"));
            return placeholders;
        }
    }

    /**
     * Zentrale Spielerdaten-Verwaltung (SQLite)
     * Verwaltet Spieler-Profile, Login-Historie, IP-Historie und Spielzeit
     */
    public static class PlayerDatabase {
        private final AutoBanSync plugin;
        private Connection connection;
        private HikariDataSource dataSource;
        private String dbType;

        public PlayerDatabase(AutoBanSync plugin) {
            this.plugin = plugin;
            this.dbType = plugin.getConfig().getString("database.type", "sqlite");
            initializeDatabase();
        }

        /** Aktuell genutzter Datenbanktyp (mysql oder sqlite nach Fallback). */
        public String getDatabaseType() {
            return dbType;
        }

        private void initializeDatabase() {
            boolean mysqlSuccess = false;
            if ("mysql".equalsIgnoreCase(dbType)) {
                try {
                    initializeMySQL();
                    mysqlSuccess = true;
                } catch (Exception e) {
                    plugin.getLogger().warning("MySQL-Verbindung fehlgeschlagen (" + mysqlHostPort(plugin) + "), fallback auf SQLite: " + e.getMessage());
                    mysqlSuccess = false;
                }
            }
            
            if (!mysqlSuccess) {
                dbType = "sqlite";
                try {
                    initializeSQLite();
                } catch (Exception e) {
                    plugin.getLogger().log(Level.SEVERE, "Fehler beim Initialisieren der SQLite-Datenbank", e);
                    return;
                }
            }

            // Tabellen erstellen (für beide DB-Typen gleich)
            try {
                createTables();
                plugin.getLogger().info("Spieler-Datenbank initialisiert (" + dbType + ")");
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Fehler beim Erstellen der Tabellen", e);
            }
        }

        private void initializeSQLite() {
            try {
                File dbFile = new File(plugin.getDataFolder(), plugin.getConfig().getString("database.sqlite.file", "playerdata.db"));
                String url = "jdbc:sqlite:" + dbFile.getAbsolutePath();
                connection = DriverManager.getConnection(url);
                // SQLite braucht keine Connection Pool
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        private void initializeMySQL() {
            try {
                String host = plugin.getConfig().getString("database.mysql.host", "localhost");
                int port = plugin.getConfig().getInt("database.mysql.port", 3306);
                String database = plugin.getConfig().getString("database.mysql.database", "autobansync");
                String username = plugin.getConfig().getString("database.mysql.username", "root");
                String password = plugin.getConfig().getString("database.mysql.password", "");
                String parameters = plugin.getConfig().getString("database.mysql.parameters", "useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC");

                String url = String.format("jdbc:mysql://%s:%d/%s?%s", host, port, database, parameters);

                HikariConfig config = new HikariConfig();
                config.setJdbcUrl(url);
                config.setUsername(username);
                config.setPassword(password);
                config.setMaximumPoolSize(plugin.getConfig().getInt("database.mysql.pool.max-size", 10));
                config.setMinimumIdle(plugin.getConfig().getInt("database.mysql.pool.min-idle", 2));
                config.setConnectionTimeout(plugin.getConfig().getLong("database.mysql.pool.connection-timeout", 30000));
                config.setIdleTimeout(plugin.getConfig().getLong("database.mysql.pool.idle-timeout", 600000));
                config.setMaxLifetime(plugin.getConfig().getLong("database.mysql.pool.max-lifetime", 1800000));
                config.setPoolName("AutoBanSync-PlayerDB");

                dataSource = new HikariDataSource(config);
                connection = dataSource.getConnection();
                
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }

        private void createTables() throws SQLException {
            boolean isMySQL = "mysql".equalsIgnoreCase(dbType);
            String autoInc = isMySQL ? "AUTO_INCREMENT" : "AUTOINCREMENT";
            String bigInt = isMySQL ? "BIGINT" : "INTEGER";
            String varchar36 = isMySQL ? "VARCHAR(36)" : "TEXT";
            String varchar16 = isMySQL ? "VARCHAR(16)" : "TEXT";
            String varchar45 = isMySQL ? "VARCHAR(45)" : "TEXT";
            String varchar64 = isMySQL ? "VARCHAR(64)" : "TEXT";
            String timestamp = isMySQL ? "TIMESTAMP" : "DATETIME";

            // Tabelle für Spieler-Profile
            String createPlayerTableSQL = String.format("""
                CREATE TABLE IF NOT EXISTS player_data (
                    uuid %s PRIMARY KEY NOT NULL,
                    current_name %s NOT NULL,
                    first_join %s DEFAULT CURRENT_TIMESTAMP,
                    last_login %s NULL,
                    last_logout %s NULL,
                    total_playtime_seconds %s DEFAULT 0,
                    current_session_start %s NULL,
                    last_ip %s,
                    is_online BOOLEAN DEFAULT FALSE
                )
                """, varchar36, varchar16, timestamp, timestamp, timestamp, bigInt, timestamp, varchar45);
            executeUpdate(createPlayerTableSQL, stmt -> {});

            // Tabelle für Login/Logout-Historie
            String createSessionsTableSQL = String.format("""
                CREATE TABLE IF NOT EXISTS player_sessions (
                    id %s PRIMARY KEY %s,
                    uuid %s NOT NULL,
                    player_name %s NOT NULL,
                    login_time %s NOT NULL,
                    logout_time %s NULL,
                    duration_seconds %s,
                    ip_address %s,
                    server_name %s
                )
                """, bigInt, autoInc, varchar36, varchar16, timestamp, timestamp, bigInt, varchar45, varchar64);
            executeUpdate(createSessionsTableSQL, stmt -> {});

            // Tabelle für IP-Historie (SQLite: UNIQUE ohne Namen, MySQL: UNIQUE KEY name)
            String createIPsTableSQL;
            if (isMySQL) {
                createIPsTableSQL = String.format("""
                    CREATE TABLE IF NOT EXISTS player_ips (
                        id %s PRIMARY KEY %s,
                        uuid %s NOT NULL,
                        ip_address %s NOT NULL,
                        first_seen %s DEFAULT CURRENT_TIMESTAMP,
                        last_seen %s DEFAULT CURRENT_TIMESTAMP,
                        UNIQUE KEY unique_uuid_ip (uuid, ip_address)
                    )
                    """, bigInt, autoInc, varchar36, varchar45, timestamp, timestamp);
            } else {
                createIPsTableSQL = String.format("""
                    CREATE TABLE IF NOT EXISTS player_ips (
                        id %s PRIMARY KEY %s,
                        uuid %s NOT NULL,
                        ip_address %s NOT NULL,
                        first_seen %s DEFAULT CURRENT_TIMESTAMP,
                        last_seen %s DEFAULT CURRENT_TIMESTAMP,
                        UNIQUE (uuid, ip_address)
                    )
                    """, bigInt, autoInc, varchar36, varchar45, timestamp, timestamp);
            }
            executeUpdate(createIPsTableSQL, stmt -> {});

            // Indizes für schnelle Lookups
            // MySQL kennt kein "CREATE INDEX IF NOT EXISTS", daher Fehler je Index ignorieren
            for (String indexSql : new String[]{
                    "CREATE INDEX IF NOT EXISTS idx_player_name ON player_data(current_name)",
                    "CREATE INDEX IF NOT EXISTS idx_sessions_uuid ON player_sessions(uuid)",
                    "CREATE INDEX IF NOT EXISTS idx_sessions_login_time ON player_sessions(login_time)",
                    "CREATE INDEX IF NOT EXISTS idx_ips_uuid ON player_ips(uuid)",
                    "CREATE INDEX IF NOT EXISTS idx_ips_ip ON player_ips(ip_address)"}) {
                try {
                    executeUpdate(indexSql, stmt -> {});
                } catch (Exception ignored) {
                    // Index existiert bereits oder wird von MySQL nicht unterstützt
                }
            }
        }

        /**
         * Holt eine Connection aus dem Pool (MySQL) oder die einzelne Connection (SQLite)
         */
        private Connection getConnection() throws SQLException {
            if ("mysql".equalsIgnoreCase(dbType) && dataSource != null) {
                return dataSource.getConnection();
            }
            return connection;
        }

        /**
         * Führt eine Query mit automatischer Connection-Verwaltung aus
         */
        private <T> T executeQuery(String sql, SQLExceptionFunction<PreparedStatement, T> mapper) {
            try {
                if ("mysql".equalsIgnoreCase(dbType) && dataSource != null) {
                    try (Connection conn = dataSource.getConnection();
                         PreparedStatement stmt = conn.prepareStatement(sql)) {
                        return mapper.apply(stmt);
                    }
                } else {
                    try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                        return mapper.apply(stmt);
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("SQL Fehler in executeQuery: " + e.getMessage());
                throw new RuntimeException(e);
            }
        }

        /**
         * Führt ein Update mit automatischer Connection-Verwaltung aus
         */
        private int executeUpdate(String sql, SQLExceptionConsumer<PreparedStatement> binder) {
            try {
                if ("mysql".equalsIgnoreCase(dbType) && dataSource != null) {
                    try (Connection conn = dataSource.getConnection();
                         PreparedStatement stmt = conn.prepareStatement(sql)) {
                        binder.accept(stmt);
                        return stmt.executeUpdate();
                    }
                } else {
                    try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                        binder.accept(stmt);
                        return stmt.executeUpdate();
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("SQL Fehler in executeUpdate: " + e.getMessage());
                throw new RuntimeException(e);
            }
        }

        /**
         * Functional interface like Consumer but allows SQLException
         */
        @FunctionalInterface
        private interface SQLExceptionConsumer<T> {
            void accept(T t) throws SQLException;
        }

        /**
         * Functional interface like Function but allows SQLException
         */
        @FunctionalInterface
        private interface SQLExceptionFunction<T, R> {
            R apply(T t) throws SQLException;
        }

        /**
         * Registriert einen Spieler-Login (asynchron)
         */
        public void onPlayerLogin(UUID uuid, String playerName, String ipAddress, String serverName) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                plugin.getLogger().info("[IP-Debug] Storing login for " + playerName + " (" + uuid + ") with IP: " + ipAddress);
                boolean mysql = "mysql".equalsIgnoreCase(dbType);

                // Spieler-Profil aktualisieren oder erstellen
                if (mysql) {
                    String upsertPlayerSQL = """
                        INSERT INTO player_data (uuid, current_name, first_join, last_login, current_session_start, last_ip, is_online)
                        VALUES (?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, TRUE)
                        ON DUPLICATE KEY UPDATE
                            current_name = VALUES(current_name),
                            last_login = CURRENT_TIMESTAMP,
                            current_session_start = CURRENT_TIMESTAMP,
                            last_ip = VALUES(last_ip),
                            is_online = TRUE
                        """;
                    executeUpdate(upsertPlayerSQL, stmt -> {
                        stmt.setString(1, uuid.toString());
                        stmt.setString(2, playerName);
                        stmt.setString(3, ipAddress);
                    });
                } else {
                    String upsertPlayerSQL = """
                        INSERT INTO player_data (uuid, current_name, first_join, last_login, current_session_start, last_ip, is_online)
                        VALUES (?, ?, COALESCE((SELECT first_join FROM player_data WHERE uuid = ?), CURRENT_TIMESTAMP), CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, TRUE)
                        ON CONFLICT(uuid) DO UPDATE SET
                            current_name = excluded.current_name,
                            last_login = CURRENT_TIMESTAMP,
                            current_session_start = CURRENT_TIMESTAMP,
                            last_ip = excluded.last_ip,
                            is_online = TRUE
                        """;
                    executeUpdate(upsertPlayerSQL, stmt -> {
                        stmt.setString(1, uuid.toString());
                        stmt.setString(2, playerName);
                        stmt.setString(3, uuid.toString());
                        stmt.setString(4, ipAddress);
                    });
                }

                // Session-Eintrag erstellen
                String insertSessionSQL = """
                    INSERT INTO player_sessions (uuid, player_name, login_time, ip_address, server_name)
                    VALUES (?, ?, CURRENT_TIMESTAMP, ?, ?)
                    """;
                executeUpdate(insertSessionSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                    stmt.setString(2, playerName);
                    stmt.setString(3, ipAddress);
                    stmt.setString(4, serverName);
                });

                // IP-Historie aktualisieren
                String upsertIPSQL = mysql
                        ? """
                            INSERT INTO player_ips (uuid, ip_address, first_seen, last_seen)
                            VALUES (?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                            ON DUPLICATE KEY UPDATE last_seen = CURRENT_TIMESTAMP
                            """
                        : """
                            INSERT INTO player_ips (uuid, ip_address, first_seen, last_seen)
                            VALUES (?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                            ON CONFLICT(uuid, ip_address) DO UPDATE SET
                                last_seen = CURRENT_TIMESTAMP
                            """;
                executeUpdate(upsertIPSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                    stmt.setString(2, ipAddress);
                });
            });
        }

        /**
         * Registriert einen Spieler-Logout (asynchron)
         */
        public void onPlayerLogout(UUID uuid, String playerName) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                if ("mysql".equalsIgnoreCase(dbType)) {
                    Timestamp lastLogout = executeQuery(
                            "SELECT last_logout FROM player_data WHERE uuid = ?",
                            stmt -> {
                                stmt.setString(1, uuid.toString());
                                ResultSet rs = stmt.executeQuery();
                                return rs.next() ? rs.getTimestamp("last_logout") : null;
                            });

                    String mysqlSessionSQL = """
                        UPDATE player_sessions
                        SET logout_time = CURRENT_TIMESTAMP,
                            duration_seconds = TIMESTAMPDIFF(SECOND, login_time, CURRENT_TIMESTAMP)
                        WHERE uuid = ? AND logout_time IS NULL
                        """;
                    executeUpdate(mysqlSessionSQL, stmt -> {
                        stmt.setString(1, uuid.toString());
                    });

                    Timestamp since = lastLogout != null ? lastLogout : new Timestamp(0L);
                    String mysqlPlayerSQL = """
                        UPDATE player_data
                        SET total_playtime_seconds = total_playtime_seconds + COALESCE((
                            SELECT SUM(ps.duration_seconds)
                            FROM player_sessions ps
                            WHERE ps.uuid = ? AND ps.logout_time IS NOT NULL AND ps.duration_seconds IS NOT NULL
                            AND ps.login_time > ?
                        ), 0),
                        last_logout = CURRENT_TIMESTAMP,
                        current_session_start = NULL,
                        is_online = FALSE
                        WHERE uuid = ?
                        """;
                    executeUpdate(mysqlPlayerSQL, stmt -> {
                        stmt.setString(1, uuid.toString());
                        stmt.setTimestamp(2, since);
                        stmt.setString(3, uuid.toString());
                    });
                    return;
                }

                // Aktuelle Session finden und aktualisieren
                String updateSessionSQL = """
                    UPDATE player_sessions
                    SET logout_time = CURRENT_TIMESTAMP,
                        duration_seconds = CAST((julianday(CURRENT_TIMESTAMP) - julianday(login_time)) * 86400 AS INTEGER)
                    WHERE uuid = ? AND logout_time IS NULL
                    """;
                executeUpdate(updateSessionSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                });

                // Gesamtspielzeit aktualisieren und Spieler als offline markieren
                String updatePlayerSQL = """
                    UPDATE player_data
                    SET last_logout = CURRENT_TIMESTAMP,
                        current_session_start = NULL,
                        is_online = FALSE,
                        total_playtime_seconds = total_playtime_seconds + COALESCE((
                            SELECT SUM(duration_seconds)
                            FROM player_sessions
                            WHERE uuid = ? AND logout_time IS NOT NULL
                            AND duration_seconds IS NOT NULL
                        ), 0) - COALESCE((
                            SELECT SUM(duration_seconds)
                            FROM player_sessions
                            WHERE uuid = ? AND logout_time IS NOT NULL
                            AND duration_seconds IS NOT NULL
                            AND login_time > COALESCE((SELECT last_logout FROM player_data WHERE uuid = ?), '1970-01-01')
                        ), 0)
                    WHERE uuid = ?
                    """;
                executeUpdate(updatePlayerSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                    stmt.setString(2, uuid.toString());
                    stmt.setString(3, uuid.toString());
                    stmt.setString(4, uuid.toString());
                });

                // Einfacherer Ansatz: Spielzeit nur für diese Session addieren
                String updatePlaytimeSQL = """
                    UPDATE player_data
                    SET total_playtime_seconds = total_playtime_seconds + (
                        SELECT COALESCE(SUM(duration_seconds), 0)
                        FROM player_sessions
                        WHERE uuid = ? AND logout_time IS NOT NULL
                        AND duration_seconds IS NOT NULL
                        AND login_time > COALESCE((SELECT last_logout FROM player_data WHERE uuid = ?), '1970-01-01')
                    )
                    WHERE uuid = ?
                    """;
                executeUpdate(updatePlaytimeSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                    stmt.setString(2, uuid.toString());
                    stmt.setString(3, uuid.toString());
                });
            });
        }

        /**
         * Holt Spieler-Informationen anhand UUID oder Name
         */
        public Optional<PlayerProfile> getPlayerProfile(String identifier) {
            String sql;
            if (identifier.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
                sql = "SELECT * FROM player_data WHERE uuid = ?";
            } else {
                sql = "SELECT * FROM player_data WHERE current_name = ?";
            }

            return executeQuery(sql, stmt -> {
                stmt.setString(1, identifier);
                ResultSet rs = stmt.executeQuery();
                if (rs.next()) {
                    return Optional.of(mapPlayerProfile(rs));
                }
                return Optional.empty();
            });
        }

        /**
         * Holt Login-Historie für einen Spieler
         */
        public List<PlayerSession> getPlayerSessions(String uuid, int limit) {
            String sql = "SELECT * FROM player_sessions WHERE uuid = ? ORDER BY login_time DESC LIMIT ?";
            return executeQuery(sql, stmt -> {
                stmt.setString(1, uuid);
                stmt.setInt(2, limit);
                ResultSet rs = stmt.executeQuery();
                List<PlayerSession> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(mapPlayerSession(rs));
                }
                return result;
            });
        }

        /**
         * Holt IP-Historie für einen Spieler
         */
        public List<PlayerIP> getPlayerIPs(String uuid) {
            String sql = "SELECT * FROM player_ips WHERE uuid = ? ORDER BY last_seen DESC";
            return executeQuery(sql, stmt -> {
                stmt.setString(1, uuid);
                ResultSet rs = stmt.executeQuery();
                List<PlayerIP> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(mapPlayerIP(rs));
                }
                return result;
            });
        }

        /**
         * Findet Alt-Accounts (Spieler mit gemeinsamen IPs)
         * @param uuid UUID des Spielers
         * @return Liste von Alt-Account Informationen (UUID, Name, gemeinsame IPs)
         */
        public List<AltAccountInfo> findAltAccounts(String uuid) {
            List<AltAccountInfo> altAccounts = new ArrayList<>();
            // Erst alle IPs des Spielers holen
            List<String> playerIps = new ArrayList<>();
            String ipSql = "SELECT DISTINCT ip_address FROM player_ips WHERE uuid = ?";
            List<String> ips = executeQuery(ipSql, stmt -> {
                stmt.setString(1, uuid);
                ResultSet rs = stmt.executeQuery();
                List<String> result = new ArrayList<>();
                while (rs.next()) {
                    String ip = rs.getString("ip_address");
                    if (ip != null && !ip.isEmpty() && !ip.equals("Unbekannt")) {
                        result.add(ip);
                    }
                }
                return result;
            });
            playerIps.addAll(ips);

            plugin.getLogger().info("[AltAccount] Player " + uuid + " has IPs: " + playerIps);

            if (playerIps.isEmpty()) {
                return altAccounts;
            }

            // Für jede IP alle Spieler finden, die diese IP genutzt haben
            Map<String, Set<String>> ipToUuids = new HashMap<>();
            Map<String, String> uuidToName = new HashMap<>();

            String placeholders = String.join(",", Collections.nCopies(playerIps.size(), "?"));
            // Join mit player_data um current_name zu bekommen
            String findSql = "SELECT DISTINCT pi.uuid, pd.current_name, pi.ip_address FROM player_ips pi " +
                    "JOIN player_data pd ON pi.uuid = pd.uuid " +
                    "WHERE pi.ip_address IN (" + placeholders + ")";
            executeQuery(findSql, stmt -> {
                for (int i = 0; i < playerIps.size(); i++) {
                    stmt.setString(i + 1, playerIps.get(i));
                }
                ResultSet rs = stmt.executeQuery();
                while (rs.next()) {
                    String foundUuid = rs.getString("uuid");
                    String name = rs.getString("current_name");
                    String ip = rs.getString("ip_address");

                    if (!foundUuid.equals(uuid)) {
                        ipToUuids.computeIfAbsent(foundUuid, k -> new HashSet<>()).add(ip);
                        uuidToName.put(foundUuid, name);
                    }
                }
                return null;
            });

            plugin.getLogger().info("[AltAccount] Found other players with shared IPs: " + ipToUuids);

            // AltAccountInfo Objekte erstellen
            for (Map.Entry<String, Set<String>> entry : ipToUuids.entrySet()) {
                String altUuid = entry.getKey();
                Set<String> sharedIps = entry.getValue();
                String altName = uuidToName.getOrDefault(altUuid, "Unbekannt");
                altAccounts.add(new AltAccountInfo(altUuid, altName, new ArrayList<>(sharedIps)));
            }

            // Nach Anzahl gemeinsamer IPs sortieren (absteigend)
            altAccounts.sort((a, b) -> Integer.compare(b.sharedIps().size(), a.sharedIps().size()));

            return altAccounts;
        }

        /**
         * Repräsentiert einen Alt-Account mit gemeinsamen IPs
         */
        public record AltAccountInfo(
                String uuid,
                String name,
                List<String> sharedIps
        ) {}

        /**
         * Aktualisiert den Spielernamen (bei Namensänderung)
         */
        public void updatePlayerName(UUID uuid, String newName) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                String sql = "UPDATE player_data SET current_name = ? WHERE uuid = ?";
                executeUpdate(sql, stmt -> {
                    stmt.setString(1, newName);
                    stmt.setString(2, uuid.toString());
                });
            });
        }

        /**
         * Prüft ob ein Spieler aktuell online ist (laut DB)
         */
        public boolean isPlayerOnline(UUID uuid) {
            String sql = "SELECT is_online FROM player_data WHERE uuid = ?";
            return executeQuery(sql, stmt -> {
                stmt.setString(1, uuid.toString());
                ResultSet rs = stmt.executeQuery();
                if (rs.next()) {
                    return rs.getBoolean("is_online");
                }
                return false;
            });
        }

        /**
         * Holt alle Spieler, die laut DB noch online sind (für Cleanup bei Server-Neustart)
         */
        public List<String> getStuckOnlinePlayers() {
            String sql = "SELECT uuid, current_name FROM player_data WHERE is_online = TRUE";
            return executeQuery(sql, stmt -> {
                ResultSet rs = stmt.executeQuery();
                List<String> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(rs.getString("uuid") + ":" + rs.getString("current_name"));
                }
                return result;
            });
        }

        /**
         * Setzt Spieler als offline (für Cleanup bei Server-Neustart)
         */
        public void forceOffline(UUID uuid) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                // Offene Sessions schließen
                String durationExpr = "mysql".equalsIgnoreCase(dbType)
                        ? "TIMESTAMPDIFF(SECOND, login_time, CURRENT_TIMESTAMP)"
                        : "CAST((julianday(CURRENT_TIMESTAMP) - julianday(login_time)) * 86400 AS INTEGER)";
                String updateSessionSQL = "UPDATE player_sessions SET logout_time = CURRENT_TIMESTAMP, duration_seconds = "
                        + durationExpr + " WHERE uuid = ? AND logout_time IS NULL";
                executeUpdate(updateSessionSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                });

                // Spieler als offline markieren
                String updatePlayerSQL = "UPDATE player_data SET is_online = FALSE, current_session_start = NULL WHERE uuid = ?";
                executeUpdate(updatePlayerSQL, stmt -> {
                    stmt.setString(1, uuid.toString());
                });
            });
        }

        private PlayerProfile mapPlayerProfile(ResultSet rs) throws SQLException {
            return new PlayerProfile(
                    rs.getString("uuid"),
                    rs.getString("current_name"),
                    rs.getTimestamp("first_join"),
                    rs.getTimestamp("last_login"),
                    rs.getTimestamp("last_logout"),
                    rs.getLong("total_playtime_seconds"),
                    rs.getTimestamp("current_session_start"),
                    rs.getString("last_ip"),
                    rs.getBoolean("is_online")
            );
        }

        private PlayerSession mapPlayerSession(ResultSet rs) throws SQLException {
            return new PlayerSession(
                    rs.getInt("id"),
                    rs.getString("uuid"),
                    rs.getString("player_name"),
                    rs.getTimestamp("login_time"),
                    rs.getTimestamp("logout_time"),
                    rs.getLong("duration_seconds"),
                    rs.getString("ip_address"),
                    rs.getString("server_name")
            );
        }

        private PlayerIP mapPlayerIP(ResultSet rs) throws SQLException {
            return new PlayerIP(
                    rs.getInt("id"),
                    rs.getString("uuid"),
                    rs.getString("ip_address"),
                    rs.getTimestamp("first_seen"),
                    rs.getTimestamp("last_seen")
            );
        }

        public void close() {
            if (connection != null) {
                try {
                    connection.close();
                } catch (Exception e) {
                    plugin.getLogger().warning("Fehler beim Schließen der Spieler-Datenbank: " + e.getMessage());
                }
            }
            if (dataSource != null) {
                dataSource.close();
            }
        }

        /**
         * Repräsentiert ein Spieler-Profil
         */
        public record PlayerProfile(
                String uuid,
                String currentName,
                Timestamp firstJoin,
                Timestamp lastLogin,
                Timestamp lastLogout,
                long totalPlaytimeSeconds,
                Timestamp currentSessionStart,
                String lastIp,
                boolean isOnline
        ) {
            public long getCurrentSessionPlaytime() {
                if (currentSessionStart != null && isOnline) {
                    return (System.currentTimeMillis() - currentSessionStart.getTime()) / 1000;
                }
                return 0;
            }

            public long getTotalPlaytimeWithCurrent() {
                return totalPlaytimeSeconds + getCurrentSessionPlaytime();
            }

            public String formatPlaytime(long seconds) {
                long weeks = seconds / 604800;
                long days = (seconds % 604800) / 86400;
                long hours = (seconds % 86400) / 3600;
                long minutes = (seconds % 3600) / 60;
                long secs = seconds % 60;

                StringBuilder sb = new StringBuilder();
                if (weeks > 0) sb.append(weeks).append("w ");
                if (days > 0) sb.append(days).append("d ");
                if (hours > 0) sb.append(hours).append("h ");
                if (minutes > 0) sb.append(minutes).append("m ");
                if (secs > 0 || sb.isEmpty()) sb.append(secs).append("s");
                return sb.toString().trim();
            }
        }

        /**
         * Repräsentiert eine Spieler-Session (Login/Logout)
         */
        public record PlayerSession(
                int id,
                String uuid,
                String playerName,
                Timestamp loginTime,
                Timestamp logoutTime,
                long durationSeconds,
                String ipAddress,
                String serverName
        ) {
            public boolean isActive() {
                return logoutTime == null;
            }

            public String getFormattedDuration() {
                if (durationSeconds <= 0) return "Unbekannt";
                long weeks = durationSeconds / 604800;
                long days = (durationSeconds % 604800) / 86400;
                long hours = (durationSeconds % 86400) / 3600;
                long minutes = (durationSeconds % 3600) / 60;
                long secs = durationSeconds % 60;

                StringBuilder sb = new StringBuilder();
                if (weeks > 0) sb.append(weeks).append("w ");
                if (days > 0) sb.append(days).append("d ");
                if (hours > 0) sb.append(hours).append("h ");
                if (minutes > 0) sb.append(minutes).append("m ");
                if (secs > 0 || sb.isEmpty()) sb.append(secs).append("s");
                return sb.toString().trim();
            }
        }

        /**
         * Repräsentiert eine IP-Adresse in der Historie
         */
        public record PlayerIP(
                int id,
                String uuid,
                String ipAddress,
                Timestamp firstSeen,
                Timestamp lastSeen
        ) {}
    }

    /** Gibt host:port der konfigurierten MySQL-Verbindung zurück (für Fehlermeldungen). */
    private static String mysqlHostPort(AutoBanSync plugin) {
        return plugin.getConfig().getString("database.mysql.host", "localhost") + ":" + plugin.getConfig().getInt("database.mysql.port", 3306);
    }

    /**
     * Ban-Datenbank für Ban-IDs und Metadaten.
     * Bei database.type=mysql wird die geteilte MySQL-Datenbank genutzt, damit
     * Bans auf allen Servern übernommen werden können; sonst lokale SQLite-Datei.
     */
    public static class LocalBanDatabase {
        private final AutoBanSync plugin;
        private Connection connection; // Nur SQLite
        private HikariDataSource dataSource; // Nur MySQL
        private String dbType = "sqlite";
        private final AtomicInteger banCounter = new AtomicInteger(0);
        private final DateTimeFormatter idFormatter = DateTimeFormatter.ofPattern("yyyyMMdd");

        public LocalBanDatabase(AutoBanSync plugin) {
            this.plugin = plugin;
            initializeDatabase();
        }

        /** Aktuell genutzter Datenbanktyp (mysql oder sqlite nach Fallback). */
        public String getDatabaseType() {
            return dbType;
        }

        private boolean isMySQL() {
            return "mysql".equalsIgnoreCase(dbType) && dataSource != null;
        }

        private void initializeDatabase() {
            boolean mysqlSuccess = false;
            if ("mysql".equalsIgnoreCase(plugin.getConfig().getString("database.type", "sqlite"))) {
                try {
                    initializeMySQL();
                    mysqlSuccess = true;
                } catch (Exception e) {
                    plugin.getLogger().warning("MySQL-Verbindung für Ban-Datenbank fehlgeschlagen (" + mysqlHostPort(plugin) + "), Fallback auf lokale SQLite: " + e.getMessage());
                }
            }

            if (!mysqlSuccess) {
                dbType = "sqlite";
                try {
                    initializeSQLite();
                } catch (Exception e) {
                    plugin.getLogger().log(Level.SEVERE, "Fehler beim Initialisieren der lokalen Ban-Datenbank", e);
                    return;
                }
            }

            try {
                createTables();
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Fehler beim Erstellen der Ban-Tabellen", e);
                return;
            }

            // Counter initialisieren (höchste ID des heutigen Tages finden)
            loadCounter();

            plugin.getLogger().info("Ban-Datenbank initialisiert (" + dbType + ")");
        }

        private void initializeSQLite() throws Exception {
            File dbFile = new File(plugin.getDataFolder(), "bans.db");
            connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
        }

        private void initializeMySQL() throws Exception {
            String host = plugin.getConfig().getString("database.mysql.host", "localhost");
            int port = plugin.getConfig().getInt("database.mysql.port", 3306);
            String database = plugin.getConfig().getString("database.mysql.database", "autobansync");
            String username = plugin.getConfig().getString("database.mysql.username", "root");
            String password = plugin.getConfig().getString("database.mysql.password", "");
            String parameters = plugin.getConfig().getString("database.mysql.parameters", "useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC");

            String url = String.format("jdbc:mysql://%s:%d/%s?%s", host, port, database, parameters);

            HikariConfig config = new HikariConfig();
            config.setJdbcUrl(url);
            config.setUsername(username);
            config.setPassword(password);
            config.setMaximumPoolSize(plugin.getConfig().getInt("database.mysql.pool.max-size", 10));
            config.setMinimumIdle(plugin.getConfig().getInt("database.mysql.pool.min-idle", 2));
            config.setConnectionTimeout(plugin.getConfig().getLong("database.mysql.pool.connection-timeout", 30000));
            config.setIdleTimeout(plugin.getConfig().getLong("database.mysql.pool.idle-timeout", 600000));
            config.setMaxLifetime(plugin.getConfig().getLong("database.mysql.pool.max-lifetime", 1800000));
            config.setPoolName("AutoBanSync-BanDB");

            dataSource = new HikariDataSource(config);
            dataSource.getConnection().close(); // Verbindung testen
            dbType = "mysql";
        }

        private void createTables() throws Exception {
            boolean mysql = isMySQL();
            String autoInc = mysql ? "AUTO_INCREMENT" : "AUTOINCREMENT";
            String bigInt = mysql ? "BIGINT" : "INTEGER";
            String varchar64 = mysql ? "VARCHAR(64)" : "TEXT";
            String varchar128 = mysql ? "VARCHAR(128)" : "TEXT";
            String varchar255 = mysql ? "VARCHAR(255)" : "TEXT";
            String timestamp = mysql ? "TIMESTAMP" : "DATETIME";
            String booleanType = mysql ? "BOOLEAN" : "INTEGER";

            String createTableSQL = String.format("""
                CREATE TABLE IF NOT EXISTS local_bans (
                    id %s PRIMARY KEY %s,
                    ban_id %s UNIQUE NOT NULL,
                    player_name %s NOT NULL,
                    player_uuid %s,
                    ban_type %s NOT NULL,
                    reason %s NOT NULL,
                    staff_name %s NOT NULL,
                    server_name %s NOT NULL,
                    created_at %s DEFAULT CURRENT_TIMESTAMP,
                    expires_at %s,
                    api_synced %s DEFAULT FALSE,
                    api_entry_id %s
                )
                """, bigInt, autoInc, varchar64, varchar64, varchar128, varchar64, varchar255, varchar64, varchar64,
                    timestamp, timestamp, booleanType, varchar128);
            executeUpdate(createTableSQL, stmt -> {});

            // MySQL kennt kein "CREATE INDEX IF NOT EXISTS", daher Fehler je Index ignorieren
            for (String indexSql : new String[]{
                    "CREATE INDEX IF NOT EXISTS idx_ban_id ON local_bans(ban_id)",
                    "CREATE INDEX IF NOT EXISTS idx_player_name ON local_bans(player_name)",
                    "CREATE INDEX IF NOT EXISTS idx_player_uuid ON local_bans(player_uuid)",
                    "CREATE INDEX IF NOT EXISTS idx_created_at ON local_bans(created_at)"}) {
                try {
                    executeUpdate(indexSql, stmt -> {});
                } catch (Exception ignored) {
                    // Index existiert bereits oder wird von MySQL nicht unterstützt
                }
            }
        }

        /** Synchronisierte Query-Ausführung (SQLite-Connection ist nicht threadsicher). */
        private <T> T executeQuery(String sql, SQLExceptionFunction<PreparedStatement, T> mapper) {
            try {
                if (isMySQL()) {
                    try (Connection conn = dataSource.getConnection();
                         PreparedStatement stmt = conn.prepareStatement(sql)) {
                        return mapper.apply(stmt);
                    }
                } else {
                    synchronized (this) {
                        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                            return mapper.apply(stmt);
                        }
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("SQL Fehler in executeQuery: " + e.getMessage());
                throw new RuntimeException(e);
            }
        }

        /** Synchronisierte Update-Ausführung (SQLite-Connection ist nicht threadsicher). */
        private int executeUpdate(String sql, SQLExceptionConsumer<PreparedStatement> binder) {
            try {
                if (isMySQL()) {
                    try (Connection conn = dataSource.getConnection();
                         PreparedStatement stmt = conn.prepareStatement(sql)) {
                        binder.accept(stmt);
                        return stmt.executeUpdate();
                    }
                } else {
                    synchronized (this) {
                        try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                            binder.accept(stmt);
                            return stmt.executeUpdate();
                        }
                    }
                }
            } catch (SQLException e) {
                plugin.getLogger().warning("SQL Fehler in executeUpdate: " + e.getMessage());
                throw new RuntimeException(e);
            }
        }

        @FunctionalInterface
        private interface SQLExceptionConsumer<T> {
            void accept(T t) throws SQLException;
        }

        @FunctionalInterface
        private interface SQLExceptionFunction<T, R> {
            R apply(T t) throws SQLException;
        }

        private void loadCounter() {
            try {
                String today = LocalDateTime.now().format(idFormatter);
                int maxId = executeQuery(
                        "SELECT MAX(CAST(SUBSTR(ban_id, INSTR(ban_id, '-') + 1) AS " + (isMySQL() ? "SIGNED" : "INTEGER") + ")) FROM local_bans WHERE ban_id LIKE ?",
                        stmt -> {
                            stmt.setString(1, "ABS-" + today + "-%");
                            ResultSet rs = stmt.executeQuery();
                            return rs.next() ? rs.getInt(1) : 0;
                        });
                banCounter.set(maxId);
            } catch (Exception e) {
                plugin.getLogger().warning("Konnte Ban-Counter nicht laden: " + e.getMessage());
            }
        }

        /**
         * Generiert eine neue eindeutige Ban-ID im Format: ABS-YYYYMMDD-NNNN
         * Bei MySQL wird der Zähler serverseitig aus der geteilten DB gelesen,
         * damit mehrere Server keine doppelten IDs erzeugen.
         */
        public synchronized String generateBanId() {
            String today = LocalDateTime.now().format(idFormatter);
            int next = banCounter.incrementAndGet();
            if (isMySQL()) {
                try {
                    int maxId = executeQuery(
                            "SELECT MAX(CAST(SUBSTR(ban_id, INSTR(ban_id, '-') + 1) AS " + (isMySQL() ? "SIGNED" : "INTEGER") + ")) FROM local_bans WHERE ban_id LIKE ?",
                            stmt -> {
                                stmt.setString(1, "ABS-" + today + "-%");
                                ResultSet rs = stmt.executeQuery();
                                return rs.next() ? rs.getInt(1) : 0;
                            });
                    if (maxId >= next) {
                        next = banCounter.updateAndGet(v -> Math.max(v, maxId) + 1);
                    }
                } catch (Exception e) {
                    plugin.getLogger().warning("Konnte Ban-Counter nicht synchronisieren: " + e.getMessage());
                }
            }
            return String.format("ABS-%s-%04d", today, next);
        }

        /**
         * Speichert einen lokalen Ban-Eintrag
         */
        public boolean saveBan(String banId, String playerName, String playerUuid, String banType,
                               String reason, String staffName, String serverName, Date expiresAt) {
            String sql = """
                INSERT INTO local_bans (ban_id, player_name, player_uuid, ban_type, reason, staff_name, server_name, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
            try {
                executeUpdate(sql, stmt -> {
                    stmt.setString(1, banId);
                    stmt.setString(2, playerName);
                    stmt.setString(3, playerUuid);
                    stmt.setString(4, banType);
                    stmt.setString(5, reason);
                    stmt.setString(6, staffName);
                    stmt.setString(7, serverName);
                    if (expiresAt != null) {
                        stmt.setTimestamp(8, new Timestamp(expiresAt.getTime()));
                    } else {
                        stmt.setNull(8, Types.TIMESTAMP);
                    }
                });
                return true;
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Fehler beim Speichern des lokalen Bans: " + banId, e);
                return false;
            }
        }
        /**
         * Aktualisiert die API-Sync-Informationen für einen lokalen Ban
         */
        public void markApiSynced(String banId, String apiEntryId) {
            String sql = "UPDATE local_bans SET api_synced = TRUE, api_entry_id = ? WHERE ban_id = ?";
            try {
                executeUpdate(sql, stmt -> {
                    stmt.setString(1, apiEntryId);
                    stmt.setString(2, banId);
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Aktualisieren des API-Sync-Status: " + e.getMessage());
            }
        }

        /**
         * Holt einen Ban-Eintrag anhand der Ban-ID
         */
        public Optional<LocalBanEntry> getBanById(String banId) {
            String sql = "SELECT * FROM local_bans WHERE ban_id = ?";
            try {
                return executeQuery(sql, stmt -> {
                    stmt.setString(1, banId);
                    ResultSet rs = stmt.executeQuery();
                    if (rs.next()) {
                        return Optional.of(mapResultSet(rs));
                    }
                    return Optional.empty();
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Abrufen des Bans: " + e.getMessage());
                return Optional.empty();
            }
        }

        /**
         * Holt den neuesten Ban für einen Spieler (nach Namen oder UUID)
         */
        public Optional<LocalBanEntry> getLatestBanForPlayer(String playerName, String playerUuid) {
            String sql = "SELECT * FROM local_bans WHERE player_name = ? OR player_uuid = ? ORDER BY created_at DESC LIMIT 1";
            try {
                return executeQuery(sql, stmt -> {
                    stmt.setString(1, playerName);
                    stmt.setString(2, playerUuid);
                    ResultSet rs = stmt.executeQuery();
                    if (rs.next()) {
                        return Optional.of(mapResultSet(rs));
                    }
                    return Optional.empty();
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Abrufen des neuesten Bans: " + e.getMessage());
                return Optional.empty();
            }
        }

        /**
         * Holt den neuesten aktiven Ban/Tempban für einen Spieler (Mutes ausgeschlossen)
         */
        public Optional<LocalBanEntry> getLatestActiveBanForPlayer(String playerName, String playerUuid) {
            String sql = "SELECT * FROM local_bans WHERE (player_name = ? OR player_uuid = ?) " +
                    "AND ban_type IN ('ban', 'tempban') " +
                    "AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP) " +
                    "ORDER BY created_at DESC LIMIT 1";
            try {
                return executeQuery(sql, stmt -> {
                    stmt.setString(1, playerName);
                    stmt.setString(2, playerUuid);
                    ResultSet rs = stmt.executeQuery();
                    if (rs.next()) {
                        return Optional.of(mapResultSet(rs));
                    }
                    return Optional.empty();
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Abrufen des neuesten Bans: " + e.getMessage());
                return Optional.empty();
            }
        }

        /**
         * Prüft ob ein Spieler aktuell gebannt ist (lokal)
         */
        public boolean isPlayerBanned(String playerName, String playerUuid) {
            String sql = "SELECT 1 FROM local_bans WHERE (player_name = ? OR player_uuid = ?) " +
                    "AND ban_type IN ('ban', 'tempban') " +
                    "AND (expires_at IS NULL OR expires_at > CURRENT_TIMESTAMP) LIMIT 1";
            try {
                return executeQuery(sql, stmt -> {
                    stmt.setString(1, playerName);
                    stmt.setString(2, playerUuid);
                    ResultSet rs = stmt.executeQuery();
                    return rs.next();
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Prüfen des Ban-Status: " + e.getMessage());
                return false;
            }
        }

        /**
         * Holt alle Bans mit einer ID größer als die angegebene ID.
         * Die ID ist monoton steigend und damit unabhängig von Uhrzeit/Zeitzone.
         */
        public List<LocalBanEntry> getBansAfterId(int lastId) {
            String sql = "SELECT * FROM local_bans WHERE id > ? ORDER BY id ASC";
            try {
                return executeQuery(sql, stmt -> {
                    stmt.setInt(1, lastId);
                    ResultSet rs = stmt.executeQuery();
                    List<LocalBanEntry> bans = new ArrayList<>();
                    while (rs.next()) {
                        bans.add(mapResultSet(rs));
                    }
                    return bans;
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Abrufen neuer Bans: " + e.getMessage());
                return new ArrayList<>();
            }
        }

        /**
         * Löscht alle Ban-Einträge aus der lokalen Datenbank (Banlog clearen)
         */
        public List<LocalBanEntry> getBanLogEntries(int limit, int offset) {
            String sql = "SELECT * FROM local_bans ORDER BY id DESC LIMIT ? OFFSET ?";
            try {
                return executeQuery(sql, stmt -> {
                    stmt.setInt(1, limit);
                    stmt.setInt(2, offset);
                    ResultSet rs = stmt.executeQuery();
                    List<LocalBanEntry> bans = new ArrayList<>();
                    while (rs.next()) {
                        bans.add(mapResultSet(rs));
                    }
                    return bans;
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Abrufen des Banlogs: " + e.getMessage());
                return new ArrayList<>();
            }
        }

        public int getBanLogCount() {
            String sql = "SELECT COUNT(*) FROM local_bans";
            try {
                return executeQuery(sql, stmt -> {
                    ResultSet rs = stmt.executeQuery();
                    return rs.next() ? rs.getInt(1) : 0;
                });
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Zaehlen des Banlogs: " + e.getMessage());
                return -1;
            }
        }

        public boolean clearBanLog() {
            String sql = "DELETE FROM local_bans";
            try {
                int deleted = executeUpdate(sql, stmt -> {});
                plugin.getLogger().info("Banlog geleert: " + deleted + " Einträge entfernt.");
                return true;
            } catch (Exception e) {
                plugin.getLogger().log(Level.SEVERE, "Fehler beim Leeren des Banlogs", e);
                return false;
            }
        }

        /**
         * Löscht einen spezifischen Ban-Eintrag anhand der Ban-ID
         */
        public boolean deleteBan(String banId) {
            String sql = "DELETE FROM local_bans WHERE ban_id = ?";
            try {
                int deleted = executeUpdate(sql, stmt -> stmt.setString(1, banId));
                if (deleted > 0) {
                    plugin.getLogger().info("Ban-Eintrag gelöscht: " + banId);
                    return true;
                }
                return false;
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Fehler beim Löschen des Ban-Eintrags: " + banId, e);
                return false;
            }
        }

        /**
         * Löscht alle Ban-Einträge für einen Spieler (Name oder UUID)
         */
        public boolean deleteAllBansForPlayer(String playerName, String playerUuid) {
            String sql = "DELETE FROM local_bans WHERE player_name = ? OR player_uuid = ?";
            try {
                int deleted = executeUpdate(sql, stmt -> {
                    stmt.setString(1, playerName);
                    stmt.setString(2, playerUuid);
                });
                if (deleted > 0) {
                    plugin.getLogger().info("Ban-Einträge für Spieler gelöscht: " + playerName + " (" + deleted + ")");
                    return true;
                }
                return false;
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Fehler beim Löschen der Ban-Einträge für: " + playerName, e);
                return false;
            }
        }

        /**
         * Löscht den neuesten Ban-Eintrag für einen Spieler
         */
        public boolean deleteLatestBanForPlayer(String playerName, String playerUuid) {
            String sql = "DELETE FROM local_bans WHERE id = (SELECT id FROM local_bans WHERE player_name = ? OR player_uuid = ? ORDER BY created_at DESC LIMIT 1)";
            try {
                int deleted = executeUpdate(sql, stmt -> {
                    stmt.setString(1, playerName);
                    stmt.setString(2, playerUuid);
                });
                if (deleted > 0) {
                    plugin.getLogger().info("Neuester Ban-Eintrag für Spieler gelöscht: " + playerName);
                    return true;
                }
                return false;
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Fehler beim Löschen des neuesten Ban-Eintrags für: " + playerName, e);
                return false;
            }
        }

        private LocalBanEntry mapResultSet(ResultSet rs) throws SQLException {
            return new LocalBanEntry(
                    rs.getInt("id"),
                    rs.getString("ban_id"),
                    rs.getString("player_name"),
                    rs.getString("player_uuid"),
                    rs.getString("ban_type"),
                    rs.getString("reason"),
                    rs.getString("staff_name"),
                    rs.getString("server_name"),
                    rs.getTimestamp("created_at"),
                    rs.getTimestamp("expires_at"),
                    rs.getBoolean("api_synced"),
                    rs.getString("api_entry_id")
            );
        }

        public void close() {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException e) {
                    plugin.getLogger().warning("Fehler beim Schließen der Datenbank: " + e.getMessage());
                }
            }
            if (dataSource != null) {
                dataSource.close();
            }
        }

        /**
         * Repräsentiert einen lokalen Ban-Eintrag
         */
        public record LocalBanEntry(
                int id,
                String banId,
                String playerName,
                String playerUuid,
                String banType,
                String reason,
                String staffName,
                String serverName,
                Timestamp createdAt,
                Timestamp expiresAt,
                boolean apiSynced,
                String apiEntryId
        ) {
            public boolean isExpired() {
                return expiresAt != null && expiresAt.before(new Timestamp(System.currentTimeMillis()));
            }

            public boolean isPermanent() {
                return expiresAt == null;
            }
        }
    }

    private SyncService syncService;
    private BukkitTask syncTask;
    private ReasonConfigManager reasonConfigManager;
    private LocalBanDatabase localBanDatabase;
    private PlayerDatabase playerDatabase;
    private BukkitTask localBanListenerTask;
    private int lastLocalBanId = 0;

    /**
     * Prüft, ob ein Spieler auf der Whitelist (whitelist-players) steht.
     * Abgleich erfolgt case-insensitiv über den Namen oder die UUID.
     */
    boolean isWhitelisted(String playerName, UUID playerUuid) {
        if (playerName == null && playerUuid == null) {
            return false;
        }
        String lowerName = playerName != null ? playerName.toLowerCase(Locale.ROOT) : null;
        String lowerUuid = playerUuid != null ? playerUuid.toString().toLowerCase(Locale.ROOT) : null;

        // 1. Plugin-Whitelist aus config.yml (whitelist-players)
        List<String> whitelist = getConfig().getStringList("whitelist-players");
        for (String whitelisted : whitelist) {
            if (whitelisted == null || whitelisted.isBlank()) {
                continue;
            }
            String lowerWhitelisted = whitelisted.trim().toLowerCase(Locale.ROOT);
            if ((lowerName != null && lowerName.equals(lowerWhitelisted))
                    || (lowerUuid != null && lowerUuid.equals(lowerWhitelisted))) {
                return true;
            }
        }

        // 2. Server-Whitelist (/whitelist add)
        try {
            for (OfflinePlayer whitelistedPlayer : Bukkit.getWhitelistedPlayers()) {
                if (whitelistedPlayer == null) {
                    continue;
                }
                if (lowerUuid != null && whitelistedPlayer.getUniqueId() != null
                        && lowerUuid.equals(whitelistedPlayer.getUniqueId().toString().toLowerCase(Locale.ROOT))) {
                    return true;
                }
                if (lowerName != null && whitelistedPlayer.getName() != null
                        && lowerName.equals(whitelistedPlayer.getName().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
        } catch (Exception ignored) {
            // Server-Whitelist konnte nicht gelesen werden
        }
        return false;
    }

    /** Überladung mit UUID als String (z. B. aus DB/API-Einträgen). */
    boolean isWhitelisted(String playerName, String playerUuid) {
        UUID uuid = null;
        if (playerUuid != null && !playerUuid.isBlank()) {
            try {
                uuid = UUID.fromString(playerUuid.trim());
            } catch (IllegalArgumentException ignored) {
                // Ungültiges UUID-Format: nur Name wird verglichen
            }
        }
        return isWhitelisted(playerName, uuid);
    }

    @Override
    public void onEnable() {
        // Config aktualisieren (neue Defaults mit bestehender Config mergen)
        updateConfig();

        // Initialize LocalBanDatabase (SQLite for local ban IDs)
        this.localBanDatabase = new LocalBanDatabase(this);

        // Initialize PlayerDatabase (SQLite for player data, sessions, IPs)
        this.playerDatabase = new PlayerDatabase(this);

        // Initialize ReasonConfigManager (loads reasons.yml and messages.yml)
        this.reasonConfigManager = new ReasonConfigManager(this);

        this.syncService = new SyncService(this);

        getServer().getPluginManager().registerEvents(this, this);

        AutoBanSyncCommand cmdHandler = new AutoBanSyncCommand(this);
        if (getCommand("autobansync") != null) {
            getCommand("autobansync").setExecutor(cmdHandler);
            getCommand("autobansync").setTabCompleter(cmdHandler);
        }
        // Standalone commands registrieren
        for (String cmdName : List.of("ban", "tempban", "mute", "unban", "banreasons", "baninfo", "playerinfo", "playerlogin", "banlog")) {
            if (getCommand(cmdName) != null) {
                getCommand(cmdName).setExecutor(cmdHandler);
                getCommand(cmdName).setTabCompleter(cmdHandler);
            }
        }

        restartSyncTask();

        // Startup-Sync nur ausführen, wenn auto-sync-enabled true ist
        if (getConfig().getBoolean("sync-on-startup", true) && getConfig().getBoolean("auto-sync-enabled", true)) {
            syncService.runSync(false);
        } else if (getConfig().getBoolean("sync-on-startup", true) && !getConfig().getBoolean("auto-sync-enabled", true)) {
            getLogger().info("Startup-Sync übersprungen, da auto-sync-enabled: false ist.");
        }

        // Cleanup: Spieler, die beim letzten Server-Neustart noch als online markiert waren, als offline setzen
        cleanupStuckOnlinePlayers();

        // Starte Local Ban Listener für Multi-Server Sync (nur bei MySQL)
        startLocalBanListener();

        getLogger().info("AutoBanSync v1.2.0 erfolgreich aktiviert.");
    }

    /**
     * Aktualisiert die Config: fügt fehlende Default-Werte hinzu, behält bestehende Werte bei.
     * Wird bei jedem Plugin-Start aufgerufen.
     */
    private void updateConfig() {
        // Standard-Config laden (aus resources/config.yml)
        saveDefaultConfig();
        
        // Config neu laden um gemergte Werte zu erhalten
        reloadConfig();
        
        // Fehlende Default-Werte setzen (falls neue Keys in Default-Config hinzugefügt wurden)
        boolean changed = false;
        
        // Database defaults
        if (!getConfig().isSet("database.type")) {
            getConfig().set("database.type", "sqlite");
            changed = true;
        }
        if (!getConfig().isSet("database.sqlite.file")) {
            getConfig().set("database.sqlite.file", "playerdata.db");
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.host")) {
            getConfig().set("database.mysql.host", "localhost");
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.port")) {
            getConfig().set("database.mysql.port", 3306);
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.database")) {
            getConfig().set("database.mysql.database", "autobansync");
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.username")) {
            getConfig().set("database.mysql.username", "root");
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.password")) {
            getConfig().set("database.mysql.password", "");
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.parameters")) {
            getConfig().set("database.mysql.parameters", "useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC");
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.pool.max-size")) {
            getConfig().set("database.mysql.pool.max-size", 10);
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.pool.min-idle")) {
            getConfig().set("database.mysql.pool.min-idle", 2);
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.pool.connection-timeout")) {
            getConfig().set("database.mysql.pool.connection-timeout", 30000);
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.pool.idle-timeout")) {
            getConfig().set("database.mysql.pool.idle-timeout", 600000);
            changed = true;
        }
        if (!getConfig().isSet("database.mysql.pool.max-lifetime")) {
            getConfig().set("database.mysql.pool.max-lifetime", 1800000);
            changed = true;
        }
        
        // Local Ban Listener defaults
        if (!getConfig().isSet("local-ban-listener.interval-seconds")) {
            getConfig().set("local-ban-listener.interval-seconds", 5);
            changed = true;
        }
        
        // Player Database defaults
        if (!getConfig().isSet("player-database.track-sessions")) {
            getConfig().set("player-database.track-sessions", true);
            changed = true;
        }
        if (!getConfig().isSet("player-database.track-ips")) {
            getConfig().set("player-database.track-ips", true);
            changed = true;
        }
        if (!getConfig().isSet("player-database.max-sessions-per-player")) {
            getConfig().set("player-database.max-sessions-per-player", 0);
            changed = true;
        }
        if (!getConfig().isSet("player-database.cleanup-old-sessions-days")) {
            getConfig().set("player-database.cleanup-old-sessions-days", 90);
            changed = true;
        }
        
        // Andere Defaults
        if (!getConfig().isSet("sync-interval-minutes")) {
            getConfig().set("sync-interval-minutes", 10);
            changed = true;
        }
        if (!getConfig().isSet("sync-on-startup")) {
            getConfig().set("sync-on-startup", true);
            changed = true;
        }
        if (!getConfig().isSet("auto-sync-enabled")) {
            getConfig().set("auto-sync-enabled", true);
            changed = true;
        }
        if (!getConfig().isSet("connect-timeout-seconds")) {
            getConfig().set("connect-timeout-seconds", 10);
            changed = true;
        }
        if (!getConfig().isSet("read-timeout-seconds")) {
            getConfig().set("read-timeout-seconds", 10);
            changed = true;
        }
        if (!getConfig().isSet("max-entries")) {
            getConfig().set("max-entries", 1000);
            changed = true;
        }
        if (!getConfig().isSet("server-name")) {
            getConfig().set("server-name", "In-Game");
            changed = true;
        }
        if (!getConfig().isSet("ban-reason-prefix")) {
            getConfig().set("ban-reason-prefix", "[AutoBanSync] ");
            changed = true;
        }
        if (!getConfig().isSet("kick-message")) {
            getConfig().set("kick-message", "Du wurdest auf Basis einer verifizierten Server-Meldung gebannt.");
            changed = true;
        }
        if (!getConfig().isSet("default-ban-duration")) {
            getConfig().set("default-ban-duration", "30d");
            changed = true;
        }
        if (!getConfig().isSet("debug-mode")) {
            getConfig().set("debug-mode", false);
            changed = true;
        }
        if (!getConfig().isSet("passby-players")) {
            getConfig().set("passby-players", new ArrayList<>());
            changed = true;
        }
        if (!getConfig().isSet("blacklist-players")) {
            getConfig().set("blacklist-players", new ArrayList<>());
            changed = true;
        }
        if (!getConfig().isSet("whitelist-players")) {
            getConfig().set("whitelist-players", new ArrayList<>());
            changed = true;
        }
        
        if (changed) {
            saveConfig();
            getLogger().info("Config aktualisiert: fehlende Default-Werte hinzugefügt.");
        }
    }

    @Override
    public void onDisable() {
        if (syncTask != null) {
            syncTask.cancel();
        }
        if (localBanListenerTask != null) {
            localBanListenerTask.cancel();
        }
        if (localBanDatabase != null) {
            localBanDatabase.close();
        }
        if (playerDatabase != null) {
            playerDatabase.close();
        }
        getLogger().info("AutoBanSync deaktiviert.");
    }

    /**
     * Bereinigt Spieler, die beim Server-Neustart noch als online markiert waren
     */
    private void cleanupStuckOnlinePlayers() {
        if (playerDatabase == null) return;
        try {
            List<String> stuckPlayers = playerDatabase.getStuckOnlinePlayers();
            if (!stuckPlayers.isEmpty()) {
                getLogger().info("Bereinige " + stuckPlayers.size() + " Spieler, die beim Neustart noch als online markiert waren.");
                for (String entry : stuckPlayers) {
                    String[] parts = entry.split(":", 2);
                    if (parts.length == 2) {
                        try {
                            UUID uuid = UUID.fromString(parts[0]);
                            playerDatabase.forceOffline(uuid);
                        } catch (IllegalArgumentException e) {
                            getLogger().warning("Ungültige UUID in stuck-online Cleanup: " + parts[0]);
                        }
                    }
                }
            }
        } catch (Exception e) {
            getLogger().warning("Fehler beim Bereinigen der stuck-online Spieler: " + e.getMessage());
        }
    }

    /**
     * Initialisiert Ban- und Spieler-Datenbank neu (z. B. nach Wechsel von MySQL zu SQLite).
     */
    /** Prüft config.yml auf gültiges YAML. Gibt eine Fehlermeldung zurück, oder null wenn gültig. */
    public String getConfigFileError() {
        File file = new File(getDataFolder(), "config.yml");
        if (!file.exists()) return null;
        try {
            String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            new YamlConfiguration().loadFromString(content);
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }

    public void reloadDatabases() {
        if (localBanListenerTask != null) {
            localBanListenerTask.cancel();
            localBanListenerTask = null;
        }
        if (localBanDatabase != null) {
            localBanDatabase.close();
            localBanDatabase = null;
        }
        if (playerDatabase != null) {
            playerDatabase.close();
            playerDatabase = null;
        }
        lastLocalBanId = 0;
        this.localBanDatabase = new LocalBanDatabase(this);
        this.playerDatabase = new PlayerDatabase(this);
        startLocalBanListener();
        getLogger().info("Datenbanken neu initialisiert (Ban: " + localBanDatabase.getDatabaseType() +
                ", Spieler: " + playerDatabase.getDatabaseType() + ").");
    }

    public void restartSyncTask() {
        if (syncTask != null) {
            syncTask.cancel();
        }

        // Auto-Sync Timer nur starten, wenn auto-sync-enabled true ist
        if (!getConfig().getBoolean("auto-sync-enabled", true)) {
            getLogger().info("Auto-Sync ist deaktiviert (auto-sync-enabled: false). Kein automatischer Sync-Timer gestartet.");
            return;
        }

        int intervalMinutes = getConfig().getInt("sync-interval-minutes", 10);
        if (intervalMinutes < 1) intervalMinutes = 1;
        long intervalTicks = intervalMinutes * 20L * 60L;

        syncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            syncService.runSync(false);
        }, intervalTicks, intervalTicks);
    }

    /**
     * Startet den Local Ban Listener für Multi-Server Sync.
     * Prüft regelmäßig die lokale Datenbank (shared MySQL) auf neue Bans
     * und wendet diese lokal an (Bukkit BanList).
     */
    private void startLocalBanListener() {
        // Nur bei MySQL (shared DB) sinnvoll
        String dbType = getConfig().getString("database.type", "sqlite");
        
        // Nur bei MySQL (shared DB) sinnvoll
        if (!"mysql".equalsIgnoreCase(dbType)) {
            return;
        }

        int intervalSeconds = getConfig().getInt("local-ban-listener.interval-seconds", 5);
        if (intervalSeconds < 1) intervalSeconds = 1;
        long intervalTicks = intervalSeconds * 20L;

        localBanListenerTask = Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> {
            checkAndApplyNewLocalBans();
        }, intervalTicks, intervalTicks);
    }

    /**
     * Prüft die lokale Datenbank auf neue Bans, die noch nicht lokal angewendet wurden,
     * und fügt sie zur Bukkit BanList hinzu.
     */
    private void checkAndApplyNewLocalBans() {
        try {
            // Hole alle Bans aus der Datenbank, die nach dem letzten Check gespeichert wurden
            List<LocalBanDatabase.LocalBanEntry> newBans = localBanDatabase.getBansAfterId(lastLocalBanId);
            if (newBans.isEmpty()) {
                return;
            }

            int newestId = lastLocalBanId;
            for (LocalBanDatabase.LocalBanEntry ban : newBans) {
                newestId = Math.max(newestId, ban.id());
            }
            lastLocalBanId = newestId;

            // BanList und Kick nur im Main-Thread ändern
            Bukkit.getScheduler().runTask(this, () -> {
                for (LocalBanDatabase.LocalBanEntry ban : newBans) {
                    // Mutes gehören nicht in die BanList
                    if ("mute".equalsIgnoreCase(ban.banType())) {
                        continue;
                    }

                    // Abgelaufene Bans nicht mehr anwenden
                    if (ban.isExpired()) {
                        continue;
                    }

                    // Whitelist-Check: Spieler auf der Whitelist dürfen nicht gebannt werden
                    if (isWhitelisted(ban.playerName(), ban.playerUuid())) {
                        getLogger().info("Spieler " + ban.playerName() + " ist auf der Whitelist, Ban wird übersprungen.");
                        // Falls der Spieler schon gebannt ist, Ban entfernen
                        BanList wlBanList = Bukkit.getBanList(BanList.Type.NAME);
                        if (ban.playerName() != null && wlBanList.isBanned(ban.playerName())) {
                            wlBanList.pardon(ban.playerName());
                        }
                        continue;
                    }

                    // Prüfen ob Ban bereits in Bukkit BanList ist
                    BanList banList = Bukkit.getBanList(BanList.Type.NAME);
                    if (banList.isBanned(ban.playerName())) {
                        continue; // Bereits gebannt
                    }

                    // Ban lokal anwenden
                    Date expiry = ban.isPermanent() ? null : ban.expiresAt();
                    banList.addBan(ban.playerName(), ban.reason(), expiry, ban.staffName());

                    // Falls Spieler online, kicken
                    Player target = Bukkit.getPlayer(ban.playerName());
                    if (target != null) {
                        String duration = ban.isPermanent() ? "Permanent" : formatDurationStatic(
                                Math.max(0, (ban.expiresAt().getTime() - System.currentTimeMillis()) / 1000)
                        );
                        String kickMsgKey = ban.isPermanent() ? "kick-ban" : "kick-tempban";
                        String kickMsg = getReasonConfigManager().formatMessage(
                                getReasonConfigManager().getMessage(kickMsgKey),
                                getReasonConfigManager().createPlaceholders(ban.playerName(), ban.reason(), duration, ban.staffName(),
                                        getConfig().getString("server-name", "In-Game"), ban.banId(), ban.banType())
                        );
                        target.kick(Component.text(kickMsg));
                    }
                }
            });
        } catch (Exception e) {
            getLogger().log(Level.WARNING, "Fehler beim Local Ban Listener: " + e.getMessage(), e);
        }
    }

    public SyncService getSyncService() {
        return syncService;
    }

    public ReasonConfigManager getReasonConfigManager() {
        return reasonConfigManager;
    }

    public LocalBanDatabase getLocalBanDatabase() {
        return localBanDatabase;
    }

    public PlayerDatabase getPlayerDatabase() {
        return playerDatabase;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();

        // Whitelist hat Vorrang vor der Blacklist: Whitelisted Spieler werden nicht gebannt
        if (isWhitelisted(player.getName(), player.getUniqueId())) {
            return;
        }

        List<String> blacklist = getConfig().getStringList("blacklist-players");

        if (blacklist.contains(player.getName())) {
            String reason = getConfig().getString("ban-reason-prefix", "[AutoBanSync] ") + "Auf der globalen Blacklist!";
            BanList banList = Bukkit.getBanList(BanList.Type.NAME);

            if (!banList.isBanned(player.getName())) {
                banList.addBan(player.getName(), reason, (Date) null, "AutoBanSync-Blacklist");
            }
            player.kick(Component.text("Du wurdest aufgrund eines Blacklist-Eintrags permanent gebannt."));
            return;
        }

        // Spieler-Login in Datenbank registrieren
        String ipAddress = player.getAddress() != null ? player.getAddress().getAddress().getHostAddress() : "Unbekannt";
        getLogger().info("[IP-Debug] Player " + player.getName() + " (" + player.getUniqueId() + ") joined with IP: " + ipAddress);
        String serverName = getConfig().getString("server-name", "In-Game");
        if (playerDatabase != null) {
            playerDatabase.onPlayerLogin(player.getUniqueId(), player.getName(), ipAddress, serverName);
        }
    }

    @EventHandler
    public void onPlayerQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        Player player = event.getPlayer();
        // Spieler-Logout in Datenbank registrieren
        if (playerDatabase != null) {
            playerDatabase.onPlayerLogout(player.getUniqueId(), player.getName());
        }
    }

    @EventHandler
    public void onPlayerPreLogin(AsyncPlayerPreLoginEvent event) {
        String playerName = event.getName();
        UUID playerUuid = event.getUniqueId();

        // Whitelist-Check: Spieler auf der Whitelist dürfen nicht vom Ban-Sync daran gehindert werden, beizutreten
        if (isWhitelisted(playerName, playerUuid)) {
            // Spieler ist auf der Whitelist, erlauben dem Spieler das Beitreten
            getLogger().info("Spieler " + playerName + " ist auf der Whitelist, Ban-Login-Sperre wird umgangen.");
            try {
                Bukkit.getScheduler().callSyncMethod(this, () -> {
                    BanList wlBanList = Bukkit.getBanList(BanList.Type.NAME);
                    if (wlBanList.isBanned(playerName)) {
                        wlBanList.pardon(playerName);
                    }
                    return null;
                }).get(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // Ban konnte nicht entfernt werden
            }
            event.setLoginResult(AsyncPlayerPreLoginEvent.Result.ALLOWED);
            return;
        }

        BanList banList = Bukkit.getBanList(BanList.Type.NAME);
        if (banList.isBanned(playerName)) {
            org.bukkit.BanEntry banEntry = banList.getBanEntry(playerName);
            if (banEntry != null) {
                // Get ban details from local database for full kick message
                Optional<LocalBanDatabase.LocalBanEntry> localBan = localBanDatabase.getLatestBanForPlayer(playerName, playerUuid.toString());
                
                String banReason = banEntry.getReason() != null ? banEntry.getReason() : "Kein Grund";
                String staffName = banEntry.getSource() != null ? banEntry.getSource() : "Unbekannt";
                Date expiry = banEntry.getExpiration();
                String banId = localBan.map(LocalBanDatabase.LocalBanEntry::banId).orElse("Unbekannt");
                String banType = localBan.map(LocalBanDatabase.LocalBanEntry::banType).orElse(expiry != null ? "tempban" : "ban");
                
                String duration = "";
                if (expiry != null) {
                    long diff = expiry.getTime() - System.currentTimeMillis();
                    if (diff > 0) {
                        duration = formatDurationStatic(diff / 1000);
                    }
                }

                String kickMsgKey = expiry != null ? "kick-tempban" : "kick-ban";
                String kickMsg = reasonConfigManager.formatMessage(
                        reasonConfigManager.getMessage(kickMsgKey),
                        reasonConfigManager.createPlaceholders(playerName, banReason, duration, staffName,
                                getConfig().getString("server-name", "In-Game"), banId, banType)
                );

                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, Component.text(kickMsg));
                return;
            }
        }

        // Fallback: Ban aus der gemeinsamen Datenbank prüfen, falls der Local Ban Listener
        // noch nicht gelaufen ist (z. B. kurz nach Serverstart oder bei Sync-Verzögerung).
        Optional<LocalBanDatabase.LocalBanEntry> dbBan = localBanDatabase.getLatestActiveBanForPlayer(playerName, playerUuid.toString());
        if (dbBan.isPresent()) {
            LocalBanDatabase.LocalBanEntry ban = dbBan.get();
            String duration = "";
            if (ban.expiresAt() != null) {
                long diff = ban.expiresAt().getTime() - System.currentTimeMillis();
                if (diff > 0) {
                    duration = formatDurationStatic(diff / 1000);
                }
            }
            String kickMsgKey = ban.isPermanent() ? "kick-ban" : "kick-tempban";
            String kickMsg = reasonConfigManager.formatMessage(
                    reasonConfigManager.getMessage(kickMsgKey),
                    reasonConfigManager.createPlaceholders(playerName, ban.reason(), duration, ban.staffName(),
                            getConfig().getString("server-name", "In-Game"), ban.banId(), ban.banType())
            );
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, Component.text(kickMsg));
        }
    }

    /**
     * Static helper to format duration (accessible from event handlers)
     */
    private static String formatDurationStatic(long seconds) {
        if (seconds >= 604800) return (seconds / 604800) + "w";
        if (seconds >= 86400) return (seconds / 86400) + "d";
        if (seconds >= 3600) return (seconds / 3600) + "h";
        if (seconds >= 60) return (seconds / 60) + "m";
        return seconds + "s";
    }

    public record ApiBanEntry(UUID uuid, String username, String reason, long timestamp, String entry_id, String ban_type, long duration_seconds, String server_name) {
        public boolean isValid() {
            return username != null && !username.isEmpty();
        }
    }

    public record ApiResponse(int version, String generated_at, List<ApiBanEntry> entries) {
        public List<ApiBanEntry> bans() {
            return entries != null ? entries : new ArrayList<>();
        }
    }

    public static class ApiClient {
        private final AutoBanSync plugin;
        private final HttpClient httpClient;
        private final Gson gson;

        public ApiClient(AutoBanSync plugin) {
            this.plugin = plugin;
            this.httpClient = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(plugin.getConfig().getInt("connect-timeout-seconds", 10)))
                    .build();
            this.gson = new Gson();
        }

        public ApiResponse fetchBans() throws Exception {
            String url = plugin.getConfig().getString("api-url");
            if (url == null || url.isEmpty() || url.contains("example.com")) {
                throw new IllegalStateException("API-URL ist nicht korrekt in der config.yml konfiguriert!");
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Accept", "application/json")
                    .header("User-Agent", "AutoBanSync-PaperPlugin")
                    .timeout(Duration.ofSeconds(plugin.getConfig().getInt("read-timeout-seconds", 10)))
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new ApiException("HTTP-Fehlerstatus erhalten: " + response.statusCode(), response.statusCode());
            }

            try {
                ApiResponse apiResponse = gson.fromJson(response.body(), ApiResponse.class);
                if (apiResponse == null || apiResponse.bans() == null) {
                    throw new ApiException("Ungültige JSON-Struktur.", response.statusCode());
                }
                return apiResponse;
            } catch (JsonSyntaxException e) {
                throw new ApiException("JSON-Parsing-Fehler: " + e.getMessage(), response.statusCode());
            }
        }

        public boolean sendBanToApi(String username, String uuid, String banType, long durationSeconds, String reason) {
            try {
                String url = plugin.getConfig().getString("api-create-url");
                String token = plugin.getConfig().getString("api-token");

                if (url == null || url.isEmpty()) return false;

                Map<String, Object> payload = new HashMap<>();
                payload.put("username", username);
                payload.put("uuid", uuid != null ? uuid : "");
                payload.put("ban_type", banType);
                payload.put("duration_seconds", durationSeconds);
                payload.put("reason", reason);
                payload.put("server_name", plugin.getConfig().getString("server-name", "In-Game"));

                String jsonBody = gson.toJson(payload);

                HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("Content-Type", "application/json")
                        .header("User-Agent", "AutoBanSync-PaperPlugin")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody));

                // Token nur mitschicken, wenn einer konfiguriert ist und kein Platzhalter ist
                if (token != null && !token.isEmpty() && !token.equals("DEIN_PERSOENLICHER_TOKEN_HIER")) {
                    reqBuilder.header("Authorization", "Bearer " + token);
                }

                HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
                return response.statusCode() == 200;
            } catch (Exception e) {
                plugin.getLogger().warning("Fehler beim Live-Sync zur API: " + e.getMessage());
                return false;
            }
        }

        public static class ApiException extends Exception {
            private final int statusCode;
            public ApiException(String message, int statusCode) {
                super(message);
                this.statusCode = statusCode;
            }
            public int getStatusCode() { return statusCode; }
        }
    }

    public static class SyncService {
        private final AutoBanSync plugin;
        private final ApiClient apiClient;

        private long lastSuccessfulSync = 0;
        private int lastProcessedCount = 0;
        private String lastStatus = "Noch nicht synchronisiert";
        private boolean isSyncing = false;

        public SyncService(AutoBanSync plugin) {
            this.plugin = plugin;
            this.apiClient = new ApiClient(plugin);
        }

        public ApiClient getApiClient() {
            return apiClient;
        }

        public synchronized void runSync(boolean manual) {
            if (!plugin.getConfig().getBoolean("enabled", true)) return;
            if (!plugin.getConfig().getBoolean("auto-sync-enabled", true)) {
                if (manual) {
                    plugin.getLogger().info("Auto-Sync ist deaktiviert. Manuelle Synchronisierung wird trotzdem ausgeführt.");
                } else {
                    return; // Automatischer Sync deaktiviert
                }
            }
            if (isSyncing) return;
            isSyncing = true;

            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                try {
                    ApiResponse response = apiClient.fetchBans();
                    List<ApiBanEntry> entries = response.bans();

                    int maxEntries = plugin.getConfig().getInt("max-entries", 1000);
                    if (entries.size() > maxEntries) entries = entries.subList(0, maxEntries);

                    int newBansCount = processBans(entries);

                    long now = System.currentTimeMillis();
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        lastSuccessfulSync = now;
                        lastProcessedCount = newBansCount;
                        lastStatus = "Erfolgreich (" + newBansCount + " Aktionen verarbeitet)";
                    });
                } catch (Exception e) {
                    lastStatus = "Fehler: " + e.getMessage();
                } finally {
                    isSyncing = false;
                }
            });
        }

        private int processBans(List<ApiBanEntry> entries) {
            int processedCount = 0;
            String reasonPrefix = plugin.getConfig().getString("ban-reason-prefix", "[AutoBanSync] ");
            List<String> passbyList = plugin.getConfig().getStringList("passby-players");

            BanList banList = Bukkit.getBanList(BanList.Type.NAME);

            Set<String> apiBannedUsernames = new HashSet<>();
            for (ApiBanEntry entry : entries) {
                if (entry != null && entry.isValid()) {
                    String type = entry.ban_type() != null ? entry.ban_type().toLowerCase() : "ban";
                    if (type.equals("ban") || type.equals("tempban")) {
                        apiBannedUsernames.add(entry.username().toLowerCase());
                    }
                }
            }

            try {
                Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                    for (Object obj : banList.getEntries()) {
                        if (obj instanceof org.bukkit.BanEntry banEntry) {
                            if ("AutoBanSync".equals(banEntry.getSource()) || (banEntry.getReason() != null && banEntry.getReason().startsWith(reasonPrefix))) {
                                String name = banEntry.getTarget();
                                if (name != null) {
                                    boolean isPassby = passbyList.stream().anyMatch(p -> p.equalsIgnoreCase(name));
                                    if (!isPassby && !apiBannedUsernames.contains(name.toLowerCase())) {
                                        banList.pardon(name);
                                        plugin.getLogger().info("Spieler " + name + " wurde entbannt, da er nicht mehr in der API ist.");
                                    }
                                }
                            }
                        }
                    }
                    return null;
                }).get();
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Fehler beim automatischen Unbannen", e);
            }

            for (ApiBanEntry entry : entries) {
                if (entry == null || !entry.isValid()) continue;

                String name = entry.username();
                UUID uuid = entry.uuid();
                String banType = entry.ban_type() != null ? entry.ban_type().toLowerCase() : "ban";

                if (passbyList.contains(name) || (uuid != null && passbyList.contains(uuid.toString()))) {
                    continue;
                }

                // Whitelist-Check: Spieler auf der Whitelist dürfen nicht gebannt werden
                if (plugin.isWhitelisted(name, uuid)) {
                    plugin.getLogger().info("Spieler " + name + " ist auf der Whitelist, Ban wird übersprungen.");
                    try {
                        Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                            if (name != null && banList.isBanned(name)) {
                                banList.pardon(name);
                            }
                            return null;
                        }).get(2, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                        // Ban konnte nicht entfernt werden
                    }
                    continue;
                }

                String reason = entry.reason() != null ? entry.reason() : "Kein Grund";
                String fullReason = reasonPrefix + reason;
                String apiEntryId = entry.entry_id() != null ? entry.entry_id() : "API-" + entry.timestamp();

                try {
                    boolean success = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                        if (banType.equals("mute")) {
                            return true;
                        }

                        // Prüfen ob Spieler bereits gebannt ist
                        if (banList.isBanned(name)) {
                            org.bukkit.BanEntry existingEntry = banList.getBanEntry(name);
                            if (existingEntry != null && existingEntry.getReason() != null) {
                                String existingReason = existingEntry.getReason();
                                // Prüfen ob der Grund sich geändert hat (ohne Prefix vergleichen)
                                String existingReasonWithoutPrefix = existingReason.startsWith(reasonPrefix)
                                        ? existingReason.substring(reasonPrefix.length())
                                        : existingReason;

                                boolean reasonChanged = !existingReasonWithoutPrefix.equals(reason);

                                // Bei Tempban: Prüfen ob Ablaufdatum aktualisiert werden muss
                                boolean expiryChanged = false;
                                Date newExpiry = null;
                                if (banType.equals("tempban") && entry.duration_seconds() > 0) {
                                    // WICHTIG: Expiry basierend auf dem ursprünglichen Ban-Timestamp der API berechnen,
                                    // nicht auf Instant.now() - sonst wird der Ban bei jedem Sync verlängert!
                                    newExpiry = Date.from(Instant.ofEpochMilli(entry.timestamp()).plusSeconds(entry.duration_seconds()));
                                    Date existingExpiry = existingEntry.getExpiration();
                                    if (existingExpiry == null || !existingExpiry.equals(newExpiry)) {
                                        expiryChanged = true;
                                    }
                                }

                                if (reasonChanged || expiryChanged) {
                                    // Ban aktualisieren (Grund und/oder Ablaufdatum)
                                    Date finalExpiry = expiryChanged ? newExpiry : existingEntry.getExpiration();
                                    banList.pardon(name);
                                    banList.addBan(name, fullReason, finalExpiry, "AutoBanSync");
                                    if (reasonChanged && expiryChanged) {
                                        plugin.getLogger().info("Ban-Grund und Ablaufdatum für " + name + " aktualisiert: " + reason);
                                    } else if (reasonChanged) {
                                        plugin.getLogger().info("Ban-Grund für " + name + " aktualisiert: " + reason);
                                    } else {
                                        plugin.getLogger().info("Tempban-Ablaufdatum für " + name + " aktualisiert.");
                                    }

                                    // Online-Spieler kicken mit aktualisiertem Grund
                                    Player onlinePlayer = Bukkit.getPlayer(name);
                                    if (onlinePlayer != null && onlinePlayer.isOnline()) {
                                        onlinePlayer.kick(Component.text(plugin.getConfig().getString("kick-message", "Du wurdest gebannt.")));
                                    }
                                }
                            }
                            return false; // Bereits gebannt, nicht als "neu" zählen
                        }

                        Date expiry = null;
                        if (banType.equals("tempban") && entry.duration_seconds() > 0) {
                            // Expiry basierend auf API-Timestamp berechnen, nicht auf jetzt
                            expiry = Date.from(Instant.ofEpochMilli(entry.timestamp()).plusSeconds(entry.duration_seconds()));
                        }

                        banList.addBan(name, fullReason, expiry, "AutoBanSync");

                        // Speichere in lokaler DB mit API entry_id
                        String uuidStr = uuid != null ? uuid.toString() : "";
                        plugin.getLocalBanDatabase().saveBan(apiEntryId, name, uuidStr, banType, fullReason, "AutoBanSync-API",
                                plugin.getConfig().getString("server-name", "In-Game"), expiry);

                        Player onlinePlayer = Bukkit.getPlayer(name);
                        if (onlinePlayer != null && onlinePlayer.isOnline()) {
                            // Kick mit API entry_id
                            String kickMsg = plugin.getReasonConfigManager().formatMessage(
                                    plugin.getReasonConfigManager().getMessage("kick-" + banType),
                                    plugin.getReasonConfigManager().createPlaceholders(name, fullReason,
                                            banType.equals("tempban") ? formatDuration(entry.duration_seconds()) : "",
                                            "AutoBanSync-API", plugin.getConfig().getString("server-name", "In-Game"),
                                            apiEntryId, banType)
                            );
                            onlinePlayer.kick(Component.text(kickMsg));
                        }

                        return true;
                    }).get();

                    if (success) processedCount++;
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "Fehler bei Verarbeitung für Spieler " + name, e);
                }
            }
            return processedCount;
        }

        private String formatDuration(long seconds) {
            if (seconds >= 604800) return (seconds / 604800) + "w";
            if (seconds >= 86400) return (seconds / 86400) + "d";
            if (seconds >= 3600) return (seconds / 3600) + "h";
            if (seconds >= 60) return (seconds / 60) + "m";
            return seconds + "s";
        }

        public long getLastSuccessfulSync() { return lastSuccessfulSync; }
        public int getLastProcessedCount() { return lastProcessedCount; }
        public String getLastStatus() { return lastStatus; }
    }

    public static class AutoBanSyncCommand implements CommandExecutor, TabCompleter {
        private final AutoBanSync plugin;

        public AutoBanSyncCommand(AutoBanSync plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
            String cmdLabel = label.toLowerCase();

            // Standalone commands: /ban, /tempban, /mute, /banreasons, /baninfo, /playerinfo, /playerlogin, /banlog
            if (cmdLabel.equals("ban")) {
                return handleBan(sender, args);
            } else if (cmdLabel.equals("tempban")) {
                return handleTempBan(sender, args);
            } else if (cmdLabel.equals("mute")) {
                return handleMute(sender, args);
            } else if (cmdLabel.equals("banreasons")) {
                return handleBanReasons(sender, args);
            } else if (cmdLabel.equals("baninfo")) {
                return handleBanInfo(sender, args);
            } else if (cmdLabel.equals("playerinfo")) {
                return handlePlayerInfo(sender, args);
            } else if (cmdLabel.equals("playerlogin")) {
                return handlePlayerLogin(sender, args);
            } else if (cmdLabel.equals("banlog")) {
                return handleBanLog(sender, args);
            } else if (cmdLabel.equals("unban")) {
                return handleUnban(sender, args);
            }

            // /autobansync subcommands
            if (!sender.hasPermission("autobansync.admin")) {
                sender.sendMessage(Component.text("§cDazu hast du keine Berechtigung."));
                return true;
            }

            if (args.length == 0) {
                sendHelp(sender);
                return true;
            }

            switch (args[0].toLowerCase()) {
                case "status":
                    long lastSync = plugin.getSyncService().getLastSuccessfulSync();
                    String timeAgo = lastSync == 0 ? "Nie" : Duration.between(Instant.ofEpochMilli(lastSync), Instant.now()).toMinutes() + " Minuten";
                    sender.sendMessage(Component.text("§6--- AutoBanSync Status ---"));
                    sender.sendMessage(Component.text("§7Plugin aktiv: §a" + plugin.getConfig().getBoolean("enabled")));
                    sender.sendMessage(Component.text("§7Letzter Status: §e" + plugin.getSyncService().getLastStatus()));
                    sender.sendMessage(Component.text("§7Letzter Abruf vor: §e" + timeAgo));
                    break;

                case "sync":
                    sender.sendMessage(Component.text("§eManuelle Synchronisierung wird gestartet..."));
                    plugin.getSyncService().runSync(true);
                    break;

                case "reload":
                    String configError = plugin.getConfigFileError();
                    if (configError != null) {
                        sender.sendMessage(Component.text("§cconfig.yml ist ungültig und wurde nicht neu geladen."));
                        sender.sendMessage(Component.text("§7Werte mit Sonderzeichen wie @ müssen in \"\" stehen, z.B. password: \"...\""));
                        sender.sendMessage(Component.text("§7Fehler: §f" + configError));
                        break;
                    }
                    plugin.reloadConfig();
                    plugin.reloadDatabases();
                    plugin.restartSyncTask();
                    sender.sendMessage(Component.text("§aAutoBanSync Konfiguration und Datenbanken neu geladen!"));
                    break;

                case "ban":
                    return handleBan(sender, args.length > 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0]);

                case "tempban":
                    return handleTempBan(sender, args.length > 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0]);

                case "mute":
                    return handleMute(sender, args.length > 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0]);

                case "token":
                    sender.sendMessage(Component.text("§6--- AutoBanSync API Info ---"));
                    sender.sendMessage(Component.text("§7API-URL: §e" + plugin.getConfig().getString("api-url")));
                    break;

                case "baninfo":
                    return handleBanInfo(sender, args.length > 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0]);

                case "unban":
                    return handleUnban(sender, args.length > 1 ? Arrays.copyOfRange(args, 1, args.length) : new String[0]);

                case "help":
                default:
                    sendHelp(sender);
                    break;
            }
            return true;
        }

        private boolean handleBan(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.ban")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 1) {
                sendMessage(sender, "usage-ban");
                return true;
            }

            String targetName = args[0];
            OfflinePlayer target = Bukkit.getOfflinePlayer(targetName);
            String nameToBan = target.getName() != null ? target.getName() : targetName;
            String uuidToBan = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";

            // Whitelist-Check: Spieler auf der Whitelist dürfen nicht gebannt werden
            if (plugin.isWhitelisted(nameToBan, uuidToBan)) {
                sendMessage(sender, "error-player-whitelisted", Map.of("player", nameToBan));
                return true;
            }

            // Parse reason (support @reason syntax) - REASON IS NOW REQUIRED
            String reasonInput = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "";
            if (reasonInput.isEmpty()) {
                sendMessage(sender, "error-invalid-reason");
                return true;
            }

            ReasonResult reasonResult = parseReason(reasonInput, "ban", sender);
            if (!reasonResult.success) {
                return true; // Error message already sent
            }

            String finalReason = reasonResult.reason;
            String reasonKey = reasonResult.reasonKey;

            // Determine duration: use reason's ban duration if defined
            // If no ban duration, fall back to tempban duration from the same reason
            String durationStr = reasonResult.duration;
            if (durationStr.isEmpty()) {
                // Try to get tempban duration as fallback
                Reason reason = plugin.getReasonConfigManager().getReason(reasonKey);
                if (reason != null) {
                    durationStr = reason.getDurationFor("tempban");
                }
            }

            long durationSeconds = 0;
            Date expiry = null;
            String duration = ""; // Formatted duration string for messages

            // Parse duration if provided in reason config (ban or tempban fallback)
            if (!durationStr.isEmpty()) {
                durationSeconds = parseDuration(durationStr);
                if (durationSeconds > 0) {
                    expiry = Date.from(Instant.now().plusSeconds(durationSeconds));
                    duration = formatDuration(durationSeconds);
                }
            }
            // If no duration from reason config (neither ban nor tempban), it's a permanent ban (expiry stays null)

            // Generate local Ban-ID
            String banId = plugin.getLocalBanDatabase().generateBanId();

            // Execute ban (tempban if duration > 0, otherwise permanent)
            BanList banList = Bukkit.getBanList(BanList.Type.NAME);
            banList.addBan(nameToBan, finalReason, expiry, sender.getName());

            // Save to local database
            String banType = expiry != null ? "tempban" : "ban";
            plugin.getLocalBanDatabase().saveBan(banId, nameToBan, uuidToBan, banType, finalReason, sender.getName(),
                    plugin.getConfig().getString("server-name", "In-Game"), expiry);

            if (target.isOnline() && target.getPlayer() != null) {
                String kickMsgKey = expiry != null ? "kick-tempban" : "kick-ban";
                String kickMsg = plugin.getReasonConfigManager().formatMessage(
                        plugin.getReasonConfigManager().getMessage(kickMsgKey),
                        createPlaceholders(nameToBan, finalReason, duration, sender.getName(), plugin.getConfig().getString("server-name", "In-Game"), banId, banType)
                );
                target.getPlayer().kick(Component.text(kickMsg));
            }

            // Broadcast
            String broadcastKey = expiry != null ? "broadcast-tempban" : "broadcast-ban";
            broadcastAction(broadcastKey, nameToBan, finalReason, duration, sender.getName(), banId, banType);

            // Actionbar + Sound nur für den Sender (der den Befehl ausgeführt hat)
            String actionbarMsg = expiry != null
                    ? "&aSpieler &e{player} &awurde für &e{duration} &agebannt"
                    : "&aSpieler &e{player} &awurde permanent gebannt";
            Map<String, String> actionbarPlaceholders = expiry != null
                    ? Map.of("player", nameToBan, "duration", duration)
                    : Map.of("player", nameToBan);
            String formattedActionbar = plugin.getReasonConfigManager().formatMessage(actionbarMsg, actionbarPlaceholders);
            if (sender instanceof Player senderPlayer) {
                senderPlayer.sendActionBar(Component.text(formattedActionbar));
                senderPlayer.playSound(senderPlayer.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, 1.0f);
            }

            // Send to API - use final copies for lambda
            final long finalDurationSeconds = durationSeconds;
            final String finalBanType = banType;
            final String finalBanId = banId;
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                boolean apiSuccess = plugin.getSyncService().getApiClient().sendBanToApi(nameToBan, uuidToBan, finalBanType, finalDurationSeconds, finalReason);
                if (apiSuccess) {
                    // API-Sync erfolgreich, lokalen Eintrag aktualisieren
                    plugin.getLocalBanDatabase().markApiSynced(finalBanId, "synced");
                }
            });

            // Success message to sender
            String successKey = expiry != null ? "tempban-success" : "ban-success";
            sendMessage(sender, successKey, createPlaceholders(nameToBan, finalReason, duration, sender.getName(), plugin.getConfig().getString("server-name", "In-Game"), banId, banType));
            return true;
        }

        private boolean handleTempBan(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.ban")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 2) {
                sendMessage(sender, "usage-tempban");
                sendMessage(sender, "info-duration-format");
                return true;
            }

            String tbTarget = args[0];
            OfflinePlayer target = Bukkit.getOfflinePlayer(tbTarget);
            String nameToTb = target.getName() != null ? target.getName() : tbTarget;
            String uuidToTb = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";

            // Whitelist-Check: Spieler auf der Whitelist dürfen nicht gebannt werden
            if (plugin.isWhitelisted(nameToTb, uuidToTb)) {
                sendMessage(sender, "error-player-whitelisted", Map.of("player", nameToTb));
                return true;
            }

            // Parse duration
            long durationSeconds = parseDuration(args[1]);
            if (durationSeconds <= 0) {
                sendMessage(sender, "error-invalid-duration");
                return true;
            }
            String durationFormatted = formatDuration(durationSeconds);
            Date expiry = Date.from(Instant.now().plusSeconds(durationSeconds));

            // Parse reason (support @reason syntax)
            String reasonInput = args.length > 2 ? String.join(" ", Arrays.copyOfRange(args, 2, args.length)) : "";
            ReasonResult reasonResult = parseReason(reasonInput, "tempban", sender);
            if (!reasonResult.success) {
                return true; // Error message already sent
            }

            String finalReason = reasonResult.reason;
            String reasonKey = reasonResult.reasonKey;

            // Generate local Ban-ID
            String banId = plugin.getLocalBanDatabase().generateBanId();

            // Execute tempban
            BanList tempBanList = Bukkit.getBanList(BanList.Type.NAME);
            tempBanList.addBan(nameToTb, finalReason, expiry, sender.getName());

            // Save to local database
            plugin.getLocalBanDatabase().saveBan(banId, nameToTb, uuidToTb, "tempban", finalReason, sender.getName(),
                    plugin.getConfig().getString("server-name", "In-Game"), expiry);

            if (target.isOnline() && target.getPlayer() != null) {
                String kickMsg = plugin.getReasonConfigManager().formatMessage(
                        plugin.getReasonConfigManager().getMessage("kick-tempban"),
                        createPlaceholders(nameToTb, finalReason, durationFormatted, sender.getName(), plugin.getConfig().getString("server-name", "In-Game"), banId, "tempban")
                );
                target.getPlayer().kick(Component.text(kickMsg));
            }

            // Broadcast
            broadcastAction("broadcast-tempban", nameToTb, finalReason, durationFormatted, sender.getName(), banId, "tempban");

            // Actionbar + Sound nur für den Sender (der den Befehl ausgeführt hat)
            String actionbarMsg = plugin.getReasonConfigManager().formatMessage(
                    "&aSpieler &e{player} &awurde für &e{duration} &agebannt",
                    Map.of("player", nameToTb, "duration", durationFormatted)
            );
            if (sender instanceof Player senderPlayer) {
                senderPlayer.sendActionBar(Component.text(actionbarMsg));
                senderPlayer.playSound(senderPlayer.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, 1.0f);
            }

            // Send to API
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                boolean apiSuccess = plugin.getSyncService().getApiClient().sendBanToApi(nameToTb, uuidToTb, "tempban", durationSeconds, finalReason);
                if (apiSuccess) {
                    plugin.getLocalBanDatabase().markApiSynced(banId, "synced");
                }
            });

            // Success message to sender
            sendMessage(sender, "tempban-success", createPlaceholders(nameToTb, finalReason, durationFormatted, sender.getName(), plugin.getConfig().getString("server-name", "In-Game"), banId, "tempban"));
            return true;
        }

        private String formatDuration(long seconds) {
            if (seconds >= 604800) return (seconds / 604800) + "w";
            if (seconds >= 86400) return (seconds / 86400) + "d";
            if (seconds >= 3600) return (seconds / 3600) + "h";
            if (seconds >= 60) return (seconds / 60) + "m";
            return seconds + "s";
        }

        private boolean handleMute(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.mute")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 1) {
                sendMessage(sender, "usage-mute");
                return true;
            }

            String muteTarget = args[0];
            OfflinePlayer target = Bukkit.getOfflinePlayer(muteTarget);
            String nameToMute = target.getName() != null ? target.getName() : muteTarget;
            String uuidToMute = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";

            // Whitelist-Check: Spieler auf der Whitelist dürfen nicht gebannt/gemutet werden
            if (plugin.isWhitelisted(nameToMute, uuidToMute)) {
                sendMessage(sender, "error-player-whitelisted", Map.of("player", nameToMute));
                return true;
            }

            // Parse reason (support @reason syntax)
            String reasonInput = args.length > 1 ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : "";
            ReasonResult reasonResult = parseReason(reasonInput, "mute", sender);
            if (!reasonResult.success) {
                return true; // Error message already sent
            }

            String finalReason = reasonResult.reason;
            String reasonKey = reasonResult.reasonKey;
            String duration = "Permanent";

            // Generate local Ban-ID for mute
            String banId = plugin.getLocalBanDatabase().generateBanId();

            // Save to local database (mute only in API, no local mute system)
            plugin.getLocalBanDatabase().saveBan(banId, nameToMute, uuidToMute, "mute", finalReason, sender.getName(),
                    plugin.getConfig().getString("server-name", "In-Game"), null);

            // Execute mute (send to API only, no local mute system)
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                boolean apiSuccess = plugin.getSyncService().getApiClient().sendBanToApi(nameToMute, uuidToMute, "mute", 0, finalReason);
                if (apiSuccess) {
                    plugin.getLocalBanDatabase().markApiSynced(banId, "synced");
                }
            });

            // Broadcast
            broadcastAction("broadcast-mute", nameToMute, finalReason, duration, sender.getName(), banId, "mute");

            // Actionbar + Sound nur für den Sender (der den Befehl ausgeführt hat)
            String actionbarMsg = plugin.getReasonConfigManager().formatMessage(
                    "&aSpieler &e{player} &awurde gemutet",
                    Map.of("player", nameToMute)
            );
            if (sender instanceof Player senderPlayer) {
                senderPlayer.sendActionBar(Component.text(actionbarMsg));
                senderPlayer.playSound(senderPlayer.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_PLING, 1.0f, 1.0f);
            }

            // Success message to sender
            sendMessage(sender, "mute-success", createPlaceholders(nameToMute, finalReason, duration, sender.getName(), plugin.getConfig().getString("server-name", "In-Game"), banId, "mute"));
            return true;
        }

        /**
         * Parses a reason input, supporting @reason syntax for predefined reasons
         */
        private ReasonResult parseReason(String input, String actionType, CommandSender sender) {
            ReasonConfigManager reasonManager = plugin.getReasonConfigManager();

            if (input != null && input.startsWith("@")) {
                // Predefined reason syntax: @ReasonName
                String reasonKey = input.substring(1).trim();
                Reason reason = reasonManager.getReason(reasonKey);

                if (reason == null) {
                    sendMessage(sender, "error-reason-not-found", Map.of("reason", reasonKey));
                    return new ReasonResult(false, "", "", "");
                }

                if (!reason.isEnabledFor(actionType)) {
                    sendMessage(sender, "error-reason-disabled", Map.of("type", actionType));
                    return new ReasonResult(false, "", "", "");
                }

                String configuredReason = reason.getReasonFor(actionType);
                if (configuredReason == null || configuredReason.isEmpty()) {
                    sendMessage(sender, "error-invalid-reason");
                    return new ReasonResult(false, "", "", "");
                }

                // Get duration for this action type from the reason config
                String duration = reason.getDurationFor(actionType);
                return new ReasonResult(true, configuredReason, reasonKey, duration);
            } else {
                // Manual reason - use as-is (or default)
                String finalReason = input.isEmpty() ? "Kein Grund angegeben" : input;
                return new ReasonResult(true, finalReason, "custom", "");
            }
        }

        /**
         * Handles the /banreasons command
         */
        private boolean handleBanReasons(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.admin")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }

            if (args.length == 0) {
                sendMessage(sender, "usage-banreasons");
                return true;
            }

            String subCommand = args[0].toLowerCase();

            switch (subCommand) {
                case "list":
                    String type = args.length > 1 ? args[1].toLowerCase() : "ban";
                    if (!List.of("ban", "tempban", "mute").contains(type)) {
                        sendMessage(sender, "usage-banreasons");
                        return true;
                    }

                    List<Reason> reasons = plugin.getReasonConfigManager().getReasonsForAction(type);
                    Map<String, String> placeholders = Map.of("type", type);
                    sendMessage(sender, "banreasons-list-header", placeholders);

                    if (reasons.isEmpty()) {
                        sendMessage(sender, "banreasons-list-empty", placeholders);
                    } else {
                        for (Reason reason : reasons) {
                            Map<String, String> entryPlaceholders = Map.of(
                                    "name", reason.getKey(),
                                    "display", reason.getDisplayName()
                            );
                            sendMessage(sender, "banreasons-list-entry", entryPlaceholders);
                        }
                    }
                    break;

                case "reload":
                    try {
                        String configError = plugin.getConfigFileError();
                        if (configError != null) {
                            throw new IllegalStateException("config.yml ist ungültig (Sonderzeichen wie @ in \"\" setzen): " + configError);
                        }
                        plugin.getReasonConfigManager().reload();
                        plugin.reloadConfig();
                        plugin.reloadDatabases();
                        plugin.restartSyncTask();
                        sendMessage(sender, "banreasons-reload-success");
                    } catch (Exception e) {
                        sendMessage(sender, "banreasons-reload-error", Map.of("error", e.getMessage()));
                        plugin.getLogger().log(Level.SEVERE, "Fehler beim Neuladen der Reason-Configs", e);
                    }
                    break;

                default:
                    sendMessage(sender, "usage-banreasons");
                    break;
            }
            return true;
        }

        /**
         * Helper to send a formatted message to a sender
         */
        private void sendMessage(CommandSender sender, String key) {
            sendMessage(sender, key, Map.of());
        }

        private void sendMessage(CommandSender sender, String key, Map<String, String> placeholders) {
            // Ensure prefix is always included in placeholders
            Map<String, String> finalPlaceholders = new HashMap<>(placeholders);
            if (!finalPlaceholders.containsKey("prefix")) {
                finalPlaceholders.put("prefix", plugin.getReasonConfigManager().getMessage("prefix"));
            }
            plugin.getReasonConfigManager().sendMessage(sender, key, finalPlaceholders);
        }

        /**
         * Broadcasts an action message to all online players
         */
        private void broadcastAction(String messageKey, String player, String reason, String duration,
                                     String staff, String reasonKey, String type) {
            Map<String, String> placeholders = createPlaceholders(player, reason, duration, staff,
                    plugin.getConfig().getString("server-name", "In-Game"), reasonKey, type);
            plugin.getReasonConfigManager().broadcastMessage(messageKey, placeholders);
        }

        /**
         * Creates placeholders for message formatting
         */
        private Map<String, String> createPlaceholders(String player, String reason, String duration,
                                                        String staff, String server, String id, String type) {
            return plugin.getReasonConfigManager().createPlaceholders(player, reason, duration, staff, server, id, type);
        }

        /**
         * Result of reason parsing
         */
        private static class ReasonResult {
            final boolean success;
            final String reason;
            final String reasonKey;
            final String duration;

            ReasonResult(boolean success, String reason, String reasonKey, String duration) {
                this.success = success;
                this.reason = reason;
                this.reasonKey = reasonKey;
                this.duration = duration;
            }
        }

        private void sendHelp(CommandSender sender) {
            sender.sendMessage(Component.text("§6--- AutoBanSync Befehle ---"));
            sender.sendMessage(Component.text("§e/autobansync status §7- Status anzeigen"));
            sender.sendMessage(Component.text("§e/autobansync sync §7- Manuell synchronisieren"));
            sender.sendMessage(Component.text("§e/autobansync reload §7- Config neu laden"));
            sender.sendMessage(Component.text("§e/autobansync ban <Spieler> [Grund] §7- Permanent bannen & syncen"));
            sender.sendMessage(Component.text("§e/autobansync tempban <Spieler> <Min> [Grund] §7- Temporär bannen & syncen"));
            sender.sendMessage(Component.text("§e/autobansync mute <Spieler> [Grund] §7- Mute an die API senden"));
            sender.sendMessage(Component.text("§e/autobansync token §7- API-Informationen anzeigen"));
            sender.sendMessage(Component.text("§6--- Standalone Befehle ---"));
            sender.sendMessage(Component.text("§e/ban <Spieler> [Grund] §7- Permanent bannen & syncen"));
            sender.sendMessage(Component.text("§e/tempban <Spieler> <Min> [Grund] §7- Temporär bannen & syncen"));
            sender.sendMessage(Component.text("§e/mute <Spieler> [Grund] §7- Mute an die API senden"));
            sender.sendMessage(Component.text("§e/baninfo <Spieler|Ban-ID> §7- Ban-Informationen anzeigen"));
        }

        @Override
        public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
            List<String> completions = new ArrayList<>();
            String cmdLabel = alias.toLowerCase();

            // Standalone commands tab completion: /ban, /tempban, /mute, /banreasons
            if (cmdLabel.equals("ban") || cmdLabel.equals("tempban") || cmdLabel.equals("mute")) {
                if (args.length == 1) {
                    // Player name completion (online + offline who have played before)
                    String prefix = args[0].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    // Add offline players who have played before
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                } else if (args.length == 2 && cmdLabel.equals("tempban")) {
                    // Duration format suggestions for tempban
                    String prefix = args[1].toLowerCase();
                    List.of("5m", "10m", "30m", "1h", "2h", "6h", "12h", "1d", "2d", "3d", "7d", "14d", "30d", "1w").forEach(duration -> {
                        if (duration.startsWith(prefix)) completions.add(duration);
                    });
                } else if (args.length >= 2) {
                    // Reason completion - ONLY show @-prefixed predefined reasons from config
                    String lastArg = args[args.length - 1];
                    String actionType = cmdLabel.equals("ban") ? "ban" : (cmdLabel.equals("tempban") ? "tempban" : "mute");
                    String prefix = lastArg.toLowerCase();
                    
                    // Only show @-prefixed predefined reasons that have a valid reason text configured for this action type
                    List<Reason> reasons = plugin.getReasonConfigManager().getReasonsForAction(actionType);
                    for (Reason reason : reasons) {
                        String reasonText = reason.getReasonFor(actionType);
                        // Skip reasons that don't have a configured reason text for this action
                        if (reasonText == null || reasonText.isEmpty()) {
                            continue;
                        }
                        String key = reason.getKey();
                        String display = reason.getDisplayName();
                        if (key.toLowerCase().startsWith(prefix) ||
                            display.toLowerCase().startsWith(prefix) ||
                            ("@" + key).toLowerCase().startsWith(prefix)) {
                            completions.add("@" + key);
                        }
                    }
                }
                return completions;
            }

            // /banreasons tab completion
            if (cmdLabel.equals("banreasons")) {
                if (args.length == 1) {
                    List.of("list", "reload").forEach(sub -> {
                        if (sub.startsWith(args[0].toLowerCase())) completions.add(sub);
                    });
                } else if (args.length == 2 && args[0].equalsIgnoreCase("list")) {
                    List.of("ban", "tempban", "mute").forEach(type -> {
                        if (type.startsWith(args[1].toLowerCase())) completions.add(type);
                    });
                }
                return completions;
            }

            // /baninfo tab completion
            if (cmdLabel.equals("baninfo")) {
                if (args.length == 1) {
                    // Player name completion (online + offline who have played before)
                    String prefix = args[0].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                }
                return completions;
            }

            // /playerinfo tab completion
            if (cmdLabel.equals("playerinfo")) {
                if (args.length == 1) {
                    // Player name completion (online + offline who have played before)
                    String prefix = args[0].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                }
                return completions;
            }

            // /playerlogin tab completion
            if (cmdLabel.equals("playerlogin")) {
                if (args.length == 1) {
                    // Player name completion (online + offline who have played before)
                    String prefix = args[0].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                } else if (args.length == 2) {
                    // Limit suggestions
                    List.of("5", "10", "20", "50", "100").forEach(limit -> {
                        if (limit.startsWith(args[1])) completions.add(limit);
                    });
                }
                return completions;
            }

            // /banlog tab completion
            if (cmdLabel.equals("banlog")) {
                if (args.length == 1) {
                    List.of("clear").forEach(sub -> {
                        if (sub.startsWith(args[0].toLowerCase())) completions.add(sub);
                    });
                } else if (args.length == 2 && args[0].equalsIgnoreCase("clear")) {
                    List.of("confirm").forEach(sub -> {
                        if (sub.startsWith(args[1].toLowerCase())) completions.add(sub);
                    });
                }
                return completions;
            }

            // /autobansync subcommands
            if (sender.hasPermission("autobansync.admin")) {
                if (args.length == 1) {
                    List.of("status", "sync", "reload", "ban", "tempban", "mute", "token", "baninfo", "help").forEach(sub -> {
                        if (sub.startsWith(args[0].toLowerCase())) completions.add(sub);
                    });
                } else if (args.length == 2 && (args[0].equalsIgnoreCase("ban") || args[0].equalsIgnoreCase("tempban") || args[0].equalsIgnoreCase("mute"))) {
                    // Player name completion (online + offline who have played before)
                    String prefix = args[1].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                } else if (args.length == 3 && args[0].equalsIgnoreCase("tempban")) {
                    // Duration format suggestions for tempban
                    String prefix = args[2].toLowerCase();
                    List.of("5m", "10m", "30m", "1h", "2h", "6h", "12h", "1d", "2d", "3d", "7d", "14d", "30d", "1w").forEach(duration -> {
                        if (duration.startsWith(prefix)) completions.add(duration);
                    });
                } else if (args.length == 2 && args[0].equalsIgnoreCase("baninfo")) {
                    // Player name completion for baninfo
                    String prefix = args[1].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                } else if (args.length >= 3 && (args[0].equalsIgnoreCase("ban") || args[0].equalsIgnoreCase("tempban") || args[0].equalsIgnoreCase("mute"))) {
                    // Reason completion for /autobansync ban/tempban/mute subcommands - ONLY show @-prefixed reasons
                    String lastArg = args[args.length - 1];
                    String actionType = args[0].toLowerCase();
                    String prefix = lastArg.toLowerCase();
                    
                    // Only show @-prefixed predefined reasons that have a valid reason text configured for this action type
                    List<Reason> reasons = plugin.getReasonConfigManager().getReasonsForAction(actionType);
                    for (Reason reason : reasons) {
                        String reasonText = reason.getReasonFor(actionType);
                        // Skip reasons that don't have a configured reason text for this action
                        if (reasonText == null || reasonText.isEmpty()) {
                            continue;
                        }
                        String key = reason.getKey();
                        String display = reason.getDisplayName();
                        if (key.toLowerCase().startsWith(prefix) ||
                            display.toLowerCase().startsWith(prefix) ||
                            ("@" + key).toLowerCase().startsWith(prefix)) {
                            completions.add("@" + key);
                        }
                    }
                }
            }

            // /unban tab completion
            if (cmdLabel.equals("unban")) {
                if (args.length == 1) {
                    // Player name completion (online + offline who have played before)
                    String prefix = args[0].toLowerCase();
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (p.getName().toLowerCase().startsWith(prefix)) {
                            completions.add(p.getName());
                        }
                    }
                    for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                        if (op.hasPlayedBefore() && op.getName() != null && op.getName().toLowerCase().startsWith(prefix)) {
                            if (!completions.contains(op.getName())) {
                                completions.add(op.getName());
                            }
                        }
                    }
                }
                return completions;
            }

            return completions;
        }

        private long parseDuration(String input) {
            if (input == null || input.isEmpty()) return -1;
            input = input.toLowerCase().trim();
            try {
                char unit = input.charAt(input.length() - 1);
                long value = Long.parseLong(input.substring(0, input.length() - 1));
                return switch (unit) {
                    case 's' -> value;
                    case 'm' -> value * 60L;
                    case 'h' -> value * 3600L;
                    case 'd' -> value * 86400L;
                    case 'w' -> value * 604800L;
                    default -> -1;
                };
            } catch (Exception e) {
                return -1;
            }
        }

        /**
         * Handles the /baninfo command to show ban information
         */
        private boolean handleBanInfo(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.ban")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 1) {
                sendMessage(sender, "usage-baninfo");
                return true;
            }

            String query = args[0];
            LocalBanDatabase.LocalBanEntry banEntry = null;

            // Prüfen ob es eine Ban-ID ist (Format: ABS-YYYYMMDD-NNNN)
            if (query.matches("ABS-\\d{8}-\\d{4}")) {
                java.util.Optional<LocalBanDatabase.LocalBanEntry> entry = plugin.getLocalBanDatabase().getBanById(query);
                if (entry.isPresent()) {
                    banEntry = entry.get();
                }
            } else {
                // Als Spielername/UUID behandeln
                OfflinePlayer target = Bukkit.getOfflinePlayer(query);
                String name = target.getName() != null ? target.getName() : query;
                String uuid = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";

                java.util.Optional<LocalBanDatabase.LocalBanEntry> entry = plugin.getLocalBanDatabase().getLatestBanForPlayer(name, uuid);
                if (entry.isPresent()) {
                    banEntry = entry.get();
                }
            }

            if (banEntry == null) {
                sendMessage(sender, "baninfo-not-found", Map.of("player", query));
                return true;
            }

            // Ban-Info anzeigen
            String duration = banEntry.isPermanent() ? "Permanent" : formatDuration(
                    (banEntry.expiresAt().getTime() - banEntry.createdAt().getTime()) / 1000
            );
            String apiSynced = banEntry.apiSynced() ? "§aJa" : "§cNein";

            sendMessage(sender, "baninfo-header", Map.of("player", banEntry.playerName()));
            sendMessage(sender, "baninfo-entry", Map.of(
                    "id", banEntry.banId(),
                    "type", banEntry.banType(),
                    "reason", banEntry.reason(),
                    "staff", banEntry.staffName(),
                    "date", banEntry.createdAt().toLocalDateTime().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss")),
                    "server", banEntry.serverName(),
                    "duration", duration,
                    "api_synced", apiSynced
            ));
            return true;
        }

        /**
         * Handles the /playerinfo command to show comprehensive player information
         */
        private boolean handlePlayerInfo(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.ban")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 1) {
                sendMessage(sender, "usage-playerinfo");
                return true;
            }

            String query = args[0];
            PlayerDatabase.PlayerProfile profile = null;
            String uuid = null;
            String name = null;

            // Prüfen ob es eine UUID ist
            if (query.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
                uuid = query;
                java.util.Optional<PlayerDatabase.PlayerProfile> entry = plugin.getPlayerDatabase().getPlayerProfile(uuid);
                if (entry.isPresent()) {
                    profile = entry.get();
                }
            } else {
                // Als Spielername behandeln
                OfflinePlayer target = Bukkit.getOfflinePlayer(query);
                name = target.getName() != null ? target.getName() : query;
                uuid = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";

                if (!uuid.isEmpty()) {
                    java.util.Optional<PlayerDatabase.PlayerProfile> entry = plugin.getPlayerDatabase().getPlayerProfile(uuid);
                    if (entry.isPresent()) {
                        profile = entry.get();
                    }
                }
            }

            if (profile == null) {
                sendMessage(sender, "playerinfo-not-found", Map.of("player", query));
                return true;
            }

            // Spielzeit formatieren
            long totalPlaytime = profile.getTotalPlaytimeWithCurrent();
            String playtimeFormatted = profile.formatPlaytime(totalPlaytime);

            // Alt-Accounts finden
            List<PlayerDatabase.AltAccountInfo> altAccounts = plugin.getPlayerDatabase().findAltAccounts(profile.uuid());

            // Ausgabe
            sender.sendMessage(Component.text("§6--- Spieler-Informationen ---"));
            sender.sendMessage(Component.text("§7Name: §f" + profile.currentName()));
            sender.sendMessage(Component.text("§7Spielzeit: §f" + playtimeFormatted));

            if (altAccounts.isEmpty()) {
                sender.sendMessage(Component.text("§7Alt-Accounts: §fKeine gefunden"));
            } else {
                sender.sendMessage(Component.text("§7Alt-Accounts (§e" + altAccounts.size() + "§7):"));
                for (PlayerDatabase.AltAccountInfo alt : altAccounts) {
                    // Prüfen ob der Alt-Account gebannt ist
                    boolean isAltBanned = plugin.getLocalBanDatabase().isPlayerBanned(alt.name(), alt.uuid());
                    String color = isAltBanned ? "§c" : "§f";
                    String bannedTag = isAltBanned ? " §c[GEBANNT]" : "";
                    String sharedIpsStr = String.join(", ", alt.sharedIps());
                    sender.sendMessage(Component.text("  §8- " + color + alt.name() + " §7(" + alt.uuid() + ")" + bannedTag + " §7| Gemeinsame IPs: §f" + sharedIpsStr));
                }
            }

            return true;
        }

        /**
         * Handles the /playerlogin command to show login/logout history
         */
        private boolean handlePlayerLogin(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.ban")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 1) {
                sendMessage(sender, "usage-playerlogin");
                return true;
            }

            String query = args[0];
            int limit = 20; // Standard-Limit
            if (args.length > 1) {
                try {
                    limit = Integer.parseInt(args[1]);
                    if (limit < 1) limit = 1;
                    if (limit > 100) limit = 100;
                } catch (NumberFormatException e) {
                    sendMessage(sender, "error-invalid-number", Map.of("input", args[1]));
                    return true;
                }
            }

            String uuid = null;
            String name = null;

            // Prüfen ob es eine UUID ist
            if (query.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
                uuid = query;
            } else {
                // Als Spielername behandeln
                OfflinePlayer target = Bukkit.getOfflinePlayer(query);
                name = target.getName() != null ? target.getName() : query;
                uuid = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";
            }

            if (uuid == null || uuid.isEmpty()) {
                sendMessage(sender, "playerinfo-not-found", Map.of("player", query));
                return true;
            }

            // Profil prüfen ob Spieler existiert
            java.util.Optional<PlayerDatabase.PlayerProfile> profileOpt = plugin.getPlayerDatabase().getPlayerProfile(uuid);
            if (profileOpt.isEmpty()) {
                sendMessage(sender, "playerinfo-not-found", Map.of("player", query));
                return true;
            }

            PlayerDatabase.PlayerProfile profile = profileOpt.get();
            List<PlayerDatabase.PlayerSession> sessions = plugin.getPlayerDatabase().getPlayerSessions(uuid, limit);

            if (sessions.isEmpty()) {
                sender.sendMessage(Component.text("§6--- Login-Historie für §e" + profile.currentName() + " §6---"));
                sender.sendMessage(Component.text("§7Keine Login-Daten gefunden."));
                return true;
            }

            sender.sendMessage(Component.text("§6--- Login-Historie für §e" + profile.currentName() + " §6(Letzte " + sessions.size() + ") ---"));
            
            DateTimeFormatter timeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");
            
            for (PlayerDatabase.PlayerSession session : sessions) {
                String loginStr = session.loginTime() != null
                        ? session.loginTime().toLocalDateTime().format(timeFormatter)
                        : "Unbekannt";
                
                String logoutStr = session.logoutTime() != null
                        ? session.logoutTime().toLocalDateTime().format(timeFormatter)
                        : "§aAktiv";
                
                String durationStr = session.getFormattedDuration();
                String ipStr = session.ipAddress() != null ? session.ipAddress() : "Unbekannt";
                String serverStr = session.serverName() != null ? session.serverName() : "Unbekannt";
                
                String statusColor = session.isActive() ? "§a" : "§7";
                String line = String.format("§7#%d §8| §f%s §8→ §f%s §8| §e%s §8| §7IP: §f%s §8| §7Server: §f%s",
                        session.id(), loginStr, logoutStr, durationStr, ipStr, serverStr);
                
                sender.sendMessage(Component.text(statusColor + line));
            }

            return true;
        }

        /**
         * Handles the /banlog command to clear the ban log
         */
        private boolean handleBanLog(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.admin")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }

            if (args.length == 0) {
                showBanLog(sender, 1);
                return true;
            }

            String subCommand = args[0].toLowerCase();

            if (!subCommand.equals("clear")) {
                int page;
                try {
                    page = Integer.parseInt(subCommand);
                } catch (NumberFormatException e) {
                    sendMessage(sender, "usage-banlog");
                    return true;
                }
                showBanLog(sender, Math.max(1, page));
                return true;
            }

            if (subCommand.equals("clear")) {
                // Bestätigung erforderlich
                if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
                    sendMessage(sender, "banlog-clear-confirm");
                    return true;
                }

                boolean success = plugin.getLocalBanDatabase().clearBanLog();
                if (success) {
                    sendMessage(sender, "banlog-cleared");
                } else {
                    sendMessage(sender, "banlog-clear-error");
                }
                return true;
            }

            sendMessage(sender, "usage-banlog");
            return true;
        }

        /**
         * Zeigt eine Seite des Banlogs an (neueste Eintraege zuerst)
         */
        private void showBanLog(CommandSender sender, int page) {
            final int pageSize = 10;
            int total = plugin.getLocalBanDatabase().getBanLogCount();
            if (total < 0) {
                sendMessage(sender, "banlog-error");
                return;
            }
            if (total == 0) {
                sendMessage(sender, "banlog-empty");
                return;
            }

            int maxPage = (total + pageSize - 1) / pageSize;
            if (page > maxPage) {
                page = maxPage;
            }

            List<LocalBanDatabase.LocalBanEntry> entries = plugin.getLocalBanDatabase()
                    .getBanLogEntries(pageSize, (page - 1) * pageSize);

            DateTimeFormatter dateFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
            sendMessage(sender, "banlog-header", Map.of(
                    "page", String.valueOf(page),
                    "pages", String.valueOf(maxPage),
                    "total", String.valueOf(total)
            ));
            for (LocalBanDatabase.LocalBanEntry entry : entries) {
                sendMessage(sender, "banlog-entry", Map.of(
                        "id", entry.banId(),
                        "player", entry.playerName() == null ? "-" : entry.playerName(),
                        "type", entry.banType() == null ? "-" : entry.banType(),
                        "reason", entry.reason() == null ? "-" : entry.reason(),
                        "staff", entry.staffName() == null ? "-" : entry.staffName(),
                        "date", entry.createdAt() == null ? "-" : entry.createdAt().toLocalDateTime().format(dateFormatter)
                ));
            }
            if (page < maxPage) {
                sendMessage(sender, "banlog-page-hint", Map.of("page", String.valueOf(page + 1)));
            }
        }

        /**
         * Handles the /unban command to unban a player
         */
        private boolean handleUnban(CommandSender sender, String[] args) {
            if (!sender.hasPermission("autobansync.ban")) {
                sendMessage(sender, "error-no-permission");
                return true;
            }
            if (args.length < 1) {
                sendMessage(sender, "usage-unban");
                return true;
            }

            String query = args[0];
            String playerName = null;
            String playerUuid = null;
            String banId = null;

            // Prüfen ob es eine Ban-ID ist (Format: ABS-YYYYMMDD-NNNN)
            if (query.matches("ABS-\\d{8}-\\d{4}")) {
                banId = query;
                java.util.Optional<LocalBanDatabase.LocalBanEntry> entry = plugin.getLocalBanDatabase().getBanById(banId);
                if (entry.isPresent()) {
                    playerName = entry.get().playerName();
                    playerUuid = entry.get().playerUuid();
                }
            } else {
                // Als Spielername/UUID behandeln
                OfflinePlayer target = Bukkit.getOfflinePlayer(query);
                playerName = target.getName() != null ? target.getName() : query;
                playerUuid = target.hasPlayedBefore() ? target.getUniqueId().toString() : "";
            }

            if (playerName == null || playerName.isEmpty()) {
                sendMessage(sender, "unban-not-found", Map.of("player", query));
                return true;
            }

            // Entbannen in Bukkit BanList
            BanList banList = Bukkit.getBanList(BanList.Type.NAME);
            boolean wasBanned = banList.isBanned(playerName);
            if (wasBanned) {
                banList.pardon(playerName);
            }

            // Aus lokaler Datenbank löschen
            boolean deletedFromDb = false;
            if (banId != null) {
                deletedFromDb = plugin.getLocalBanDatabase().deleteBan(banId);
            } else {
                deletedFromDb = plugin.getLocalBanDatabase().deleteAllBansForPlayer(playerName, playerUuid);
            }

            // Nachricht an Sender
            if (wasBanned || deletedFromDb) {
                sendMessage(sender, "unban-success", Map.of(
                        "player", playerName,
                        "staff", sender.getName()
                ));
            } else {
                sendMessage(sender, "unban-not-banned", Map.of("player", playerName));
            }

            // Broadcast
            if (wasBanned || deletedFromDb) {
                broadcastAction("broadcast-unban", playerName, "", "", sender.getName(), banId != null ? banId : "manual", "unban");
            }

            return true;
        }
    }
}