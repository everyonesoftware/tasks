package server

import (
	"context"
	"database/sql"
)

// SQLite's wall clock is evaluated inside the serialized write statement, not
// at request arrival or from a client-provided checklist/completion date.
const sqliteMilliseconds = `CAST(round(unixepoch('subsec') * 1000) AS INTEGER)`

func migrateBurndown(c *sql.Conn) error {
	_, err := c.ExecContext(context.Background(), `
CREATE TABLE IF NOT EXISTS burndown_coverage (
    id INTEGER PRIMARY KEY CHECK(id=1),
    recordedFrom INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS burndown_events (
    id INTEGER PRIMARY KEY,
    at INTEGER NOT NULL,
    ownerId TEXT NOT NULL,
    taskId TEXT NOT NULL,
    dueDate TEXT NOT NULL DEFAULT '',
    reason TEXT NOT NULL,
    active INTEGER NOT NULL,
    startDate TEXT NOT NULL DEFAULT '',
    repeat TEXT NOT NULL DEFAULT '',
    interval INTEGER NOT NULL DEFAULT 1,
    weekdayMask INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS burndown_time ON burndown_events(ownerId,at,id);
CREATE INDEX IF NOT EXISTS burndown_version ON burndown_events(ownerId,taskId,dueDate,at DESC,id DESC);
`)
	if err != nil {
		return err
	}
	// The one-time checkpoint and capture triggers are installed in the same
	// transaction as the task schema migration. Old completion timestamps are
	// not evidence of what the prior schedule or undo state was.
	r, err := c.ExecContext(context.Background(), `INSERT OR IGNORE INTO burndown_coverage VALUES(1,`+sqliteMilliseconds+`)`)
	if err != nil {
		return err
	}
	n, err := r.RowsAffected()
	if err != nil {
		return err
	}
	if n != 0 {
		_, err = c.ExecContext(context.Background(), `
INSERT INTO burndown_events(at,ownerId,taskId,reason,active,startDate,repeat,interval,weekdayMask)
SELECT coverage.recordedFrom,t.ownerId,t.id,'baseline',1,t.startDate,t.repeat,t.interval,t.weekdayMask
FROM tasks t CROSS JOIN burndown_coverage coverage WHERE t.ownerId IS NOT NULL AND t.archived=0;
INSERT INTO burndown_events(at,ownerId,taskId,dueDate,reason,active)
SELECT coverage.recordedFrom,t.ownerId,t.id,c.dueDate,'baseline',1
FROM completions c JOIN tasks t ON t.id=c.taskId CROSS JOIN burndown_coverage coverage
WHERE t.ownerId IS NOT NULL AND t.archived=0;`)
		if err != nil {
			return err
		}
	}
	_, err = c.ExecContext(context.Background(), `
CREATE TRIGGER IF NOT EXISTS burndown_task_insert AFTER INSERT ON tasks
WHEN NEW.ownerId IS NOT NULL AND NEW.archived=0
BEGIN
    INSERT INTO burndown_events(at,ownerId,taskId,reason,active,startDate,repeat,interval,weekdayMask)
    VALUES (`+sqliteMilliseconds+`,NEW.ownerId,NEW.id,'opened',1,NEW.startDate,NEW.repeat,NEW.interval,
            CASE WHEN NEW.repeat='weekly' THEN NEW.weekdayMask ELSE 0 END);
END;
CREATE TRIGGER IF NOT EXISTS burndown_task_update
AFTER UPDATE OF ownerId,archived,startDate,repeat,interval,weekdayMask,completionWindow ON tasks
BEGIN
    INSERT INTO burndown_events(at,ownerId,taskId,reason,active)
    SELECT `+sqliteMilliseconds+`,OLD.ownerId,OLD.id,'archived',0
    WHERE OLD.ownerId IS NOT NULL AND OLD.archived=0 AND (NEW.archived<>0 OR OLD.ownerId IS NOT NEW.ownerId);

    INSERT INTO burndown_events(at,ownerId,taskId,reason,active,startDate,repeat,interval,weekdayMask)
    SELECT `+sqliteMilliseconds+`,NEW.ownerId,NEW.id,
           CASE WHEN OLD.ownerId IS NOT NEW.ownerId OR OLD.archived<>0 THEN 'opened' ELSE 'schedule' END,
           1,NEW.startDate,NEW.repeat,NEW.interval,CASE WHEN NEW.repeat='weekly' THEN NEW.weekdayMask ELSE 0 END
    WHERE NEW.ownerId IS NOT NULL AND NEW.archived=0 AND
          (OLD.ownerId IS NOT NEW.ownerId OR OLD.archived<>0 OR OLD.startDate<>NEW.startDate OR OLD.repeat<>NEW.repeat OR
           OLD.interval<>NEW.interval OR (NEW.repeat='weekly' AND OLD.weekdayMask<>NEW.weekdayMask) OR
           (NEW.repeat IN ('daily','weekly','monthly','yearly') AND OLD.completionWindow<>NEW.completionWindow));

    -- Adopt the current completion state, not its pre-ownership timestamps.
    INSERT INTO burndown_events(at,ownerId,taskId,dueDate,reason,active)
    SELECT `+sqliteMilliseconds+`,NEW.ownerId,NEW.id,c.dueDate,'baseline',1 FROM completions c
    WHERE c.taskId=NEW.id AND NEW.ownerId IS NOT NULL AND OLD.ownerId IS NOT NEW.ownerId;
END;
CREATE TRIGGER IF NOT EXISTS burndown_task_delete AFTER DELETE ON tasks
WHEN OLD.ownerId IS NOT NULL AND OLD.archived=0
BEGIN
    INSERT INTO burndown_events(at,ownerId,taskId,reason,active)
    VALUES (`+sqliteMilliseconds+`,OLD.ownerId,OLD.id,'archived',0);
END;
CREATE TRIGGER IF NOT EXISTS burndown_completion_insert AFTER INSERT ON completions
BEGIN
    INSERT INTO burndown_events(at,ownerId,taskId,dueDate,reason,active)
    SELECT `+sqliteMilliseconds+`,ownerId,NEW.taskId,NEW.dueDate,'completed',1 FROM tasks
    WHERE id=NEW.taskId AND ownerId IS NOT NULL;
END;
CREATE TRIGGER IF NOT EXISTS burndown_completion_delete AFTER DELETE ON completions
BEGIN
    INSERT INTO burndown_events(at,ownerId,taskId,dueDate,reason,active)
    SELECT `+sqliteMilliseconds+`,ownerId,OLD.taskId,OLD.dueDate,'reopened',0 FROM tasks
    WHERE id=OLD.taskId AND ownerId IS NOT NULL;
END;`)
	if err != nil {
		return err
	}
	return migrateBurndownClock(c)
}

