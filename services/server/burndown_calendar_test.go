package server

import (
	"context"
	"reflect"
	"testing"
	"time"
)

func burndownInstant(t *testing.T, value string) int64 {
	t.Helper()
	at, err := time.Parse(time.RFC3339, value)
	if err != nil {
		t.Fatal(err)
	}
	return at.UnixMilli()
}

func historicalBurndown(t *testing.T, s *Store, rangeName, zone string, coverage, now int64) burndownResponse {
	t.Helper()
	loc, err := time.LoadLocation(zone)
	if err != nil {
		t.Fatal(err)
	}
	tx, err := s.db.Begin()
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback()
	data, err := replayBurndown(context.Background(), tx, s.owner, rangeName, loc, coverage, now)
	if err != nil {
		t.Fatal(err)
	}
	return data
}

func TestBurndownRecurrenceRolloverAcrossDST(t *testing.T) {
	for _, c := range []struct{ name, start, next, first, second string }{
		{"spring", "2026-03-07", "2026-03-09", "2026-03-08T05:00:00Z", "2026-03-09T04:00:00Z"},
		{"fall", "2026-10-31", "2026-11-02", "2026-11-01T04:00:00Z", "2026-11-02T05:00:00Z"},
	} {
		t.Run(c.name, func(t *testing.T) {
			root, s := scopedFixture(t)
			id := createFixtureTask(t, s, map[string]any{"repeat": "daily", "completionWindow": true, "startDate": c.start})["id"]
			if _, err := s.Complete(map[string]any{"taskId": id, "dueDate": c.start, "date": c.start}); err != nil {
				t.Fatal(err)
			}
			createFixtureTask(t, s, map[string]any{"startDate": c.next})
			first, second := burndownInstant(t, c.first), burndownInstant(t, c.second)
			coverage := first - (4 * time.Hour).Milliseconds()
			// Move persisted messages from real writes to the controlled replay clock.
			if _, err := root.db.Exec("UPDATE burndown_events SET at=?", coverage); err != nil {
				t.Fatal(err)
			}
			got := historicalBurndown(t, s, "week", "America/New_York", coverage, second)
			want := []burndownPoint{{coverage, 0, "baseline"}, {first, 1, "opened"}, {second, 2, "opened"}}
			if !reflect.DeepEqual(got.Points, want) || got.From != second-(7*24*time.Hour).Milliseconds() {
				t.Fatalf("got %+v; want %v", got, want)
			}
			state, err := s.State(c.next)
			if err != nil {
				t.Fatal(err)
			}
			available := 0
			for _, row := range state["calendar"].([]map[string]any) {
				if row["completed"] == false {
					available++
				}
			}
			if got.Points[len(got.Points)-1].Available != available {
				t.Fatalf("Now differs from State calendar: %+v; %v", got, state["calendar"])
			}
		})
	}
}

func TestBurndownDayWhenLocalMidnightIsSkipped(t *testing.T) {
	_, s := scopedFixture(t)
	from := burndownInstant(t, "2018-11-04T03:00:00Z") // Sao Paulo goes from 23:59:59 to 01:00:00.
	now := from + (6 * time.Hour).Milliseconds()
	got := historicalBurndown(t, s, "day", "America/Sao_Paulo", from-(24*time.Hour).Milliseconds(), now)
	want := []burndownPoint{{from, 0, "baseline"}, {now, 0, "now"}}
	if got.From != from || !reflect.DeepEqual(got.Points, want) {
		t.Fatalf("got %+v; want %v", got, want)
	}
}

func TestBurndownMergesMidnightAndMutationsAtSameMillisecond(t *testing.T) {
	root, s := scopedFixture(t)
	// An explicit Mon/Wed series anchored on Sunday, plus a one-time opening.
	createFixtureTask(t, s, map[string]any{"repeat": "weekly", "weekdays": []int{1, 3}, "startDate": "2026-11-01"})
	createFixtureTask(t, s, map[string]any{"startDate": "2026-11-02"})
	id := createFixtureTask(t, s, map[string]any{"startDate": "2026-10-01"})["id"].(string)
	if err := s.Archive(id); err != nil {
		t.Fatal(err)
	}
	midnight := burndownInstant(t, "2026-11-02T00:00:00Z")
	now := midnight + 1
	coverage := burndownInstant(t, "2026-10-01T00:00:00Z")
	if _, err := root.db.Exec(`UPDATE burndown_events SET at=CASE WHEN reason='archived' THEN ? ELSE ? END`, midnight, coverage); err != nil {
		t.Fatal(err)
	}
	got := historicalBurndown(t, s, "week", "UTC", coverage, now)
	want := []burndownPoint{{got.From, 1, "baseline"}, {midnight, 2, "mixed"}, {now, 2, "now"}}
	if got.RecordedFrom != got.From || !reflect.DeepEqual(got.Points, want) {
		t.Fatalf("got %+v; want %v", got, want)
	}
	// A day requested exactly at midnight has one baseline with both changes.
	got = historicalBurndown(t, s, "day", "UTC", coverage, midnight)
	want = []burndownPoint{{midnight, 2, "baseline"}}
	if got.RecordedFrom != midnight || !reflect.DeepEqual(got.Points, want) {
		t.Fatalf("got %+v; want %v", got, want)
	}
}
