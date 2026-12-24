package server

import (
	"reflect"
	"strings"
	"testing"
	"time"
)

func TestBurndownClockRegressionKeepsNowInSyncWithToday(t *testing.T) {
	root, s := scopedFixture(t)
	coverage := burndownInstant(t, "2026-11-01T23:00:00Z")
	installBurndownTestClock(t, root, coverage)
	id := createFixtureTask(t, s, map[string]any{"startDate": "2026-11-01"})["id"]
	createFixtureTask(t, s, map[string]any{"startDate": "2026-11-02"})
	got := historicalBurndown(t, s, "week", "UTC", coverage, coverage-1)
	if want := []burndownPoint{{coverage - 1, 1, "baseline"}}; got.RecordedFrom != got.To || !reflect.DeepEqual(got.Points, want) {
		t.Fatalf("clock before coverage: got %+v, want %v", got, want)
	}
	occurrence := map[string]any{"taskId": id, "dueDate": "2026-11-01", "date": "2026-11-01"}
	regressed := burndownInstant(t, "2026-11-01T23:59:59Z")
	high := burndownInstant(t, "2026-11-02T00:00:01Z")
	setBurndownTestClock(t, root, high)
	if _, err := s.Complete(occurrence); err != nil {
		t.Fatal(err)
	}
	setBurndownTestClock(t, root, regressed)
	assertBurndownMatchesToday(t, s, coverage, regressed, 0)
	if _, err := s.Undo(occurrence); err != nil {
		t.Fatal(err)
	}
	assertBurndownMatchesToday(t, s, coverage, regressed, 1)
	// Restart while the clock is still behind. A new completion must not
	// move ahead of the already recorded Undo in replay order.
	s = reopenBurndownTestStore(t, s)
	if _, err := s.Complete(occurrence); err != nil {
		t.Fatal(err)
	}
	assertBurndownMatchesToday(t, s, coverage, regressed, 0)
	setBurndownTestClock(t, s, high+1)
	assertBurndownMatchesToday(t, s, coverage, high+1, 1)
	got = historicalBurndown(t, s, "week", "UTC", coverage, high+1)
	midnight := burndownInstant(t, "2026-11-02T00:00:00Z")
	if want := []burndownPoint{{coverage, 1, "baseline"}, {midnight, 2, "opened"}, {high, 1, "mixed"}, {high + 1, 1, "now"}}; !reflect.DeepEqual(got.Points, want) {
		t.Fatalf("catch-up points = %v, want %v", got.Points, want)
	}
}

func TestBurndownUpgradesExistingRegressedLedger(t *testing.T) {
	root, s := scopedFixture(t)
	coverage := burndownInstant(t, "2026-11-01T12:00:00Z")
	installBurndownTestClock(t, root, coverage)
	// Keep the original capture triggers, without the new ledger timestamp guard.
	if _, err := root.db.Exec(`DROP TRIGGER IF EXISTS burndown_monotonic_time`); err != nil {
		t.Fatal(err)
	}
	setBurndownTestClock(t, root, coverage+10)
	id := createFixtureTask(t, s, map[string]any{"startDate": "2026-11-01"})["id"]
	occurrence := map[string]any{"taskId": id, "dueDate": "2026-11-01", "date": "2026-11-01"}
	setBurndownTestClock(t, root, coverage+100)
	if _, err := s.Complete(occurrence); err != nil {
		t.Fatal(err)
	}
	setBurndownTestClock(t, root, coverage+90)
	if _, err := s.Undo(occurrence); err != nil {
		t.Fatal(err)
	}
	for range 2 {
		s = reopenBurndownTestStore(t, s)
		var recordedFrom int64
		if err := s.db.QueryRow(`SELECT recordedFrom FROM burndown_coverage`).Scan(&recordedFrom); err != nil || recordedFrom != coverage {
			t.Fatalf("recorded coverage: got %d, %v; want %d", recordedFrom, err, coverage)
		}
		assertBurndownMatchesToday(t, s, coverage, coverage+110, 1)
		got := historicalBurndown(t, s, "week", "UTC", coverage, coverage+110)
		if want := []burndownPoint{{coverage, 0, "baseline"}, {coverage + 10, 1, "opened"}, {coverage + 110, 1, "now"}}; !reflect.DeepEqual(got.Points, want) {
			t.Fatalf("upgraded points = %v, want %v", got.Points, want)
		}
	}
}

func installBurndownTestClock(t *testing.T, s *Store, at int64) {
	t.Helper()
	if _, err := s.db.Exec(`CREATE TABLE fixture_burndown_clock(at INTEGER NOT NULL);
		INSERT INTO fixture_burndown_clock VALUES(?)`, at); err != nil {
		t.Fatal(err)
	}
	// Substitute only SQLite's wall-clock expression. The capture statements,
	// ledger guard, migrations, and mutations still run on the real database.
	rows, err := s.db.Query(`SELECT name,sql FROM sqlite_schema WHERE type='trigger' AND (name GLOB 'burndown_task_*' OR name GLOB 'burndown_completion_*')`)
	if err != nil {
		t.Fatal(err)
	}
	var ddl []string
	for rows.Next() {
		var name, definition string
		if err := rows.Scan(&name, &definition); err != nil {
			rows.Close()
			t.Fatal(err)
		}
		definition = strings.ReplaceAll(definition, sqliteMilliseconds, `(SELECT at FROM fixture_burndown_clock)`)
		ddl = append(ddl, `DROP TRIGGER `+name+`;`+definition)
	}
	err = rows.Err()
	rows.Close()
	if err != nil || len(ddl) != 5 {
		t.Fatalf("capture trigger fixtures: %d, %v", len(ddl), err)
	}
	for _, stmt := range ddl {
		if _, err := s.db.Exec(stmt); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := s.db.Exec(`UPDATE burndown_coverage SET recordedFrom=?`, at); err != nil {
		t.Fatal(err)
	}
}

func setBurndownTestClock(t *testing.T, s *Store, at int64) {
	t.Helper()
	if _, err := s.db.Exec(`UPDATE fixture_burndown_clock SET at=?`, at); err != nil {
		t.Fatal(err)
	}
}

func reopenBurndownTestStore(t *testing.T, s *Store) *Store {
	t.Helper()
	if err := s.Close(); err != nil {
		t.Fatal(err)
	}
	root, err := Open(s.Path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { root.Close() })
	scoped, err := root.ForUser(s.owner)
	if err != nil {
		t.Fatal(err)
	}
	return scoped
}

func assertBurndownMatchesToday(t *testing.T, s *Store, coverage, now int64, want int) {
	t.Helper()
	state, err := s.State(time.UnixMilli(now).UTC().Format("2006-01-02"))
	if err != nil {
		t.Fatal(err)
	}
	available := 0
	for _, row := range state["calendar"].([]map[string]any) {
		if row["completed"] == false {
			available++
		}
	}
	for _, period := range []string{"day", "week"} {
		got := historicalBurndown(t, s, period, "UTC", coverage, now)
		last := got.Points[len(got.Points)-1]
		if got.To != now || last.At != now || last.Available != available || available != want {
			t.Fatalf("%s: Burndown = %+v; Today available = %d; want %d at %d", period, got, available, want, now)
		}
	}
}
