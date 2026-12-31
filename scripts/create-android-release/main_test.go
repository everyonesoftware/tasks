package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

// The test binary stands in for aapt2, so no platform needs a shell script.
func TestMain(m *testing.M) {
	if badging := os.Getenv("FAKE_AAPT_BADGING"); badging != "" {
		fmt.Print(badging)
		os.Exit(0)
	}
	os.Exit(m.Run())
}

func badgingFor(pkg, code, version, sdk string) string {
	return fmt.Sprintf("package: name='%s' versionCode='%s' versionName='%s' platformBuildVersionName='16'\nsdkVersion:'%s'\n", pkg, code, version, sdk)
}

const tasksPackage = "com.everyonesoftware.daymark"

func TestParseBadging(t *testing.T) {
	want := release{SchemaVersion: 1, PackageName: tasksPackage, VersionName: "0.2.0", VersionCode: 2, MinSdk: 26}
	for _, text := range []string{
		badgingFor(tasksPackage, "2", "0.2.0", "26"),
		strings.Replace(badgingFor(tasksPackage, "2", "0.2.0", "26"), "sdkVersion", "minSdkVersion", 1),
		strings.ReplaceAll(badgingFor(tasksPackage, "2", "0.2.0", "26"), "\n", "\r\n"),
	} {
		got, err := parseBadging(text)
		if err != nil || got != want {
			t.Errorf("parseBadging(%q) = %+v, %v", text, got, err)
		}
	}
}

func TestParseBadgingRejectsUnsafeInput(t *testing.T) {
	for _, tc := range [][4]string{
		{"com.other.app", "2", "0.2.0", "26"},
		{tasksPackage, "0", "0.2.0", "26"},
		{tasksPackage, "2100000001", "0.2.0", "26"},
		{tasksPackage, "99999999999999999999", "0.2.0", "26"},
		{tasksPackage, "2", "../../outside", "26"},
		{tasksPackage, "2", "0.2.0", "0"},
	} {
		if _, err := parseBadging(badgingFor(tc[0], tc[1], tc[2], tc[3])); err == nil {
			t.Errorf("accepted %v", tc)
		}
	}
	if _, err := parseBadging("nothing useful"); err == nil {
		t.Error("accepted unreadable badging")
	}
}

func packageFixture(t *testing.T, badging string, extra ...string) (apk, out, stdout, stderr string, code int) {
	t.Helper()
	root := t.TempDir()
	apk = filepath.Join(root, "input.apk")
	if err := os.WriteFile(apk, []byte("fixture APK bytes, not an installable release"), 0600); err != nil {
		t.Fatal(err)
	}
	self, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("FAKE_AAPT_BADGING", badging)
	out = filepath.Join(root, "out")
	var o, e bytes.Buffer
	code = run(append([]string{"--apk", apk, "--out", out, "--aapt", self}, extra...), &o, &e)
	return apk, out, o.String(), e.String(), code
}

func TestPackagesExactBytesAndKeepsUpdaterIdentity(t *testing.T) {
	for _, tc := range []struct{ version, code, name string }{
		{"137", "137", "Tasks-137-137.apk"},
		{"0.1.84", "84", "Tasks-0.1.84.apk"},
	} {
		apk, out, stdout, stderr, code := packageFixture(t, badgingFor(tasksPackage, tc.code, tc.version, "26"))
		if code != 0 {
			t.Fatal(stderr)
		}
		source, err := os.ReadFile(apk)
		if err != nil {
			t.Fatal(err)
		}
		copied, err := os.ReadFile(filepath.Join(out, tc.name))
		if err != nil || !bytes.Equal(source, copied) {
			t.Fatal("APK bytes changed", err)
		}
		primary, err := os.ReadFile(filepath.Join(out, "tasks-release.json"))
		if err != nil {
			t.Fatal(err)
		}
		legacy, err := os.ReadFile(filepath.Join(out, "daymark-release.json"))
		if err != nil || !bytes.Equal(primary, legacy) {
			t.Fatal("legacy alias must be byte-identical", err)
		}
		var manifest map[string]any
		if err := json.Unmarshal(primary, &manifest); err != nil {
			t.Fatal(err)
		}
		sum := sha256.Sum256(source)
		if len(manifest) != 7 || manifest["apkAssetName"] != tc.name || manifest["sha256"] != hex.EncodeToString(sum[:]) ||
			manifest["packageName"] != tasksPackage || manifest["versionName"] != tc.version || manifest["minSdk"] != 26.0 {
			t.Fatalf("manifest: %s", primary)
		}
		for _, name := range []string{"tasks-release.json", "daymark-release.json"} {
			if !strings.Contains(stdout, name) {
				t.Errorf("output must report %s: %s", name, stdout)
			}
		}
	}
}

func TestDebuggableAPKNeedsExplicitOptIn(t *testing.T) {
	badging := badgingFor(tasksPackage, "2", "0.2.0", "26") + "application-debuggable\n"
	_, out, _, stderr, code := packageFixture(t, badging)
	if code == 0 || !strings.Contains(stderr, "debuggable") {
		t.Fatal("must refuse a debug APK by default", stderr)
	}
	if _, err := os.Stat(out); !os.IsNotExist(err) {
		t.Fatal("refusal must not write output")
	}
	if _, _, _, stderr, code := packageFixture(t, badging, "--allow-debug"); code != 0 {
		t.Fatal(stderr)
	}
}

func TestFindsNewestAaptInSDK(t *testing.T) {
	sdk := t.TempDir()
	name := aaptName()
	for _, version := range []string{"9.0.0", "36.0.0", "35.0.1"} {
		dir := filepath.Join(sdk, "build-tools", version)
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, name), nil, 0700); err != nil {
			t.Fatal(err)
		}
	}
	t.Setenv("PATH", t.TempDir())
	t.Setenv("ANDROID_HOME", sdk)
	got, err := findAapt()
	if err != nil || got != filepath.Join(sdk, "build-tools", "36.0.0", name) {
		t.Fatal(got, err)
	}
}
