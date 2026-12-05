package server

import (
	"database/sql"
	"path/filepath"
	"reflect"
	"testing"
)

func TestWeekdaysMigrationPreservesLegacyWeeklySchedule(t *testing.T) {
	path := filepath.Join(t.TempDir(), "daymark.sqlite3")
	db, err := sql.Open("sqlite", path)
	if err != nil {
		t.Fatal(err)
	}
	// The immediately preceding schema already supported owned tasks, but had no weekdays column.
	_, err = db.Exec(authSchema + taskSchema + `
ALTER TABLE tasks ADD COLUMN ownerId TEXT REFERENCES users(id);
INSERT INTO users VALUES('owner','Fixture',X'00',X'00',1);
INSERT INTO tasks(id,title,notes,category,repeat,interval,startDate,priority,createdAt,ownerId)
VALUES('legacy','Legacy Thursday','notes','Personal','weekly',2,'2026-01-08',1,'2026-01-01T00:00:00Z','owner');
INSERT INTO completions VALUES('legacy','2026-01-08','2026-01-08','2026-01-08T01:00:00Z');`)
	db.Close()
	if err != nil {
		t.Fatal(err)
	}
	s, err := Open(path)
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	owned, err := s.ForUser("owner")
	if err != nil {
		t.Fatal(err)
	}
	state, err := owned.State("2026-01-08")
	if err != nil {
		t.Fatal(err)
	}
	tasks := state["tasks"].([]map[string]any)
	if len(tasks) != 1 || tasks[0]["id"] != "legacy" || tasks[0]["notes"] != "notes" {
		t.Fatalf("migrated tasks: %v", tasks)
	}
	if _, present := tasks[0]["weekdays"]; present {
		t.Fatalf("legacy task must omit explicit weekdays: %v", tasks[0])
	}
	if _, present := tasks[0]["completionWindow"]; present {
		t.Fatalf("migration must not infer a completion window: %v", tasks[0])
	}
	today, upcoming := state["today"].([]map[string]any), state["upcoming"].([]map[string]any)
	if len(today) != 1 || today[0]["occurrenceId"] != "legacy@2026-01-08" || today[0]["completed"] != true ||
		len(upcoming) != 1 || upcoming[0]["occurrenceId"] != "legacy@2026-01-22" {
		t.Fatalf("migrated schedule: today %v, upcoming %v", today, upcoming)
	}
	_, err = owned.Update("legacy", map[string]any{"title": "Legacy Thursday", "repeat": "weekly", "interval": 2, "startDate": "2026-01-08", "weekdays": []int{5, 2}})
	if err != nil {
		t.Fatal(err)
	}
	exported, err := owned.Export()
	if err != nil {
		t.Fatal(err)
	}
	tasks = exported["tasks"].([]map[string]any)
	history := exported["completions"].([]map[string]any)
	if len(tasks) != 1 || !reflect.DeepEqual(tasks[0]["weekdays"], []int{2, 5}) ||
		len(history) != 1 || history[0]["taskId"] != "legacy" || history[0]["dueDate"] != "2026-01-08" {
		t.Fatalf("migrated export: %v", exported)
	}
}

