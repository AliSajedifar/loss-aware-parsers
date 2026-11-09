package extract

import (
	"bytes"
	"errors"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"testing"
)

type faultyFacts struct {
	mode   string
	closed bool
}

func (f *faultyFacts) Write(p []byte) (int, error) {
	if f.mode == "short" {
		return len(p) - 1, nil
	}
	if f.mode == "write" {
		return 0, errors.New("injected write failure")
	}
	return len(p), nil
}

func (f *faultyFacts) Close() error {
	f.closed = true
	if f.mode == "close" {
		return errors.New("injected close failure")
	}
	return nil
}

func TestFactsStreamExactBytesAndFailures(t *testing.T) {
	// Fixed test-only context; no production provenance is replaced.
	rows := []Record{
		{"file", key("test-context", "go-file", M{"path": "é😀.go"}), M{"text": strings.Repeat("<é😀>\n", 15000)}},
		{"package", key("test-context", "go-package", M{"import_path": "p"}), M{"name": "p"}},
	}
	sort.Slice(rows, func(i, j int) bool { return recordLess(rows[i], rows[j]) })
	var expected bytes.Buffer
	for _, row := range rows {
		expected.Write(bytesOf(row))
		expected.WriteByte('\n')
	}
	out := t.TempDir()
	c := M{}
	if err := publishFacts(out, []byte("{}"), rows, c, M{}, newFactsFile); err != nil {
		t.Fatal(err)
	}
	actual, err := os.ReadFile(filepath.Join(out, "facts.ndjson"))
	if err != nil || !bytes.Equal(actual, expected.Bytes()) || c["facts_sha256"] != digest(actual) || c["facts_bytes"] != int64(len(actual)) {
		t.Fatal("stream changed serialized bytes/count/hash", err)
	}
	for _, mode := range []string{"short", "write", "close", "flush"} {
		t.Run(mode, func(t *testing.T) {
			out := t.TempDir()
			f := &faultyFacts{mode: mode}
			selected := rows
			if mode == "flush" {
				selected = []Record{{"package", key("test-context", "go-package", M{"import_path": "p"}), M{"name": "p"}}} // Fits buffer; failure occurs on Flush.
				f.mode = "write"
			}
			err := publishFacts(out, []byte("{}"), selected, M{}, M{}, func(string) (io.WriteCloser, error) { return f, nil })
			if err == nil || !f.closed {
				t.Fatal("failure/close not propagated", err)
			}
			if mode == "short" && !errors.Is(err, io.ErrShortWrite) {
				t.Fatal("wrong short-write rejection", err)
			}
			if _, err := os.Stat(filepath.Join(out, "complete.json")); !os.IsNotExist(err) {
				t.Fatal("published successful completion on failure", err)
			}
		})
	}
	f := &faultyFacts{}
	if _, err := streamFacts(f, []Record{rows[0], rows[0]}); err == nil || !strings.Contains(err.Error(), "duplicate logical key") || !f.closed {
		t.Fatal("duplicate gate lost", err)
	}
}

func TestInventoryRecheckKeepsAllBindingsWithoutContents(t *testing.T) {
	root := t.TempDir()
	for name, value := range map[string]string{"go.mod": "module p", "p.go": "package p", "generated.go": "// Code generated. DO NOT EDIT.\npackage p", "asset.txt": "one"} {
		if err := os.WriteFile(filepath.Join(root, name), []byte(value), 0644); err != nil {
			t.Fatal(err)
		}
	}
	if err := os.Symlink("asset.txt", filepath.Join(root, "asset-link")); err != nil {
		t.Fatal(err)
	}
	before, content, err := inventory(root)
	if err != nil || len(content) != 5 {
		t.Fatal("baseline inventory", err)
	}
	after, discarded, err := inventoryWithContents(root, false)
	if err != nil || discarded != nil || !bytes.Equal(bytesOf(before), bytesOf(after)) {
		t.Fatal("recheck lost entries or retained contents", err)
	}
	beforeTree, err := treeDigest(root, before)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(filepath.Join(root, "asset.txt"), 0600); err != nil {
		t.Fatal(err)
	}
	afterTree, err := treeDigest(root, after)
	if err != nil || beforeTree == afterTree {
		t.Fatal("mode change not bound", err)
	}
	if err := os.WriteFile(filepath.Join(root, "asset.txt"), []byte("two"), 0600); err != nil {
		t.Fatal(err)
	}
	changed, _, err := inventoryWithContents(root, false)
	if err != nil || bytes.Equal(bytesOf(before), bytesOf(changed)) {
		t.Fatal("same-size non-Go change not detected", err)
	}
}
