import Foundation
import SQLite3

/// Native SQLite access for the iOS GPS service.
///
/// Opens the same `Documents/turnback.db` file as the Flutter `DbService` and must keep the
/// schema identical to `DbService._createDB` (lib/services/db_service.dart) and the Android
/// `DatabaseHelper.kt`. All calls run on the main thread (CoreLocation delivers there).
class DatabaseHelper {
    static let shared = DatabaseHelper()

    /// Schema version shared with sqflite (`openDatabase(version: 1)`) and SQLiteOpenHelper.
    private static let schemaVersion: Int32 = 1

    private var db: OpaquePointer?

    private init() {
        openDatabase()
    }

    // MARK: - Setup

    private func openDatabase() {
        guard let documentsUrl = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else {
            print("TurnBack DB: Failed to locate documents directory")
            return
        }
        let dbPath = documentsUrl.appendingPathComponent("turnback.db").path

        if sqlite3_open(dbPath, &db) != SQLITE_OK {
            print("TurnBack DB: Failed to open SQLite database at \(dbPath)")
            db = nil
            return
        }

        // The Flutter side holds its own connection to the same file: wait instead of failing on a lock.
        sqlite3_busy_timeout(db, 3000)
        execute(sql: "PRAGMA journal_mode=WAL;")
        execute(sql: "PRAGMA foreign_keys = ON;")

        createTables()
        ensureColumn(table: "sessions", column: "activity_type", type: "TEXT NOT NULL DEFAULT 'run'")
        ensureColumn(table: "sessions", column: "turn_back_triggered_at", type: "INTEGER")
        ensureColumn(table: "sessions", column: "active_elapsed_ms", type: "INTEGER")
        execute(sql: "CREATE INDEX IF NOT EXISTS idx_points_session_time ON points(session_id, timestamp);")

        // If this connection created the file, mark it with the shared schema version so sqflite
        // treats it as already created (otherwise its onCreate would fail on existing tables).
        if userVersion() == 0 {
            execute(sql: "PRAGMA user_version = \(DatabaseHelper.schemaVersion);")
        }
    }

    private func createTables() {
        execute(sql: """
        CREATE TABLE IF NOT EXISTS sessions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            activity_type TEXT NOT NULL,
            target_duration INTEGER NOT NULL,
            safety_buffer REAL NOT NULL,
            start_time INTEGER NOT NULL,
            end_time INTEGER,
            turn_back_triggered_at INTEGER,
            status TEXT NOT NULL,
            active_elapsed_ms INTEGER
        );
        """)

        execute(sql: """
        CREATE TABLE IF NOT EXISTS points (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            session_id INTEGER NOT NULL,
            timestamp INTEGER NOT NULL,
            lat REAL NOT NULL,
            lng REAL NOT NULL,
            altitude REAL NOT NULL,
            accuracy REAL NOT NULL,
            speed REAL NOT NULL,
            FOREIGN KEY (session_id) REFERENCES sessions (id) ON DELETE CASCADE
        );
        """)
    }

    /// Adds a column to tables created by older builds (whose sessions table lacked it).
    private func ensureColumn(table: String, column: String, type: String) {
        var statement: OpaquePointer?
        var exists = false
        if sqlite3_prepare_v2(db, "PRAGMA table_info(\(table));", -1, &statement, nil) == SQLITE_OK {
            while sqlite3_step(statement) == SQLITE_ROW {
                if let name = sqlite3_column_text(statement, 1), String(cString: name) == column {
                    exists = true
                    break
                }
            }
        }
        sqlite3_finalize(statement)
        if !exists {
            execute(sql: "ALTER TABLE \(table) ADD COLUMN \(column) \(type);")
        }
    }

    private func userVersion() -> Int32 {
        var statement: OpaquePointer?
        var version: Int32 = 0
        if sqlite3_prepare_v2(db, "PRAGMA user_version;", -1, &statement, nil) == SQLITE_OK,
           sqlite3_step(statement) == SQLITE_ROW {
            version = sqlite3_column_int(statement, 0)
        }
        sqlite3_finalize(statement)
        return version
    }

    @discardableResult
    private func execute(sql: String) -> Bool {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else {
            print("TurnBack DB: Statement compilation failed: \(String(cString: sqlite3_errmsg(db)))")
            return false
        }
        let rc = sqlite3_step(statement)
        if rc != SQLITE_DONE && rc != SQLITE_ROW {
            print("TurnBack DB: Execution failed: \(String(cString: sqlite3_errmsg(db)))")
            return false
        }
        return true
    }

    // MARK: - Points

    @discardableResult
    func insertPoint(
        sessionId: Int,
        timestamp: Int64,
        lat: Double,
        lng: Double,
        altitude: Double,
        accuracy: Double,
        speed: Double
    ) -> Bool {
        let insertSql = "INSERT INTO points (session_id, timestamp, lat, lng, altitude, accuracy, speed) VALUES (?, ?, ?, ?, ?, ?, ?);"
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }

        guard sqlite3_prepare_v2(db, insertSql, -1, &statement, nil) == SQLITE_OK else {
            print("TurnBack DB: Insert prepare failed: \(String(cString: sqlite3_errmsg(db)))")
            return false
        }