func migrateBurndownClock(c *sql.Conn) error {
	ctx := context.Background()
	var installed bool
	if err := c.QueryRowContext(ctx, `SELECT EXISTS (
		SELECT 1 FROM sqlite_schema WHERE type='trigger' AND name='burndown_monotonic_time'
	)`).Scan(&installed); err != nil || installed {
		return err
	}
	// Repair any old wall-clock regressions once, in durable insertion order.
	// Keep the original coverage and leave already ordered timestamps alone.
	// Installation of the guard is the migration marker in the same transaction.
	_, err := c.ExecContext(ctx, `
WITH ordered AS MATERIALIZED (
    SELECT id, max(at) OVER (PARTITION BY ownerId ORDER BY id ROWS UNBOUNDED PRECEDING) AS latest
    FROM burndown_events
)
UPDATE burndown_events SET at=max(ordered.latest,coverage.recordedFrom)
FROM ordered CROSS JOIN burndown_coverage coverage
WHERE burndown_events.id=ordered.id AND burndown_events.at<max(ordered.latest,coverage.recordedFrom);

CREATE TRIGGER burndown_monotonic_time AFTER INSERT ON burndown_events
BEGIN
    UPDATE burndown_events SET at=effective
    FROM (
        SELECT max(recordedFrom,coalesce((
            SELECT at FROM burndown_events WHERE ownerId=NEW.ownerId AND id<>NEW.id
            ORDER BY at DESC,id DESC LIMIT 1
        ),recordedFrom)) AS effective FROM burndown_coverage WHERE id=1
    )
    WHERE burndown_events.id=NEW.id AND NEW.at<effective;
END;`)
	return err
}
