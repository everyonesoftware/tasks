package server

import (
	"fmt"
	"testing"
)

func TestCalendarKeepsCompletedCurrentWindowsWithoutChangingLegacyToday(t *testing.T) {
	_, s := scopedFixture(t)
	weekly := createFixtureTask(t, s, map[string]any{"title": "Weekly", "repeat": "weekly", "startDate": "2026-12-07", "completionWindow": true})
	createFixtureTask(t, s, map[string]any{"title": "Monthly", "repeat": "monthly", "startDate": "2026-12-01", "completionWindow": true})
	createFixtureTask(t, s, map[string]any{"title": "Future", "startDate": "2026-12-11"})
	createFixtureTask(t, s, map[string]any{"title": "Fixed", "startDate": "2026-12-09"})
	body := map[string]any{"taskId": weekly["id"], "dueDate": "2026-12-07", "date": "2026-12-08"}
	if _, err := s.Complete(body); err != nil {
		t.Fatal(err)
	}
	state, err := s.State("2026-12-09")
	if err != nil {
		t.Fatal(err)
	}
	rows, ok := state["calendar"].([]map[string]any)
	if !ok || len(rows) != 3 {
		t.Fatalf("calendar must contain only the three current occurrences: %v", state["calendar"])
	}
	if rows[0]["title"] != "Fixed" || rows[1]["dueDate"] != "2026-12-07" || rows[1]["deadline"] != "2026-12-14" || rows[1]["completed"] != true || rows[2]["deadline"] != "2027-01-01" {
		t.Fatalf("calendar order or current windows are incorrect: %v", rows)
	}
	if legacy := state["today"].([]map[string]any); len(legacy) != 2 {
		t.Fatalf("legacy Today must still omit yesterday's completed window: %v", legacy)
	}
	body["date"] = "2026-12-09"
	state, err = s.Undo(body)
	if err != nil || state["calendar"].([]map[string]any)[1]["completed"] != false {
		t.Fatalf("undo should update the exact cohort row: %v, %v", state, err)
	}
	state, err = s.State("2026-12-14")
	if err != nil {
		t.Fatal(err)
	}
	var found bool
	for _, row := range state["calendar"].([]map[string]any) {
		if row["taskId"] == weekly["id"] {
			found = row["dueDate"] == "2026-12-14" && row["completed"] == false
		}
	}
	if !found {
		t.Fatalf("expired cycle must not displace the new cycle: %v", state["calendar"])
	}
}

func TestHTTPCalendarIsAccountScopedAndIncludedAfterCompletion(t *testing.T) {
	s, h := newHTTPFixture(t, Config{})
	owner := weeklyLogin(t, h)
	var task struct{ ID string }
	weeklyRequest(t, h, owner, "POST", "/api/tasks", `{"title":"Clean p-traps","repeat":"weekly","startDate":"2026-12-07","completionWindow":true}`, 201, &task)
	var state struct {
		Calendar []struct {
			OccurrenceID string
			Completed    bool
		}
	}
	weeklyRequest(t, h, owner, "POST", "/api/occurrences/complete", fmt.Sprintf(`{"taskId":%q,"dueDate":"2026-12-07","date":"2026-12-09"}`, task.ID), 200, &state)
	if len(state.Calendar) != 1 || state.Calendar[0].OccurrenceID != task.ID+"@2026-12-07" || !state.Calendar[0].Completed {
		t.Fatalf("completion did not return a confirmed calendar row: %+v", state.Calendar)
	}
	if _, err := s.CreateUser("Other", "other-fixture-password"); err != nil {
		t.Fatal(err)
	}
	var session struct{ Token string }
	weeklyRequest(t, h, "", "POST", "/api/auth/login", `{"username":"Other","password":"other-fixture-password"}`, 200, &session)
	weeklyRequest(t, h, session.Token, "GET", "/api/state?date=2026-12-09", "", 200, &state)
	if state.Calendar == nil || len(state.Calendar) != 0 {
		t.Fatalf("expected an empty calendar for the other account: %+v", state.Calendar)
	}
	weeklyRequest(t, h, "", "GET", "/api/state?date=2026-12-09", "", 401, nil)
}
