package server

import (
	"context"
	"database/sql"
	_ "modernc.org/sqlite"
	"os"
	"path/filepath"
)

const authSchema = `CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, username TEXT NOT NULL COLLATE NOCASE UNIQUE, salt BLOB NOT NULL, passwordHash BLOB NOT NULL, iterations INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS sessions(tokenHash TEXT PRIMARY KEY,userId TEXT NOT NULL REFERENCES users(id),expiresAt TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS setup_state(id INTEGER PRIMARY KEY CHECK(id=1),keyHash TEXT NOT NULL,expiresAt TEXT NOT NULL);`

type Store struct {
	Path  string
	db    *sql.DB
	owner string
}

func Open(path string) (*Store, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return nil, err
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
		return nil, err
	}
	// A shared pool serializes writes and guarantees per-connection PRAGMAs;
	// SQLite's lock still serializes independent processes and Store instances.
	db.SetMaxOpenConns(1)
	s := &Store{Path: path, db: db}
	for _, query := range []string{"PRAGMA busy_timeout=10000", "PRAGMA foreign_keys=ON", "PRAGMA journal_mode=WAL", authSchema} {
		if _, err = db.Exec(query); err != nil {
			db.Close()
			return nil, err
		}
	}
	err = s.write(func(c *sql.Conn) error {
		if _, e := c.ExecContext(context.Background(), taskSchema); e != nil {
			return e
		}
		rows, e := c.QueryContext(context.Background(), "PRAGMA table_info(tasks)")
		if e != nil {
			return e
		}
		columns := map[string]bool{}
		for rows.Next() {
			var cid, nn, pk int
			var name, typ string
			var def any
			if e = rows.Scan(&cid, &name, &typ, &nn, &def, &pk); e != nil {
				rows.Close()
				return e
			}
			columns[name] = true
		}
		e = rows.Err()
		rows.Close()
		if e != nil {
			return e
		}
		if !columns["ownerId"] {
			if _, e = c.ExecContext(context.Background(), "ALTER TABLE tasks ADD COLUMN ownerId TEXT REFERENCES users(id)"); e != nil {
				return e
			}
		}
		if !columns["weekdayMask"] {
			if _, e = c.ExecContext(context.Background(), "ALTER TABLE tasks ADD COLUMN weekdayMask INTEGER NOT NULL DEFAULT 0 CHECK(weekdayMask BETWEEN 0 AND 127)"); e != nil {
				return e
			}
		}
		if !columns["completionWindow"] {
			if _, e = c.ExecContext(context.Background(), "ALTER TABLE tasks ADD COLUMN completionWindow INTEGER NOT NULL DEFAULT 0 CHECK(completionWindow IN (0,1))"); e != nil {
				return e
			}
		}
		// A rolled-back server updates repeat without writing weekdayMask. Normalize
		// in SQLite so those edits succeed without retaining stale weekdays.
		if _, e = c.ExecContext(context.Background(), `
CREATE TRIGGER IF NOT EXISTS tasks_nonweekly_mask_insert
AFTER INSERT ON tasks
WHEN NEW.repeat <> 'weekly' AND NEW.weekdayMask <> 0
BEGIN
	UPDATE tasks SET weekdayMask=0 WHERE rowid=NEW.rowid;
END;
CREATE TRIGGER IF NOT EXISTS tasks_nonweekly_mask_update
AFTER UPDATE OF repeat, weekdayMask ON tasks
WHEN NEW.repeat <> 'weekly' AND NEW.weekdayMask <> 0
BEGIN
	UPDATE tasks SET weekdayMask=0 WHERE rowid=NEW.rowid;
END;
DROP TRIGGER IF EXISTS tasks_clear_unsupported_window;
CREATE TRIGGER tasks_clear_unsupported_window
AFTER UPDATE OF repeat ON tasks
WHEN NEW.repeat NOT IN ('daily','weekly','monthly','yearly') AND NEW.completionWindow <> 0
BEGIN
	UPDATE tasks SET completionWindow=0 WHERE rowid=NEW.rowid;
END;
UPDATE tasks SET weekdayMask=0 WHERE repeat <> 'weekly' AND weekdayMask <> 0;`); e != nil {
			return e
		}
		_, e = c.ExecContext(context.Background(), "CREATE INDEX IF NOT EXISTS tasks_owner ON tasks(ownerId)")
		if e != nil {
			return e
		}
		return migrateBurndown(c)
	})
	if err != nil {
		db.Close()
		return nil, err
	}
	return s, nil
}
func (s *Store) Close() error { return s.db.Close() }
