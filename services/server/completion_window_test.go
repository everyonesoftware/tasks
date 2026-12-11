package server

import (
	"reflect"
	"testing"
)

func TestYearlyCompletionWindowEditAndReset(t *testing.T) {
	_, s := scopedFixture(t)
	input := map[string]any{"title": "Annual", "repeat": "yearly", "startDate": "2026-01-01", "completionWindow": true}
	task := createFixtureTask(t, s, input)
	id := task["id"].(string)
	delete(input, "completionWindow")
	input["title"] = "Edited"
	if edited, err := s.Update(id, input); err != nil || edited["completionWindow"] != true {
		t.Fatalf("yearly window lost on edit: %v, %v", edited, err)
	}
	for _, dates := range [][3]string{{"2026-12-31", "2026-01-01", "2027-01-01"}, {"2027-01-01", "2027-01-01", "2028-01-01"}} {
		state, err := s.State(dates[0])
		if err != nil {
			t.Fatal(err)
		}
		rows := state["calendar"].([]map[string]any)
		if state["supportsYearlyCompletionWindows"] != true || len(rows) != 1 || rows[0]["dueDate"] != dates[1] || rows[0]["deadline"] != dates[2] || rows[0]["overdue"] != false {
			t.Fatalf("calendar on %s = %v", dates[0], rows)
		}
	}
	_, err := s.Complete(map[string]any{"taskId": id, "dueDate": "2026-01-01", "date": "2027-01-01"})
	wantStatus(t, err, 400)
}

func TestSwitchToYearlyRequiresExplicitCompletionWindow(t *testing.T) {
	_, s := scopedFixture(t)
	input := map[string]any{"title": "Monthly", "repeat": "monthly", "startDate": "2026-01-01", "completionWindow": true}
	id := createFixtureTask(t, s, input)["id"].(string)
	delete(input, "completionWindow")
	input["repeat"] = "yearly"
	if edited, err := s.Update(id, input); err != nil || edited["repeat"] != "yearly" || edited["completionWindow"] != nil {
		t.Fatalf("omitting completionWindow when switching to yearly must leave a fixed due date: %v, %v", edited, err)
	}
	input["repeat"], input["completionWindow"] = "monthly", true
	if _, err := s.Update(id, input); err != nil {
		t.Fatal(err)
	}
	input["repeat"] = "yearly"
	if edited, err := s.Update(id, input); err != nil || edited["completionWindow"] != true {
		t.Fatalf("explicit opt-in when switching to yearly must enable the window: %v, %v", edited, err)
	}
}

func TestCompletionWindowsSortByResetNotOpeningDate(t *testing.T) {
	_, s := scopedFixture(t)
	for _, input := range []map[string]any{
		{"title": "Monthly", "repeat": "monthly", "startDate": "2026-01-31", "completionWindow": true},
		{"title": "Weekly", "repeat": "weekly", "startDate": "2026-02-23", "completionWindow": true},
		{"title": "Daily", "repeat": "daily", "startDate": "2026-02-01", "completionWindow": true},
		{"title": "Fixed", "startDate": "2026-02-28"},
	} {
		createFixtureTask(t, s, input)
	}
	state, err := s.State("2026-02-28")
	if err != nil {
		t.Fatal(err)
	}
	if state["supportsCompletionWindows"] != true {
		t.Fatal("completion windows not advertised")
	}
	var got []any
	for _, row := range state["today"].([]map[string]any) {
		got = append(got, row["title"], row["deadline"], row["overdue"])
	}
	want := []any{"Fixed", nil, false, "Daily", "2026-03-01", false, "Weekly", "2026-03-02", false, "Monthly", "2026-03-31", false}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("Today = %v, want %v", got, want)
	}
}

