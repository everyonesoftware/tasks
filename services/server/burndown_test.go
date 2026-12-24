package server

import (
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

const burndownWeek = "/api/burndown?range=week&zone=UTC"

type burndownWirePoint struct {
	At        int64
	Available int
	Reason    string
}

type burndownWire struct {
	From, To, RecordedFrom int64
	Points                 []burndownWirePoint
}

func TestBurndownHTTP(t *testing.T) {
	s, h := newHTTPFixture(t, Config{})
	if w := httpRequest(t, h, "GET", burndownWeek, "", ""); w.Code != 401 || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("anonymous: %d %s", w.Code, w.Body)
	}
	login, err := s.Login("Fixture", "fixture-password")
	if err != nil {
		t.Fatal(err)
	}
	token := login["token"].(string)
	for _, q := range []string{"", "?range=day", "?zone=UTC", "?range=month&zone=UTC", "?range=day&range=week&zone=UTC", "?range=day&zone=UTC&zone=UTC", "?range=day&zone=Local", "?range=day&zone=Invalid%2FZone", "?range=day&zone=%ZZ", "?range=week&zone=UTC&date=2026-01-01"} {
		if w := httpRequest(t, h, "GET", "/api/burndown"+q, "", token); w.Code != 400 {
			t.Errorf("query %q: %d %s", q, w.Code, w.Body)
		}
	}
	if w := httpRequest(t, h, "POST", "/api/tasks", `{"title":"Private test task","startDate":"2000-01-01"}`, token); w.Code != 201 {
		t.Fatalf("create: %d %s", w.Code, w.Body)
	}
	w := httpRequest(t, h, "GET", burndownWeek, "", token)
	if w.Code != 200 || w.Header().Get("Cache-Control") != "no-store" || strings.Contains(w.Body.String(), "Private") {
		t.Fatalf("GET: %d %s", w.Code, w.Body)
	}
	var got burndownWire
	if err := json.Unmarshal(w.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if got.To-got.From != (7*24*time.Hour).Milliseconds() || got.RecordedFrom < got.From || len(got.Points) == 0 || got.Points[0].At != got.RecordedFrom || got.Points[0].Reason != "baseline" {
		t.Fatalf("bounds/baseline: %+v", got)
	}
	if last := got.Points[len(got.Points)-1]; last.At != got.To || last.Available != 1 {
		t.Fatalf("current: %+v", got)
	}
	if w := httpRequest(t, h, "HEAD", burndownWeek, "", token); w.Code != 200 || w.Body.Len() != 0 || w.Header().Get("Cache-Control") != "no-store" || w.Header().Get("Content-Length") == "0" {
		t.Fatalf("HEAD: %d %v %s", w.Code, w.Header(), w.Body)
	}
	if _, err := s.CreateUser("Other", "fixture-password"); err != nil {
		t.Fatal(err)
	}
	auth := httpRequest(t, h, "POST", "/api/auth/login", `{"username":"Other","password":"fixture-password"}`, "")
	if auth.Code != 200 || len(auth.Result().Cookies()) != 1 {
		t.Fatalf("login status: %d", auth.Code)
	}
	r := httptest.NewRequest("GET", "http://localhost"+burndownWeek, nil)
	r.RemoteAddr = "127.0.0.1:123"
	r.AddCookie(auth.Result().Cookies()[0])
	w = httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 200 {
		t.Fatalf("cookie read: %d %s", w.Code, w.Body)
	}
	dec := json.NewDecoder(w.Body)
	dec.DisallowUnknownFields()
	if err := dec.Decode(&got); err != nil {
		t.Fatal(err)
	}
	for _, p := range got.Points {
		if p.Available != 0 || p.Reason != "baseline" && p.Reason != "now" {
			t.Fatalf("other account saw private history: %+v", got)
		}
	}
}
