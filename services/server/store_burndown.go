package server

import (
	"context"
	"database/sql"
	"errors"
	"net/url"
	"strings"
	"time"
	_ "time/tzdata" // IANA rules are also needed on Windows and minimal images.
)

type burndownPoint struct {
	At        int64  `json:"at"`
	Available int    `json:"available"`
	Reason    string `json:"reason"`
}

type burndownResponse struct {
	From         int64           `json:"from"`
	To           int64           `json:"to"`
	RecordedFrom int64           `json:"recordedFrom"`
	Points       []burndownPoint `json:"points"`
}

type burndownTask struct {
	start    time.Time
	schedule map[string]any
}

type burndownEvent struct {
	at                             int64
	id, due, reason, start, repeat string
	active                         bool
	interval, mask                 int
}

type burndownReplay struct {
	tasks     map[string]burndownTask
	completed map[string]map[string]bool
}

func (s *Store) burndown(ctx context.Context, rawQuery string) (burndownResponse, error) {
	if err := s.requireOwner(); err != nil {
		return burndownResponse{}, err
	}
	q, err := url.ParseQuery(rawQuery)
	if err != nil || len(q) != 2 || len(q["range"]) != 1 || len(q["zone"]) != 1 {
		return burndownResponse{}, apiError("Supply one range and one zone")
	}
	rangeName, zone := q.Get("range"), q.Get("zone")
	if rangeName != "day" && rangeName != "week" {
		return burndownResponse{}, apiError("Range must be day or week")
	}
	if zone == "" || zone == "Local" || zone == "localtime" || zone == "posixrules" || strings.HasPrefix(zone, "posix/") || strings.HasPrefix(zone, "right/") {
		return burndownResponse{}, apiError("Invalid IANA time zone")
	}
	loc, err := time.LoadLocation(zone)
	if err != nil {
		return burndownResponse{}, apiError("Invalid IANA time zone")
	}
	return s.readBurndown(ctx, rangeName, loc)
}

func (s *Store) readBurndown(ctx context.Context, rangeName string, loc *time.Location) (burndownResponse, error) {
	tx, err := s.db.BeginTx(ctx, &sql.TxOptions{ReadOnly: true})
	if err != nil {
		return burndownResponse{}, err
	}
	defer tx.Rollback()
	// Observe the database clock and anchor the read snapshot together.
	var coverage, now int64
	if err := tx.QueryRowContext(ctx, `SELECT recordedFrom,`+sqliteMilliseconds+` FROM burndown_coverage WHERE id=1`).Scan(&coverage, &now); err != nil {
		return burndownResponse{}, err
	}
	out, err := replayBurndown(ctx, tx, s.owner, rangeName, loc, coverage, now)
	if err != nil {
		return out, err
	}
	return out, tx.Commit()
}

func replayBurndown(ctx context.Context, tx *sql.Tx, owner, rangeName string, loc *time.Location, coverage, now int64) (burndownResponse, error) {
	out := burndownResponse{To: now, RecordedFrom: coverage}
	end := time.UnixMilli(out.To)
	if rangeName == "week" {
		out.From = end.Add(-7 * 24 * time.Hour).UnixMilli()
	} else {
		out.From = burndownDayStart(out.To, loc)
	}
	out.RecordedFrom = max(out.From, min(out.To, out.RecordedFrom))
	replay := burndownReplay{make(map[string]burndownTask), make(map[string]map[string]bool)}
	const fields = `at,taskId,dueDate,reason,active,startDate,repeat,interval,weekdayMask`
	// Only the final version of each task and completion is needed to seed the
	// visible range. Each later event must be replayed, including tombstones.
	baselineThrough := out.RecordedFrom
	if out.RecordedFrom == out.To {
		// No visible history: even events pinned ahead of the wall clock are
		// part of the current snapshot, represented by this single point.
		baselineThrough = 1<<63 - 1
	}
	if err := eachBurndownEvent(ctx, tx, `SELECT `+fields+` FROM (
		SELECT `+fields+`,row_number() OVER (PARTITION BY taskId,dueDate ORDER BY at DESC,id DESC) AS version
		FROM burndown_events WHERE ownerId=? AND at<=?
	) WHERE version=1 AND active=1`, replay.apply, owner, baselineThrough); err != nil {
		return out, err
	}
	date := burndownDate(out.RecordedFrom, loc)
	available := replay.count(date)
	out.Points = append(out.Points, burndownPoint{out.RecordedFrom, available, "baseline"})
	if out.RecordedFrom == out.To {
		return out, nil
	}
	boundaries := burndownDateChanges(out.RecordedFrom, out.To, loc)
	apply := func(at int64, events []burndownEvent, rollover bool) error {
		type change struct {
			before bool
			reason string
		}
		affected := make(map[string]change)
		if rollover {
			next := burndownDate(at, loc)
			for id := range replay.tasks {
				if before := replay.available(id, date); before != replay.available(id, next) {
					affected[id] = change{before, "opened"}
				}
			}
			date = next
		}
		for _, e := range events {
			before := replay.available(e.id, date)
			if err := replay.apply(e); err != nil {
				return err
			}
			if before != replay.available(e.id, date) {
				c, seen := affected[e.id]
				if !seen {
					c.before = before
				}
				reason := e.reason
				if reason == "baseline" {
					reason = "opened" // A completion imported atomically with adoption.
				}
				c.reason = combineBurndownReasons(c.reason, reason)
				affected[e.id] = c
			}
		}
		n, reason := available, ""
		for id, c := range affected {
			if after := replay.available(id, date); after != c.before {
				if after {
					n++
				} else {
					n--
				}
				reason = combineBurndownReasons(reason, c.reason)
			}
		}
		if n != available {
			out.Points = append(out.Points, burndownPoint{at, n, reason})
			available = n
		}
		return nil
	}
	var pending []burndownEvent
	flush := func() error {
		if len(pending) == 0 {
			return nil
		}
		at := pending[0].at
		for len(boundaries) > 0 && boundaries[0] < at {
			if err := apply(boundaries[0], nil, true); err != nil {
				return err
			}
			boundaries = boundaries[1:]
		}
		rollover := len(boundaries) > 0 && boundaries[0] == at
		if rollover {
			boundaries = boundaries[1:]
		}
		err := apply(at, pending, rollover)
		pending = pending[:0]
		return err
	}
	if err := eachBurndownEvent(ctx, tx, `SELECT `+fields+` FROM burndown_events WHERE ownerId=? AND at>? ORDER BY at,id`, func(e burndownEvent) error {
		// While wall time is behind the ledger, fold the remaining changes into
		// Now in persisted order. Recurrence still uses the actual local date.
		e.at = min(e.at, out.To)
		if len(pending) > 0 && pending[0].at != e.at {
			if err := flush(); err != nil {
				return err
			}
		}
		pending = append(pending, e)
		return nil
	}, owner, out.RecordedFrom); err != nil {
		return out, err
	}
	if err := flush(); err != nil {
		return out, err
	}
	for _, boundary := range boundaries {
		if err := apply(boundary, nil, true); err != nil {
			return out, err
		}
	}
	if out.Points[len(out.Points)-1].At != out.To {
		out.Points = append(out.Points, burndownPoint{out.To, available, "now"})
	}
	return out, nil
}

