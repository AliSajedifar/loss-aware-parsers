package extract

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestRepositoryModuleContext(t *testing.T) {
	root := t.TempDir()
	module := filepath.Join(root, "server")
	if err := os.Mkdir(module, 0755); err != nil {
		t.Fatal(err)
	}
	c := Context{RepositoryRoot: root, Repository: "github.com/akhilrex/hammond", Cgo: true}
	_, rel, err := c.roots(module)
	if err != nil || rel != "server" {
		t.Fatalf("module context: %q %v", rel, err)
	}
	if _, _, err = c.roots(t.TempDir()); err == nil {
		t.Fatal("accepted module outside repository")
	}
	t.Setenv("CGO_ENABLED", "0")
	t.Setenv("GOWORK", "some-workspace")
	counts := map[string]int{}
	values := map[string]string{}
	for _, e := range c.environment() {
		k, v, _ := strings.Cut(e, "=")
		counts[k]++
		values[k] = v
	}
	for k, v := range map[string]string{"CGO_ENABLED": "1", "GOWORK": "off", "GOOS": "linux", "GOARCH": "amd64", "GOTOOLCHAIN": "local"} {
		if counts[k] != 1 || values[k] != v {
			t.Fatalf("ambiguous/wrong %s: %v %v", k, counts[k], values[k])
		}
	}
}

func TestCompilerAbsenceIsNotBound(t *testing.T) {
	t.Setenv("PATH", t.TempDir())
	if binding, err := bindCompiler(map[string]string{"CC": "gcc"}); err == nil || binding != nil || !strings.Contains(err.Error(), "CGO_COMPILER_UNAVAILABLE") {
		t.Fatalf("missing compiler fabricated a binding: %v %v", binding, err)
	}
	if binding, err := compilerBinding(false, nil); err != nil || binding["status"] != "NOT_USED" {
		t.Fatalf("cgo-off: %v %v", binding, err)
	}
}
