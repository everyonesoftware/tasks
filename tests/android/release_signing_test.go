//go:build androidsigning

// Serial Gradle probes. Needs a JDK and the Android SDK:
//
//	go test -tags androidsigning -count=1 ./tests/android
package android_test

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"slices"
	"strings"
	"testing"
	"time"
)

var signingNames = []string{"DAYMARK_KEYSTORE_PATH", "DAYMARK_KEYSTORE_PASSWORD", "DAYMARK_KEY_ALIAS", "DAYMARK_KEY_PASSWORD"}

// refused runs a Gradle task that must fail and returns its output.
func refused(t *testing.T, task string, extra ...string) string {
	t.Helper()
	root, err := filepath.Abs(filepath.Join("..", "..", "apps", "android"))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	args := []string{task, "--dry-run", "--console=plain", "--max-workers=2", "-Dorg.gradle.jvmargs=-Xmx768m -XX:MaxMetaspaceSize=512m"}
	name := "bash"
	if runtime.GOOS == "windows" {
		name = filepath.Join(root, "gradlew.bat")
	} else {
		args = append([]string{"gradlew"}, args...)
	}
	cmd := exec.CommandContext(ctx, name, args...)
	cmd.Dir = root
	cmd.Env = append(slices.DeleteFunc(os.Environ(), func(entry string) bool {
		key, _, _ := strings.Cut(entry, "=")
		return slices.Contains(signingNames, strings.ToUpper(key))
	}), extra...)
	output, err := cmd.CombinedOutput()
	if _, exited := err.(*exec.ExitError); !exited || ctx.Err() != nil {
		t.Fatalf("Gradle must run and fail: %v\n%s", err, output)
	}
	return string(output)
}

func TestUnsignedReleaseIsRefused(t *testing.T) {
	for _, task := range []string{":app:assembleRelease", ":app:packageRelease"} {
		if output := refused(t, task); !strings.Contains(output, "Release packaging refused") {
			t.Errorf("%s: %s", task, output)
		}
	}
}

func TestPartialSigningConfigurationIsRefusedWithoutEchoingValues(t *testing.T) {
	marker := "/fixture/not-a-secret-or-a-real-key"
	output := refused(t, "help", "DAYMARK_KEYSTORE_PATH="+marker)
	if !strings.Contains(output, "requires all four") || strings.Contains(output, marker) {
		t.Error(output)
	}
}