        sqlite3_bind_int64(statement, 1, Int64(sessionId))
        sqlite3_bind_int64(statement, 2, timestamp)
        sqlite3_bind_double(statement, 3, lat)
        sqlite3_bind_double(statement, 4, lng)
        sqlite3_bind_double(statement, 5, altitude)
        sqlite3_bind_double(statement, 6, accuracy)
        sqlite3_bind_double(statement, 7, max(0.0, speed)) // CLLocation.speed is -1 when unknown
        return sqlite3_step(statement) == SQLITE_DONE
    }

    // MARK: - Session state shared with the Flutter HUD

    /// True if either the Flutter HUD or this service already fired the turn-back alarm.
    func isTurnBackTriggered(sessionId: Int) -> Bool {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, "SELECT turn_back_triggered_at FROM sessions WHERE id = ?;", -1, &statement, nil) == SQLITE_OK else {
            return false
        }
        sqlite3_bind_int64(statement, 1, Int64(sessionId))
        return sqlite3_step(statement) == SQLITE_ROW && sqlite3_column_type(statement, 0) != SQLITE_NULL
    }

    enum TurnBackClaim {
        /// This call set the flag: sound the alarm.
        case claimed
        /// The flag was already set (the Flutter HUD fired first): stay silent.
        case alreadyClaimed
        /// The database could not be read or written: retry on the next tick.
        case failed
    }

    /// Atomically claims the turn-back alarm, mirroring `DbService.markTurnBackTriggered`, so the
    /// alarm never sounds twice and a temporary database error never suppresses it.
    func claimTurnBack(sessionId: Int, timestampMs: Int64) -> TurnBackClaim {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        let sql = "UPDATE sessions SET turn_back_triggered_at = ? WHERE id = ? AND turn_back_triggered_at IS NULL;"
        guard sqlite3_prepare_v2(db, sql, -1, &statement, nil) == SQLITE_OK else { return .failed }
        sqlite3_bind_int64(statement, 1, timestampMs)
        sqlite3_bind_int64(statement, 2, Int64(sessionId))
        guard sqlite3_step(statement) == SQLITE_DONE else { return .failed }
        if sqlite3_changes(db) > 0 { return .claimed }
        return isTurnBackTriggered(sessionId: sessionId) ? .alreadyClaimed : .failed
    }

    /// Persists the active workout time so it survives the app being suspended or killed.
    func saveActiveElapsed(sessionId: Int, elapsedMs: Int64) {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, "UPDATE sessions SET active_elapsed_ms = ? WHERE id = ?;", -1, &statement, nil) == SQLITE_OK else {
            return
        }
        sqlite3_bind_int64(statement, 1, elapsedMs)
        sqlite3_bind_int64(statement, 2, Int64(sessionId))
        sqlite3_step(statement)
    }

    /// Latest stored coordinate of a session, or nil if it has no points yet.
    func lastPoint(sessionId: Int) -> TrackCoordinate? {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, "SELECT lat, lng FROM points WHERE session_id = ? ORDER BY timestamp DESC LIMIT 1;", -1, &statement, nil) == SQLITE_OK else {
            return nil
        }
        sqlite3_bind_int64(statement, 1, Int64(sessionId))
        guard sqlite3_step(statement) == SQLITE_ROW else { return nil }
        return TrackCoordinate(lat: sqlite3_column_double(statement, 0), lng: sqlite3_column_double(statement, 1))
    }

    /// Sums the stored track length so a restarted service resumes its distance counter.
    func accumulatedDistanceMeters(sessionId: Int) -> Double {
        var statement: OpaquePointer?
        defer { sqlite3_finalize(statement) }
        guard sqlite3_prepare_v2(db, "SELECT lat, lng, speed FROM points WHERE session_id = ? ORDER BY timestamp ASC;", -1, &statement, nil) == SQLITE_OK else {
            return 0
        }
        sqlite3_bind_int64(statement, 1, Int64(sessionId))
        var total = 0.0
        var previous: TrackCoordinate?
        while sqlite3_step(statement) == SQLITE_ROW {
            let current = TrackCoordinate(lat: sqlite3_column_double(statement, 0), lng: sqlite3_column_double(statement, 1))
            let speed = sqlite3_column_double(statement, 2)
            if let prev = previous {
                // Same drift filter as live accumulation (speed > 0.2 m/s and step > 0.5 m).
                let step = prev.distance(to: current)
                if speed > 0.2 && step > 0.5 { total += step }
            }
            previous = current
        }
        return total
    }
}

/// Minimal coordinate pair with a haversine distance, so this file needs no CoreLocation import.
struct TrackCoordinate {
    let lat: Double
    let lng: Double

    func distance(to other: TrackCoordinate) -> Double {
        let r = 6_371_000.0
        let dLat = (other.lat - lat) * .pi / 180
        let dLng = (other.lng - lng) * .pi / 180
        let a = sin(dLat / 2) * sin(dLat / 2)
            + cos(lat * .pi / 180) * cos(other.lat * .pi / 180) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
