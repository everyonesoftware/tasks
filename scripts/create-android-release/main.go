// Command create-android-release creates Android release metadata from the APK,
// never from guessed versions. It does not sign, upload or publish anything.
package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"slices"
	"strconv"
	"strings"
	"time"
)

type release struct {
	SchemaVersion int    `json:"schemaVersion"`
	PackageName   string `json:"packageName"`
	VersionName   string `json:"versionName"`
	VersionCode   int    `json:"versionCode"`
	MinSdk        int    `json:"minSdk"`
	ApkAssetName  string `json:"apkAssetName"`
	SHA256        string `json:"sha256"`
}

var (
	packageLine = regexp.MustCompile(`(?m)^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'`)
	sdkLine     = regexp.MustCompile(`(?m)^(?:sdkVersion|minSdkVersion):'([0-9]+)'`)
	safeVersion = regexp.MustCompile(`^[0-9]+(?:\.[0-9]+){0,3}(?:[-+][A-Za-z0-9.-]+)?$`)
	debuggable  = regexp.MustCompile(`(?m)^application-debuggable\s*$`)
	digits      = regexp.MustCompile(`[0-9]+`)
)

func parseBadging(text string) (release, error) {
	pkg, sdk := packageLine.FindStringSubmatch(text), sdkLine.FindStringSubmatch(text)
	if pkg == nil || sdk == nil {
		return release{}, errors.New("APK package/version/minimum SDK could not be read")
	}
	if pkg[1] != "com.everyonesoftware.daymark" {
		return release{}, errors.New("only the Tasks Android package can be published")
	}
	code, err := strconv.Atoi(pkg[2])
	if err != nil || code < 1 || code > 2_100_000_000 {
		return release{}, errors.New("invalid Android version code")
	}
	if !safeVersion.MatchString(pkg[3]) {
		return release{}, errors.New("version name is not a safe release identifier")
	}
	minSdk, err := strconv.Atoi(sdk[1])
	if err != nil || minSdk < 1 || minSdk > 1000 {
		return release{}, errors.New("invalid minimum Android SDK")
	}
	return release{SchemaVersion: 1, PackageName: pkg[1], VersionName: pkg[3], VersionCode: code, MinSdk: minSdk}, nil
}

func buildRelease(apk, out string, info release) (release, error) {
	// Current releases already include the build code in the version name.
	info.ApkAssetName = fmt.Sprintf("Tasks-%s-%d.apk", info.VersionName, info.VersionCode)
	if info.VersionName == fmt.Sprintf("0.1.%d", info.VersionCode) {
		info.ApkAssetName = fmt.Sprintf("Tasks-%s.apk", info.VersionName)
	}
	data, err := os.ReadFile(apk)
	if err != nil {
		return info, err
	}
	sum := sha256.Sum256(data)
	info.SHA256 = hex.EncodeToString(sum[:])
	manifest, err := json.MarshalIndent(info, "", "  ")
	if err != nil {
		return info, err
	}
	manifest = append(manifest, '\n')
	if err := os.MkdirAll(out, 0755); err != nil {
		return info, err
	}
	for name, content := range map[string][]byte{info.ApkAssetName: data, "tasks-release.json": manifest, "daymark-release.json": manifest} {
		if err := os.WriteFile(filepath.Join(out, name), content, 0644); err != nil {
			return info, err
		}
	}
	return info, nil
}

func aaptName() string {
	if runtime.GOOS == "windows" {
		return "aapt2.exe"
	}
	return "aapt2"
}

// findAapt prefers aapt2 on PATH, then the newest SDK build tools.
func findAapt() (string, error) {
	if found, err := exec.LookPath("aapt2"); err == nil {
		return found, nil
	}
	sdk := os.Getenv("ANDROID_HOME")
	if sdk == "" {
		sdk = os.Getenv("ANDROID_SDK_ROOT")
	}
	var candidates []string
	if sdk != "" {
		candidates, _ = filepath.Glob(filepath.Join(sdk, "build-tools", "*", aaptName()))
	}
	if len(candidates) == 0 {
		return "", errors.New("Android aapt2 is required; set ANDROID_HOME or pass --aapt")
	}
	version := func(path string) []int {
		var parts []int
		for _, text := range digits.FindAllString(filepath.Base(filepath.Dir(path)), -1) {
			n, _ := strconv.Atoi(text)
			parts = append(parts, n)
		}
		return parts
	}
	return slices.MaxFunc(candidates, func(a, b string) int { return slices.Compare(version(a), version(b)) }), nil
}

func create(apk, out, aapt string, allowDebug bool) (release, error) {
	apk, err := filepath.Abs(apk)
	if err != nil {
		return release{}, err
	}
	if info, err := os.Stat(apk); err != nil || !info.Mode().IsRegular() || !strings.EqualFold(filepath.Ext(apk), ".apk") {
		return release{}, errors.New("input must be an APK file")
	}
	if aapt == "" {
		if aapt, err = findAapt(); err != nil {
			return release{}, err
		}
	}
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	badging, err := exec.CommandContext(ctx, aapt, "dump", "badging", apk).Output()
	if err != nil {
		return release{}, fmt.Errorf("aapt2 could not read the APK: %w", err)
	}
	// Windows tools end lines with CRLF.
	text := strings.ReplaceAll(string(badging), "\r\n", "\n")
	if debuggable.MatchString(text) && !allowDebug {
		return release{}, errors.New("refusing a debuggable APK; use a signed release build or explicitly pass --allow-debug for development")
	}
	info, err := parseBadging(text)
	if err != nil {
		return release{}, err
	}
	return buildRelease(apk, out, info)
}

func run(args []string, stdout, stderr io.Writer) int {
	flags := flag.NewFlagSet("create-android-release", flag.ContinueOnError)
	flags.SetOutput(stderr)
	apk := flags.String("apk", "", "APK to package (required)")
	out := flags.String("out", "", "Output directory (required)")
	aapt := flags.String("aapt", "", "Override Android aapt2 executable")
	allowDebug := flags.Bool("allow-debug", false, "Explicitly package a development APK, not a production release")
	if err := flags.Parse(args); err != nil {
		return 2
	}
	if *apk == "" || *out == "" || flags.NArg() != 0 {
		fmt.Fprintln(stderr, "--apk and --out are required")
		return 2
	}
	manifest, err := create(*apk, *out, *aapt, *allowDebug)
	if err != nil {
		fmt.Fprintln(stderr, err)
		return 1
	}
	fmt.Fprintf(stdout, "Packaged %s, tasks-release.json and daymark-release.json (compatibility alias)\n", manifest.ApkAssetName)
	fmt.Fprintf(stdout, "Version %s / build %d; SHA256 %s\n", manifest.VersionName, manifest.VersionCode, manifest.SHA256)
	if *allowDebug {
		fmt.Fprintln(stdout, "Development package only. Do not use a debug signing key for production releases.")
	}
	fmt.Fprintln(stdout, "No files were uploaded or published. Signing continuity must be maintained by the release build.")
	return 0
}

func main() { os.Exit(run(os.Args[1:], os.Stdout, os.Stderr)) }
