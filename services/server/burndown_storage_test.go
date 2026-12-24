package server

import (
	"database/sql"
	"path/filepath"
	"reflect"
	"testing"
	"time"
)

func TestBurndownLegacyBaselineAndExplicitAdoption(t *testing.T) {
	path := filepath.Join(t.TempDir(), "legacy.sqlite3")
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	_, err = db.Exec(authSchema + taskSchema + `
ALTER TABLE tasks ADD COLUMN ownerId TEXT REFERENCES users(id);
INSERT INTO users VALUES('alice','Alice',X'00',X'00',1),('bob','Bob',X'00',X'00',1);
INSERT INTO tasks VALUES
('current','Private','','Personal','once',1,'2000-01-01',0,'2000-01-01T00:00:00Z',0,'alice'),
('finished','Private','','Personal','once',1,'2000-01-01',0,'2000-01-01T00:00:00Z',0,'alice'),
('archive','Private','','Personal','once',1,'2000-01-01',0,'2000-01-01T00:00:00Z',1,'alice'),
('adopt','Private','','Personal','once',1,'2000-01-01',0,'2000-01-01T00:00:00Z',0,NULL),
('adopt-finished','Private','','Personal','once',1,'2000-01-01',0,'2000-01-01T00:00:00Z',0,NULL);
INSERT INTO completions VALUES
('finished','2000-01-01','2000-01-01','2000-01-01T01:00:00Z'),
('adopt-finished','2000-01-01','2000-01-01','2000-01-01T01:00:00Z');`)
	db.Close()
	if err != nil {
		t.Fatal(err)
	}
	before := time.Now().UnixMilli()
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	a, err := s.ForUser("alice")
	if err != nil {
		t.Fatal(err)
	}
	b, err := s.ForUser("bob")
	if err != nil {
		t.Fatal(err)
	}
	waitBurndownTick(t, s)
	initial, err := a.burndown(t.Context(), "range=week&zone=UTC")
	if err != nil {
		t.Fatal(err)
	}
	if initial.RecordedFrom < before-20 || initial.From >= initial.RecordedFrom || !reflect.DeepEqual(initial.Points, []burndownPoint{{initial.RecordedFrom, 1, "baseline"}, {initial.To, 1, "now"}}) {
		t.Fatalf("fabricated or incorrect baseline: %+v", initial)
	}
	if n, err := s.AdoptLegacy("Alice"); n != 2 || err != nil {
		t.Fatalf("adopt: %d %v", n, err)
	}
	waitBurndownTick(t, s)
	// query_only proves the endpoint cannot rely on request-time snapshots or writes.
	if _, err := s.db.Exec("PRAGMA query_only=ON"); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		store   *Store
		reasons []string
		counts  []int
	}{
		{a, []string{"baseline", "opened", "now"}, []int{1, 2, 2}},
		{b, []string{"baseline", "now"}, []int{0, 0}},
	} {
		got, err := tc.store.burndown(t.Context(), "range=week&zone=UTC")
		if err != nil {
			t.Fatal(err)
		}
		if got.RecordedFrom != initial.RecordedFrom {
			t.Fatalf("baseline moved: %+v", got)
		}
		assertBurndownSeries(t, asBurndownWire(got), tc.reasons, tc.counts)
	}
}

func TestBurndownCaptureFailureRollsBackMutations(t *testing.T) {
	s, h := newHTTPFixture(t, Config{})
	login, err := s.Login("Fixture", "fixture-password")
	if err != nil {
		t.Fatal(err)
	}
	token := login["token"].(string)
	w := httpRequest(t, h, "POST", "/api/tasks", `{"title":"Original","startDate":"2000-01-01"}`, token)
	if w.Code != 201 {
		t.Fatalf("create: %d %s", w.Code, w.Body)
	}
	var id string
	if err := s.db.QueryRow("SELECT id FROM tasks").Scan(&id); err != nil {
		t.Fatal(err)
	}
	if _, err := s.db.Exec(`CREATE TRIGGER fail_capture BEFORE INSERT ON burndown_events BEGIN SELECT RAISE(ABORT,'fixture disk failure'); END;`); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct{ method, path, body string }{
		{"POST", "/api/tasks", `{"title":"New","startDate":"2000-01-01"}`},
		{"POST", "/api/occurrences/complete", `{"taskId":"` + id + `","date":"2000-01-01","dueDate":"2000-01-01"}`},
		{"PUT", "/api/tasks/" + id, `{"title":"Changed","startDate":"9999-01-01"}`},
		{"DELETE", "/api/tasks/" + id, ""},
	} {
		w := httpRequest(t, h, tc.method, tc.path, tc.body, token)
		if w.Code != 500 || w.Body.String() != `{"error":"Internal server error"}` {
			t.Fatalf("failed %s %s: %d %s", tc.method, tc.path, w.Code, w.Body)
		}
	}
	var tasks, completions int
	var title, start string
	if err := s.db.QueryRow("SELECT (SELECT count(*) FROM tasks),(SELECT count(*) FROM completions),title,startDate FROM tasks WHERE id=? AND archived=0", id).Scan(&tasks, &completions, &title, &start); err != nil {
		t.Fatal(err)
	}
	if tasks != 1 || completions != 0 || title != "Original" || start != "2000-01-01" {
		t.Fatalf("partial writes: %d tasks, %d completions, %q %q", tasks, completions, title, start)
	}
	got := getBurndown(t, h, burndownWeek, token)
	if last := got.Points[len(got.Points)-1]; last.At != got.To || last.Available != 1 {
		t.Fatalf("current: %+v", got)
	}
	for _, p := range got.Points {
		if p.Reason != "baseline" && p.Reason != "opened" && p.Reason != "now" {
			t.Fatalf("failed mutation left a change: %+v", got)
		}
	}
}

func asBurndownWire(data burndownResponse) burndownWire {
	out := burndownWire{From: data.From, To: data.To, RecordedFrom: data.RecordedFrom}
	for _, p := range data.Points {
		out.Points = append(out.Points, burndownWirePoint(p))
	}
	return out
}

func TestBurndownInvalidStoredScheduleIsRetryableError(t *testing.T) {
	s, h := newHTTPFixture(t, Config{})
	login, err := s.Login("Fixture", "fixture-password")
	if err != nil {
		t.Fatal(err)
	}
	token := login["token"].(string)
	w := httpRequest(t, h, "POST", "/api/tasks", `{"title":"Original","startDate":"2000-01-01"}`, token)
	if w.Code != 201 {
		t.Fatalf("create: %d %s", w.Code, w.Body)
	}
	if _, err := s.db.Exec(`UPDATE burndown_events SET startDate='corrupt schedule'`); err != nil {
		t.Fatal(err)
	}
	w = httpRequest(t, h, "GET", burndownWeek, "", token)
	if w.Code != 500 || w.Body.String() != `{"error":"Internal server error"}` {
		t.Fatalf("corrupt ledger: %d %s", w.Code, w.Body)
	}
}
