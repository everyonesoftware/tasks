package deployment

import (
	"bytes"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"testing"
)

func TestTasksReleasePackagingKeepsUpdaterIdentity(t *testing.T) {
	root := t.TempDir()
	apk := filepath.Join(root, "input.apk")
	if err := os.WriteFile(apk, []byte("fixture APK bytes, not an installable release"), 0600); err != nil {
		t.Fatal(err)
	}
	aapt := filepath.Join(root, "fixture-aapt")
	fixture := "#!/bin/sh\nprintf \"package: name='com.everyonesoftware.daymark' versionCode='137' versionName='137'\\nminSdkVersion:'26'\\n\"\n"
	if runtime.GOOS == "windows" {
		// Windows cannot execute a shebang script; a batch file stands in.
		aapt += ".cmd"
		fixture = "@echo off\r\necho package: name='com.everyonesoftware.daymark' versionCode='137' versionName='137'\r\necho minSdkVersion:'26'\r\n"
	}
	if err := os.WriteFile(aapt, []byte(fixture), 0700); err != nil {
		t.Fatal(err)
	}
	out := filepath.Join(root, "out")
	cmd := exec.Command("python3", "../../scripts/create_android_release.py", "--apk", apk, "--out", out, "--aapt", aapt)
	output, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("existing release helper: %v: %s", err, output)
	}
	data, err := os.ReadFile(filepath.Join(out, "tasks-release.json"))
	if err != nil {
		t.Fatal("primary Tasks release manifest missing:", err)
	}
	legacy, err := os.ReadFile(filepath.Join(out, "daymark-release.json"))
	if err != nil {
		t.Fatal("must retain updater metadata asset for existing installs:", err)
	}
	if !bytes.Equal(data, legacy) {
		t.Fatal("legacy compatibility alias must be byte-identical to tasks-release.json")
	}
	for _, name := range []string{"tasks-release.json", "daymark-release.json"} {
		if !strings.Contains(string(output), name) {
			t.Errorf("packaging output must report %s: %s", name, output)
		}
	}
	var manifest struct {
		ApkAssetName string
		PackageName  string
		VersionName  string
		VersionCode  int
	}
	if err := json.Unmarshal(data, &manifest); err != nil {
		t.Fatal(err)
	}
	if manifest.ApkAssetName != "Tasks-137-137.apk" || manifest.PackageName != "com.everyonesoftware.daymark" || manifest.VersionName != "137" || manifest.VersionCode != 137 {
		t.Fatalf("wrong brand or lost compatibility: %+v", manifest)
	}
	if _, err := os.Stat(filepath.Join(out, manifest.ApkAssetName)); err != nil {
		t.Fatal(err)
	}
}
