package server

import (
	"encoding/json"
	"fmt"
	"net/http"
	"reflect"
	"testing"
	"time"
)

func TestBurndownReplaysMutationsAfterRestart(t *testing.T) {
	s, h := newHTTPFixture(t, Config{})
	login, err := s.Login("Fixture", "fixture-password")
	if err != nil {
		t.Fatal(err)
	}
	token := login["token"].(string)
	mutate := func(method, path, body string, status int) map[string]any {
		t.Helper()
		waitBurndownTick(t, s)
		w := httpRequest(t, h, method, path, body, token)
		if w.Code != status {
			t.Fatalf("%s %s: %d %s", method, path, w.Code, w.Body)
		}
		var data map[string]any
		if w.Body.Len() != 0 {
			if err := json.Unmarshal(w.Body.Bytes(), &data); err != nil {
				t.Fatal(err)
			}
		}
		return data
	}
	// Use a fixed-offset zone with noon local time when the test begins to
	// avoid racing a UTC date rollover in otherwise wall-clock-backed writes.
	zone := "UTC"
	if hour := time.Now().UTC().Hour(); hour < 6 || hour > 18 {
		zone = "Etc%2FGMT%2B12"
	}
	loc := time.UTC
	if zone != "UTC" {
		loc = time.FixedZone("UTC-12", -12*60*60)
	}
	today := time.Now().In(loc).Format("2006-01-02")
	id := mutate("POST", "/api/tasks", `{"title":"Private repeat","startDate":"2000-01-01","repeat":"daily"}`, 201)["id"].(string)
	complete := fmt.Sprintf(`{"taskId":%q,"dueDate":%q,"date":%q}`, id, today, today)
	prior := fmt.Sprintf(`{"taskId":%q,"dueDate":"2000-01-01","date":%q}`, id, today)
	mutate("POST", "/api/occurrences/complete", prior, 200) // Superseded; no point.
	mutate("POST", "/api/occurrences/complete", complete, 200)
	mutate("POST", "/api/occurrences/complete", complete, 200) // Idempotent.
	mutate("POST", "/api/occurrences/undo", complete, 200)
	mutate("POST", "/api/occurrences/undo", complete, 200) // Idempotent.
	mutate("PUT", "/api/tasks/"+id, `{"title":"Private future","startDate":"9999-01-01"}`, 200)
	mutate("PUT", "/api/tasks/"+id, `{"title":"Private open","startDate":"2000-01-02"}`, 200)
	mutate("DELETE", "/api/tasks/"+id, "", 204)
	mutate("DELETE", "/api/tasks/"+id, "", 204) // Idempotent.
	waitBurndownTick(t, s)
	if err := s.Close(); err != nil {
		t.Fatal(err)
	}
	s, err = Open(s.Path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	h, err = NewHandler(s, Config{Host: "127.0.0.1"})
	if err != nil {
		t.Fatal(err)
	}
	got := getBurndown(t, h, "/api/burndown?range=week&zone="+zone, token)
	assertBurndownSeries(t, got, []string{"baseline", "opened", "completed", "reopened", "schedule", "schedule", "archived", "now"}, []int{0, 1, 0, 1, 0, 1, 0, 0})
}

func waitBurndownTick(t *testing.T, s *Store) {
	t.Helper()
	ms := func() int64 {
		var v int64
		if err := s.db.QueryRow(`SELECT CAST(round(unixepoch('subsec')*1000) AS INTEGER)`).Scan(&v); err != nil {
			t.Fatal(err)
		}
		return v
	}
	start := ms()
	deadline := time.Now().Add(time.Second)
	for ms() <= start {
		if time.Now().After(deadline) {
			t.Fatal("database clock did not advance")
		}
		time.Sleep(time.Millisecond)
	}
}

func getBurndown(t *testing.T, h http.Handler, path, token string) burndownWire {
	t.Helper()
	w := httpRequest(t, h, "GET", path, "", token)
	if w.Code != 200 {
		t.Fatalf("GET: %d %s", w.Code, w.Body)
	}
	var got burndownWire
	if err := json.Unmarshal(w.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	return got
}

func assertBurndownSeries(t *testing.T, got burndownWire, wantReasons []string, wantCounts []int) {
	t.Helper()
	var counts []int
	var reasons []string
	for i, p := range got.Points {
		if p.Available < 0 || i > 0 && p.At <= got.Points[i-1].At {
			t.Fatalf("invalid points: %+v", got)
		}
		counts = append(counts, p.Available)
		reasons = append(reasons, p.Reason)
	}
	if !reflect.DeepEqual(reasons, wantReasons) || !reflect.DeepEqual(counts, wantCounts) {
		t.Fatalf("reasons %v, counts %v; want %v, %v", reasons, counts, wantReasons, wantCounts)
	}
}
