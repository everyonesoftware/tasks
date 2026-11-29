package server

import (
	"encoding/json"
	"fmt"
	"net/http"
	"reflect"
	"strings"
	"testing"
)

type weeklyTaskResponse struct {
	ID       string `json:"id"`
	Weekdays []int  `json:"weekdays"`
}

type weeklyStateResponse struct {
	Tasks []weeklyTaskResponse `json:"tasks"`
	Today []struct {
		ID        string `json:"occurrenceId"`
		Completed bool   `json:"completed"`
		Overdue   bool   `json:"overdue"`
	} `json:"today"`
	Upcoming []struct {
		ID string `json:"occurrenceId"`
	} `json:"upcoming"`
}

func weeklyRequest(t *testing.T, h http.Handler, token, method, path, body string, status int, result any) {
	t.Helper()
	w := httpRequest(t, h, method, path, body, token)
	if w.Code != status {
		t.Fatalf("%s %s: got %d, want %d: %s", method, path, w.Code, status, w.Body)
	}
	if result != nil {
		if err := json.Unmarshal(w.Body.Bytes(), result); err != nil {
			t.Fatal(err)
		}
	}
}

func weeklyLogin(t *testing.T, h http.Handler) string {
	t.Helper()
	var session struct {
		Token string `json:"token"`
	}
	weeklyRequest(t, h, "", "POST", "/api/auth/login", `{"username":"Fixture","password":"fixture-password"}`, 200, &session)
	return session.Token
}

func TestHTTPWeekdaysValidation(t *testing.T) {
	_, h := newHTTPFixture(t, Config{})
	token := weeklyLogin(t, h)
	var task weeklyTaskResponse
	weeklyRequest(t, h, token, "POST", "/api/tasks", `{"title":"Legacy","repeat":"weekly","startDate":"2026-01-08"}`, 201, &task)
	for _, tc := range []struct{ name, repeat, days string }{
		{"null", "weekly", `null`}, {"empty", "weekly", `[]`}, {"duplicate", "weekly", `[1,1]`},
		{"zero", "weekly", `[0]`}, {"eight", "weekly", `[8]`}, {"negative", "weekly", `[-1]`},
		{"fraction", "weekly", `[1.5]`}, {"decimal", "weekly", `[1.0]`}, {"exponent", "weekly", `[1e0]`},
		{"quoted", "weekly", `["1"]`}, {"boolean", "weekly", `[true]`}, {"null item", "weekly", `[null]`},
		{"scalar", "weekly", `1`}, {"object", "weekly", `{"0":1}`},
		{"once", "once", `[1]`}, {"daily", "daily", `[1]`}, {"monthly", "monthly", `[1]`},
		{"yearly", "yearly", `[1]`}, {"default once", "", `[1]`},
	} {
		t.Run(tc.name, func(t *testing.T) {
			body := fmt.Sprintf(`{"title":"Invalid","startDate":"2026-01-08","weekdays":%s`, tc.days)
			if tc.repeat != "" {
				body += fmt.Sprintf(`,"repeat":%q`, tc.repeat)
			}
			body += "}"
			for method, path := range map[string]string{"POST": "/api/tasks", "PUT": "/api/tasks/" + task.ID} {
				var response struct{ Error string }
				weeklyRequest(t, h, token, method, path, body, 400, &response)
				if !strings.Contains(response.Error, "weekdays") {
					t.Errorf("%s: expected a weekdays validation error, got %q", method, response.Error)
				}
			}
		})
	}
	var state struct{ Tasks []map[string]any }
	weeklyRequest(t, h, token, "GET", "/api/state?date=2026-01-08", "", 200, &state)
	if len(state.Tasks) != 1 || state.Tasks[0]["id"] != task.ID || state.Tasks[0]["title"] != "Legacy" {
		t.Fatalf("invalid request mutated tasks: %+v", state.Tasks)
	}
}

