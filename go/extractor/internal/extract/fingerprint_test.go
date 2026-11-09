package extract

import (
	"os"
	"path/filepath"
	"testing"
)

func TestOriginDigestMatchesInventory(t *testing.T) {
	root := t.TempDir()
	if err := os.Mkdir(filepath.Join(root, "a"), 0755); err != nil {
		t.Fatal(err)
	}
	for _, path := range []string{"a.go", "a/nested.go"} {
		if err := os.WriteFile(filepath.Join(root, path), []byte(path), 0644); err != nil {
			t.Fatal(err)
		}
	}
	rows, _, err := inventory(root)
	if err != nil {
		t.Fatal(err)
	}
	want, err := treeDigest(root, rows)
	if err != nil {
		t.Fatal(err)
	}
	got, err := originDigest(root)
	if err != nil {
		t.Fatal(err)
	}
	if got != want {
		t.Fatalf("streamed digest %s differs from inventory %s", got, want)
	}
	if err := os.WriteFile(filepath.Join(root, "a.go"), []byte("changed source"), 0644); err != nil {
		t.Fatal(err)
	}
	changed, err := originDigest(root)
	if err != nil {
		t.Fatal(err)
	}
	if changed == got {
		t.Fatal("changed origin bytes did not change digest")
	}
}