func TestWeekdaysMigrationEnforcesNonweeklyMask(t *testing.T) {
	for _, tc := range []struct {
		name       string
		migrate    bool
		write      string
		wantBefore int
	}{
		{
			name:    "older server changes weekly to daily",
			migrate: true,
			// Same UPDATE shape as the pre-weekdays Store.Update: no weekdayMask assignment.
			write: `UPDATE tasks SET title='Edited',notes='notes',category='Personal',repeat='daily',interval=1,startDate='2026-01-08',priority=1
			        WHERE id='edited' AND ownerId='owner' AND archived=0`,
		},
		{
			name:       "repair an already inconsistent database",
			write:      `UPDATE tasks SET repeat='daily' WHERE id IN ('edited','archived')`,
			wantBefore: 8,
		},
		{
			name:    "normalize a nonweekly insert",
			migrate: true,
			write: `DELETE FROM tasks WHERE id='edited';
			          INSERT INTO tasks(id,title,notes,category,repeat,interval,startDate,priority,createdAt,ownerId,weekdayMask)
			          VALUES('edited','Edited','notes','Personal','daily',1,'2026-01-08',1,'2026-01-01T00:00:00Z','owner',8)`,
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "daymark.sqlite3")
			db, err := sql.Open("sqlite", path)
			if err != nil {
				t.Fatal(err)
			}
			defer db.Close()
			// Model a database from the weekdays migration before mask normalization existed.
			_, err = db.Exec(authSchema + taskSchema + `
ALTER TABLE tasks ADD COLUMN ownerId TEXT REFERENCES users(id);
ALTER TABLE tasks ADD COLUMN weekdayMask INTEGER NOT NULL DEFAULT 0 CHECK(weekdayMask BETWEEN 0 AND 127);
INSERT INTO users VALUES('owner','Fixture',X'00',X'00',1);
INSERT INTO tasks(id,title,notes,category,repeat,interval,startDate,priority,createdAt,ownerId,weekdayMask,archived) VALUES
('edited','Edited','notes','Personal','weekly',1,'2026-01-08',1,'2026-01-01T00:00:00Z','owner',8,0),
('archived','Archived','notes','Personal','weekly',1,'2026-01-08',1,'2026-01-01T00:00:00Z','owner',8,1),
('weekly','Weekly','notes','Personal','weekly',2,'2026-01-08',1,'2026-01-01T00:00:00Z','owner',18,0);
INSERT INTO completions VALUES('archived','2026-01-08','2026-01-08','2026-01-08T01:00:00Z');`)
			if err != nil {
				t.Fatal(err)
			}
			if tc.migrate {
				s, err := Open(path)
				if err != nil {
					t.Fatal(err)
				}
				if err := s.Close(); err != nil {
					t.Fatal(err)
				}
			}

			if _, err := db.Exec(tc.write); err != nil {
				t.Fatal(err)
			}
			checkMask := func(want int) {
				t.Helper()
				var mask int
				if err := db.QueryRow(`SELECT weekdayMask FROM tasks WHERE id='edited' AND repeat='daily'`).Scan(&mask); err != nil {
					t.Fatal(err)
				}
				if mask != want {
					t.Errorf("persisted daily mask = %d, want %d", mask, want)
				}
			}
			// Check storage before reopening, so startup repair cannot mask a missing trigger.
			checkMask(tc.wantBefore)
			s, err := Open(path)
			if err != nil {
				t.Fatal(err)
			}
			defer s.Close()
			checkMask(0)
			owned, err := s.ForUser("owner")
			if err != nil {
				t.Fatal(err)
			}
			state, err := owned.State("2026-01-08")
			if err != nil {
				t.Fatal(err)
			}
			export, err := owned.Export()
			if err != nil {
				t.Fatal(err)
			}
			for _, snapshot := range []struct {
				name string
				data map[string]any
				want int
			}{{"state", state, 2}, {"export", export, 3}} {
				tasks := snapshot.data["tasks"].([]map[string]any)
				if len(tasks) != snapshot.want {
					t.Fatalf("%s tasks: %v", snapshot.name, tasks)
				}
				for _, task := range tasks {
					days, present := task["weekdays"]
					if task["repeat"] != "weekly" && present {
						t.Errorf("%s leaked weekdays for a nonweekly task: %v", snapshot.name, task)
					}
					if task["id"] == "weekly" && !reflect.DeepEqual(days, []int{2, 5}) {
						t.Errorf("%s changed the weekly control: %v", snapshot.name, task)
					}
				}
			}
			history := export["completions"].([]map[string]any)
			if len(history) != 1 || history[0]["taskId"] != "archived" || history[0]["dueDate"] != "2026-01-08" {
				t.Fatalf("completion history changed: %v", history)
			}
		})
	}
}