func TestHTTPLegacyWeeklyUpdatePreservesExplicitWeekdays(t *testing.T) {
	_, h := newHTTPFixture(t, Config{})
	token := weeklyLogin(t, h)
	var task weeklyTaskResponse
	weeklyRequest(t, h, token, "POST", "/api/tasks", `{"title":"Water","repeat":"weekly","startDate":"2026-01-08","weekdays":[5,1]}`, 201, &task)
	path := "/api/tasks/" + task.ID
	var edited weeklyTaskResponse
	weeklyRequest(t, h, token, "PUT", path, `{"title":"Water plants","repeat":"weekly","interval":3,"startDate":"2026-01-11"}`, 200, &edited)
	if !reflect.DeepEqual(edited, task) {
		t.Fatalf("omitted weekdays were not preserved: %+v", edited)
	}
	var state weeklyStateResponse
	weeklyRequest(t, h, token, "GET", "/api/state?date=2026-01-26", "", 200, &state)
	if !reflect.DeepEqual(state.Tasks, []weeklyTaskResponse{task}) || len(state.Today) != 1 || state.Today[0].ID != task.ID+"@2026-01-26" ||
		len(state.Upcoming) != 1 || state.Upcoming[0].ID != task.ID+"@2026-01-30" {
		t.Fatalf("preserved schedule did not use the edited anchor/interval: %+v", state)
	}
	for _, rule := range []string{"daily", "weekly"} {
		var response map[string]any
		body := fmt.Sprintf(`{"title":"Water plants","repeat":%q,"startDate":"2026-01-27"}`, rule)
		weeklyRequest(t, h, token, "PUT", path, body, 200, &response)
		if _, present := response["weekdays"]; present {
			t.Fatalf("%s: weekday selection survived leaving weekly: %+v", rule, response)
		}
	}
	var implicit weeklyStateResponse
	weeklyRequest(t, h, token, "GET", "/api/state?date=2026-01-27", "", 200, &implicit)
	if len(implicit.Tasks) != 1 || implicit.Tasks[0].Weekdays != nil || len(implicit.Today) != 1 || implicit.Today[0].ID != task.ID+"@2026-01-27" ||
		len(implicit.Upcoming) != 1 || implicit.Upcoming[0].ID != task.ID+"@2026-02-03" {
		t.Fatalf("returning to weekly without days did not use the implicit weekday: %+v", implicit)
	}
}

func TestHTTPWeekdaysCapabilityIsStateOnly(t *testing.T) {
	_, h := newHTTPFixture(t, Config{})
	token := weeklyLogin(t, h)
	var task map[string]any
	weeklyRequest(t, h, token, "POST", "/api/tasks", `{"title":"Water","repeat":"weekly","startDate":"2026-01-08","weekdays":[4,5]}`, 201, &task)
	if _, present := task["supportsWeekdays"]; present {
		t.Fatal("task response advertised a state-level capability")
	}
	checkState := func(method, route, body string) {
		t.Helper()
		var state struct {
			SupportsWeekdays bool
			Tasks            []map[string]any
			Today            []map[string]any
			Upcoming         []map[string]any
		}
		weeklyRequest(t, h, token, method, route, body, 200, &state)
		if !state.SupportsWeekdays || len(state.Tasks) != 1 || len(state.Today) != 1 || len(state.Upcoming) != 1 {
			t.Fatalf("missing capability or scheduled items: %+v", state)
		}
		if _, present := state.Tasks[0]["supportsWeekdays"]; present {
			t.Fatal("state task advertised a state-level capability")
		}
		for _, occurrence := range []map[string]any{state.Today[0], state.Upcoming[0]} {
			for _, field := range []string{"weekdays", "supportsWeekdays"} {
				if _, present := occurrence[field]; present {
					t.Errorf("occurrence unexpectedly contains %s: %+v", field, occurrence)
				}
			}
		}
	}
	checkState("GET", "/api/state?date=2026-01-08", "")
	body := fmt.Sprintf(`{"taskId":%q,"dueDate":"2026-01-08","date":"2026-01-08"}`, task["id"])
	checkState("POST", "/api/occurrences/complete", body)
	checkState("POST", "/api/occurrences/undo", body)
	var export map[string]any
	weeklyRequest(t, h, token, "GET", "/api/export", "", 200, &export)
	if _, present := export["supportsWeekdays"]; present {
		t.Fatal("export advertised a state-level capability")
	}
}

