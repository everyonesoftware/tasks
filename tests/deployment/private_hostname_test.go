package deployment_test

import (
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"testing"
)

// The repository is public, so it must not name anyone's real tailnet.
// Use a placeholder such as tasks.example.ts.net instead.
func TestNoRealTailnetHostnameIsTracked(t *testing.T) {
	root := filepath.Join("..", "..")
	list, err := exec.Command("git", "-C", root, "ls-files", "-z").Output()
	if err != nil {
		t.Skip("not a git checkout")
	}
	tailnet := regexp.MustCompile(`(?i)\btail[0-9a-f]{4,}\.ts\.net\b`)
	for _, name := range strings.Split(strings.TrimRight(string(list), "\x00"), "\x00") {
		content, err := os.ReadFile(filepath.Join(root, name))
		if os.IsNotExist(err) {
			continue
		}
		if err != nil {
			t.Fatal(err)
		}
		if tailnet.Match(content) {
			t.Errorf("%s names a real tailnet hostname", name)
		}
	}
}