func TestCompletionWindowCompleteUndoAndReset(t *testing.T) {
	_, s := scopedFixture(t)
	task := createFixtureTask(t, s, map[string]any{"title": "Weekly", "repeat": "weekly", "startDate": "2026-02-23", "completionWindow": true})
	check := func(date, opening, deadline string, completed bool) {
		t.Helper()
		state, err := s.State(date)
		if err != nil {
			t.Fatal(err)
		}
		rows := state["today"].([]map[string]any)
		if len(rows) != 1 || rows[0]["dueDate"] != opening || rows[0]["deadline"] != deadline || rows[0]["completed"] != completed {
			t.Fatalf("Today on %s = %v", date, rows)
		}
	}
	body := map[string]any{"taskId": task["id"], "dueDate": "2026-02-23", "date": "2026-02-26"}
	if _, err := s.Complete(body); err != nil {
		t.Fatal(err)
	}
	check("2026-02-26", "2026-02-23", "2026-03-02", true)
	if _, err := s.Undo(body); err != nil {
		t.Fatal(err)
	}
	check("2026-02-26", "2026-02-23", "2026-03-02", false)
	if _, err := s.Complete(body); err != nil {
		t.Fatal(err)
	}
	state, err := s.State("2026-02-27")
	if err != nil || len(state["today"].([]map[string]any)) != 0 {
		t.Fatalf("completed task resurfaced: %v, %v", state, err)
	}
	check("2026-03-02", "2026-03-02", "2026-03-09", false)
	body["date"] = "2026-03-02"
	_, err = s.Complete(body)
	wantStatus(t, err, 400)
	_, err = s.Undo(body)
	wantStatus(t, err, 400)
	export, err := s.Export()
	if err != nil || len(export["completions"].([]map[string]any)) != 1 {
		t.Fatalf("completion history did not survive reset: %v, %v", export, err)
	}
}

func TestCompletionWindowOptInPreservesTodaysEarlierCompletion(t *testing.T) {
	_, s := scopedFixture(t)
	input := map[string]any{"title": "Daily", "repeat": "daily", "startDate": "2026-11-13"}
	task := createFixtureTask(t, s, input)
	body := map[string]any{"taskId": task["id"], "dueDate": "2026-11-13", "date": "2026-11-14"}
	if _, err := s.Complete(body); err != nil {
		t.Fatal(err)
	}
	input["completionWindow"] = true
	if _, err := s.Update(task["id"].(string), input); err != nil {
		t.Fatal(err)
	}
	state, err := s.State("2026-11-14")
	if err != nil {
		t.Fatal(err)
	}
	rows := state["today"].([]map[string]any)
	if len(rows) != 2 || rows[0]["completed"] != false || rows[1]["completed"] != true || rows[1]["deadline"] != "2026-11-14" {
		t.Fatalf("Today = %v", rows)
	}
	if !reflect.DeepEqual(state["progress"], map[string]any{"completed": 1, "total": 2}) {
		t.Fatal(state["progress"])
	}
	_, err = s.Undo(body)
	wantStatus(t, err, 400)
}

func TestCompletionWindowEditsPreserveModeUnlessExplicitlyChanged(t *testing.T) {
	_, s := scopedFixture(t)
	input := map[string]any{"title": "Weekly", "repeat": "weekly", "startDate": "2026-02-23", "completionWindow": true}
	task := createFixtureTask(t, s, input)
	id := task["id"].(string)
	delete(input, "completionWindow")
	input["title"] = "Edited by older client"
	if edited, err := s.Update(id, input); err != nil || edited["completionWindow"] != true {
		t.Fatalf("lost mode: %v, %v", edited, err)
	}
	input["completionWindow"] = false
	if edited, err := s.Update(id, input); err != nil || edited["completionWindow"] != nil {
		t.Fatalf("did not clear mode: %v, %v", edited, err)
	}
	for _, value := range []any{"true", nil, 1} {
		input["completionWindow"] = value
		_, err := s.Update(id, input)
		wantStatus(t, err, 400)
	}
	input["repeat"], input["completionWindow"] = "once", true
	_, err := s.Update(id, input)
	wantStatus(t, err, 400)
}