func TestHTTPWeekdaysNearDateLimits(t *testing.T) {
	_, h := newHTTPFixture(t, Config{})
	token := weeklyLogin(t, h)
	for _, tc := range []struct{ start, days, date, today, next string }{
		{"0001-01-01", `[1,7]`, "0001-01-01", "0001-01-01", "0001-01-07"},
		{"9999-12-31", `[1,5,6,7]`, "9999-12-30", "", "9999-12-31"},
		{"9999-12-31", `[1,5,6,7]`, "9999-12-31", "9999-12-31", ""},
		{"9999-12-31", `[1,6,7]`, "9999-12-31", "", ""},
	} {
		var task weeklyTaskResponse
		body := fmt.Sprintf(`{"title":"Boundary","repeat":"weekly","startDate":%q,"weekdays":%s}`, tc.start, tc.days)
		weeklyRequest(t, h, token, "POST", "/api/tasks", body, 201, &task)
		var state weeklyStateResponse
		weeklyRequest(t, h, token, "GET", "/api/state?date="+tc.date, "", 200, &state)
		if (tc.today == "" && len(state.Today) != 0) || (tc.today != "" && (len(state.Today) != 1 || state.Today[0].ID != task.ID+"@"+tc.today)) {
			t.Errorf("%+v today: %+v", tc, state.Today)
		}
		if (tc.next == "" && len(state.Upcoming) != 0) || (tc.next != "" && (len(state.Upcoming) != 1 || state.Upcoming[0].ID != task.ID+"@"+tc.next)) {
			t.Errorf("%+v upcoming: %+v", tc, state.Upcoming)
		}
		weeklyRequest(t, h, token, "DELETE", "/api/tasks/"+task.ID, "", 204, nil)
	}
}

