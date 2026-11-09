package extract

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
)

type M = map[string]any
type Key struct {
	Kind        string `json:"kind"`
	Ingredients M      `json:"ingredients"`
}
type Record struct {
	Family string `json:"family"`
	Key    Key    `json:"key"`
	Data   M      `json:"data"`
}

var families = []string{"package", "file", "declaration", "occurrence", "relation", "diagnostic"}
var categories = []string{"DECLARATION", "CALL_EXPR", "ACCESS", "TYPE_USE", "IDENTIFIER", "COMMENT", "TAG", "IMPORT"}

func digest(b []byte) string { h := sha256.Sum256(b); return hex.EncodeToString(h[:]) }
func bytesOf(v any) []byte {
	b, e := json.Marshal(v)
	if e != nil {
		panic(e)
	}
	return b
}
func refs() []any                  { return []any{} }
func ref(k Key) M                  { return M{"scope": "LOCAL", "key": k} }
func ingredient(k Key) M           { return M{"key": k} }
func key(c, kind string, in M) Key { in["context"] = c; return Key{kind, in} }
func writeNew(path string, b []byte) error {
	f, e := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0644)
	if e != nil {
		return e
	}
	n, e := f.Write(b)
	if e == nil && n != len(b) {
		e = io.ErrShortWrite
	}
	closeErr := f.Close()
	if e != nil {
		return e
	}
	return closeErr
}
func pathInside(root, path string) (string, error) {
	p, e := filepath.Rel(root, path)
	if e != nil {
		return "", e
	}
	p = filepath.ToSlash(p)
	if p == ".." || len(p) > 3 && p[:3] == "../" || filepath.IsAbs(p) {
		return "", fmt.Errorf("source outside root: %s", path)
	}
	return p, nil
}
func sortedKeys[T any](m map[string]T) []string {
	a := make([]string, 0, len(m))
	for k := range m {
		a = append(a, k)
	}
	sort.Strings(a)
	return a
}
func recordLess(a, b Record) bool {
	if a.Family != b.Family {
		return a.Family < b.Family
	}
	if a.Family == "relation" {
		for _, n := range []string{"source", "target"} {
			left := a.Key.Ingredients[n].(M)["key"].(Key)
			right := b.Key.Ingredients[n].(M)["key"].(Key)
			if c := compareLogical(left, right); c != 0 {
				return c < 0
			}
		}
		for _, n := range []string{"form", "source_instance", "target_instance"} {
			left := string(bytesOf(a.Key.Ingredients[n]))
			right := string(bytesOf(b.Key.Ingredients[n]))
			if left != right {
				return left < right
			}
		}
		return false
	}
	locator := func(r Record) string {
		if s, ok := r.Data["path"].(string); ok {
			return s
		}
		if s, ok := r.Data["import_path"].(string); ok {
			return s
		}
		if f, ok := r.Key.Ingredients["file"].(M); ok {
			return f["key"].(Key).Ingredients["path"].(string)
		}
		if a, ok := r.Key.Ingredients["anchor"].(M); ok {
			in := a["key"].(Key).Ingredients
			if p, ok := in["path"].(string); ok {
				return p
			}
			return in["import_path"].(string)
		}
		return string(bytesOf(r.Key))
	}
	ap, bp := locator(a), locator(b)
	if ap != bp {
		return ap < bp
	}
	for _, n := range []string{"start", "end"} {
		av, _ := a.Key.Ingredients[n].(int)
		bv, _ := b.Key.Ingredients[n].(int)
		if av != bv {
			return av < bv
		}
	}
	ak, _ := a.Data["kind"].(string)
	bk, _ := b.Data["kind"].(string)
	if ak != bk {
		return ak < bk
	}
	if a.Family == "diagnostic" {
		ac := a.Key.Ingredients["code"].(string)
		bc := b.Key.Ingredients["code"].(string)
		if ac != bc {
			return ac < bc
		}
		return a.Key.Ingredients["ordinal"].(int) < b.Key.Ingredients["ordinal"].(int)
	}
	av, _ := a.Key.Ingredients["slot"].(int)
	bv, _ := b.Key.Ingredients["slot"].(int)
	return av < bv
}
func compareLogical(a, b Key) int {
	if a.Kind != b.Kind {
		if a.Kind < b.Kind {
			return -1
		}
		return 1
	}
	for _, n := range []string{"file", "path", "import_path", "start", "end", "declaration_kind", "occurrence_kind", "slot"} {
		av, aok := a.Ingredients[n]
		bv, bok := b.Ingredients[n]
		if !aok && !bok {
			continue
		}
		if n == "file" {
			if c := compareLogical(av.(M)["key"].(Key), bv.(M)["key"].(Key)); c != 0 {
				return c
			}
			continue
		}
		if ai, ok := av.(int); ok {
			bi := bv.(int)
			if ai < bi {
				return -1
			}
			if ai > bi {
				return 1
			}
		} else {
			as := av.(string)
			bs := bv.(string)
			if as < bs {
				return -1
			}
			if as > bs {
				return 1
			}
		}
	}
	return 0
}