func eachBurndownEvent(ctx context.Context, tx *sql.Tx, query string, apply func(burndownEvent) error, args ...any) error {
	rows, err := tx.QueryContext(ctx, query, args...)
	if err != nil {
		return err
	}
	defer rows.Close()
	for rows.Next() {
		var e burndownEvent
		if err := rows.Scan(&e.at, &e.id, &e.due, &e.reason, &e.active, &e.start, &e.repeat, &e.interval, &e.mask); err != nil {
			return err
		}
		if err := apply(e); err != nil {
			return err
		}
	}
	return rows.Err()
}

func (r burndownReplay) apply(e burndownEvent) error {
	if e.due != "" {
		if e.active {
			if r.completed[e.id] == nil {
				r.completed[e.id] = make(map[string]bool)
			}
			r.completed[e.id][e.due] = true
		} else {
			delete(r.completed[e.id], e.due)
		}
		return nil
	}
	if !e.active {
		delete(r.tasks, e.id)
		return nil
	}
	start, err := isoDate(e.start, "startDate")
	if err != nil || e.interval < 1 || (e.repeat != "once" && !supportsCompletionWindow(e.repeat)) {
		return errors.New("invalid stored burndown schedule")
	}
	schedule := map[string]any{"repeat": e.repeat, "interval": e.interval}
	if e.mask != 0 {
		var days []int
		for day := 1; day <= 7; day++ {
			if e.mask&(1<<(day-1)) != 0 {
				days = append(days, day)
			}
		}
		schedule["weekdays"] = days
	}
	r.tasks[e.id] = burndownTask{start, schedule}
	return nil
}

func burndownDate(at int64, loc *time.Location) time.Time {
	y, m, d := time.UnixMilli(at).In(loc).Date()
	// The recurrence engine uses timezone-free date labels represented in UTC.
	return time.Date(y, m, d, 0, 0, 0, 0, time.UTC)
}

func combineBurndownReasons(a, b string) string {
	if a == "" || a == b {
		return b
	}
	return "mixed"
}

func burndownDateChanges(from, to int64, loc *time.Location) []int64 {
	var boundaries []int64
	for from < to {
		local := time.UnixMilli(from).In(loc)
		_, offset := local.Zone()
		_, zoneEnd := local.ZoneBounds()
		date := burndownDate(from, loc)
		// Advance to local midnight at the current offset, or first to a zone
		// transition. Some transitions skip or repeat midnight itself.
		next := date.AddDate(0, 0, 1).Add(-time.Duration(offset) * time.Second).UnixMilli()
		if !zoneEnd.IsZero() && zoneEnd.UnixMilli() > from {
			next = min(next, zoneEnd.UnixMilli())
		}
		if next > to {
			break
		}
		if !burndownDate(next, loc).Equal(date) {
			boundaries = append(boundaries, next)
		}
		from = next
	}
	return boundaries
}

func burndownDayStart(now int64, loc *time.Location) int64 {
	date := burndownDate(now, loc)
	// The look-back also covers offset changes that repeat a date. Pick its
	// first observed start rather than time.Date's ambiguous wall midnight.
	for _, at := range burndownDateChanges(now-(72*time.Hour).Milliseconds(), now, loc) {
		if burndownDate(at, loc).Equal(date) {
			return at
		}
	}
	return now
}

func (r burndownReplay) available(id string, date time.Time) bool {
	task, ok := r.tasks[id]
	if !ok {
		return false
	}
	// Window mode affects the deadline and write eligibility, but not which
	// occurrence State includes in its calendar cohort.
	latest, _ := taskAround(task.schedule, task.start, date)
	return latest != noDate && !r.completed[id][latest.Format("2006-01-02")]
}

func (r burndownReplay) count(date time.Time) int {
	n := 0
	for id := range r.tasks {
		if r.available(id, date) {
			n++
		}
	}
	return n
}