func TestHTTPMultiWeekdaySchedule(t *testing.T) {
	s, h := newHTTPFixture(t, Config{})
	token := weeklyLogin(t, h)
	const input = `{"title":"Water","repeat":"weekly","interval":2,"startDate":"2026-01-08","weekdays":[5,1,3]}`
	var task weeklyTaskResponse
	weeklyRequest(t, h, token, "POST", "/api/tasks", input, 201, &task)
	if task.ID == "" || !reflect.DeepEqual(task.Weekdays, []int{1, 3, 5}) {
		t.Fatalf("create: %+v", task)
	}
	checkState := func(date, today, next string, overdue bool) {
		t.Helper()
		var state weeklyStateResponse
		weeklyRequest(t, h, token, "GET", "/api/state?date="+date, "", 200, &state)
		if !reflect.DeepEqual(state.Tasks, []weeklyTaskResponse{task}) {
			t.Fatalf("%s tasks: %+v", date, state.Tasks)
		}
		if (today == "" && len(state.Today) != 0) || (today != "" && (len(state.Today) != 1 || state.Today[0].ID != task.ID+"@"+today || state.Today[0].Overdue != overdue)) {
			t.Fatalf("%s today: %+v", date, state.Today)
		}
		if len(state.Upcoming) != 1 || state.Upcoming[0].ID != task.ID+"@"+next {
			t.Fatalf("%s upcoming: %+v", date, state.Upcoming)
		}
	}
	checkState("2026-01-07", "", "2026-01-09", false)
	checkState("2026-01-08", "", "2026-01-09", false)
	checkState("2026-01-14", "2026-01-09", "2026-01-19", true)
	checkState("2026-01-19", "2026-01-19", "2026-01-21", false)
	checkState("2026-01-21", "2026-01-21", "2026-01-23", false)
	checkState("2026-01-23", "2026-01-23", "2026-02-02", false)

	mutation := func(route, due, date string, status int, result any) {
		t.Helper()
		weeklyRequest(t, h, token, "POST", "/api/occurrences/"+route,
			fmt.Sprintf(`{"taskId":%q,"dueDate":%q,"date":%q}`, task.ID, due, date), status, result)
	}
	for _, due := range []string{"2026-01-07", "2026-01-14", "2026-01-20", "2026-01-23"} {
		mutation("complete", due, "2026-01-21", 400, nil)
		mutation("undo", due, "2026-01-21", 400, nil)
	}
	// A selected day superseded by the next selected day can be completed late.
	var state weeklyStateResponse
	mutation("complete", "2026-01-19", "2026-01-21", 200, &state)
	if len(state.Today) != 2 || state.Today[0].ID != task.ID+"@2026-01-21" || state.Today[1].ID != task.ID+"@2026-01-19" || !state.Today[1].Completed || !state.Today[1].Overdue {
		t.Fatalf("after late completion: %+v", state.Today)
	}
	mutation("undo", "2026-01-19", "2026-01-21", 200, &state)
	if len(state.Today) != 1 || state.Today[0].ID != task.ID+"@2026-01-21" || state.Today[0].Completed {
		t.Fatalf("after undo: %+v", state.Today)
	}
	mutation("complete", "2026-01-21", "2026-01-21", 200, &state)
	if len(state.Today) != 1 || !state.Today[0].Completed {
		t.Fatalf("after completion: %+v", state.Today)
	}

	// Both schedule and session survive reopening the same SQLite database.
	if err := s.Close(); err != nil {
		t.Fatal(err)
	}
	reopened, err := Open(s.Path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { reopened.Close() })
	h, err = NewHandler(reopened, Config{Host: "127.0.0.1"})
	if err != nil {
		t.Fatal(err)
	}
	checkState("2026-01-21", "2026-01-21", "2026-01-23", false)

	path := "/api/tasks/" + task.ID
	var edited weeklyTaskResponse
	weeklyRequest(t, h, token, "PUT", path, `{"title":"Water","repeat":"weekly","interval":2,"startDate":"2026-01-08","weekdays":[2,4]}`, 200, &edited)
	if edited.ID != task.ID || !reflect.DeepEqual(edited.Weekdays, []int{2, 4}) {
		t.Fatalf("edit: %+v", edited)
	}
	task = edited
	checkState("2026-01-21", "2026-01-20", "2026-01-22", true)
	weeklyRequest(t, h, token, "DELETE", path, "", 204, nil)
	var export struct {
		Tasks []struct {
			weeklyTaskResponse
			Archived int `json:"archived"`
		} `json:"tasks"`
		Completions []struct {
			TaskID  string `json:"taskId"`
			DueDate string `json:"dueDate"`
		} `json:"completions"`
	}
	weeklyRequest(t, h, token, "GET", "/api/export", "", 200, &export)
	if len(export.Tasks) != 1 || !reflect.DeepEqual(export.Tasks[0].weeklyTaskResponse, edited) || export.Tasks[0].Archived != 1 || len(export.Completions) != 1 || export.Completions[0].TaskID != task.ID || export.Completions[0].DueDate != "2026-01-21" {
		t.Fatalf("export: %+v", export)
	}
	if _, err := reopened.CreateUser("Other", "other-password"); err != nil {
		t.Fatal(err)
	}
	other, err := reopened.Login("Other", "other-password")
	if err != nil {
		t.Fatal(err)
	}
	w := httpRequest(t, h, "GET", "/api/export", "", other["token"].(string))
	if w.Code != 200 || strings.Contains(w.Body.String(), task.ID) {
		t.Fatalf("cross-owner export: %d %s", w.Code, w.Body)
	}
}
