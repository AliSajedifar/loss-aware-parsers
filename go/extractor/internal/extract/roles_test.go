package extract

import (
	"os"
	"path/filepath"
	"testing"
)

func TestRoleOverrides(t *testing.T) {
	p := filepath.Join(t.TempDir(), "roles.json")
	raw := `[{"path":"tools","role":"TOOL","reason":"CLI evidence"},{"path":"tools/imported.go","role":"PRODUCTION","reason":"Imported source evidence"}]`
	if err := os.WriteFile(p, []byte(raw), 0600); err != nil {
		t.Fatal(err)
	}
	rows, err := ReadRoleOverrides(p)
	if err != nil {
		t.Fatal(err)
	}
	c := Context{Roles: rows}
	if c.roleFor("tools/imported.go", "UNKNOWN") != "PRODUCTION" || c.roleFor("tools/cli.go", "UNKNOWN") != "TOOL" || c.roleFor("tools2/a.go", "PRODUCTION") != "PRODUCTION" {
		t.Fatal("path boundary or longest override failed")
	}
	for _, bad := range []string{`[{"path":"../escape","role":"TOOL","reason":"x"}]`, `[{"path":"a","role":"TOOL","reason":"x"},{"path":"a","role":"PRODUCTION","reason":"y"}]`, `[{"path":"a","role":"invented","reason":"x"}]`, `[] []`} {
		if err := os.WriteFile(p, []byte(bad), 0600); err != nil {
			t.Fatal(err)
		}
		if _, err := ReadRoleOverrides(p); err == nil {
			t.Fatalf("accepted %s", bad)
		}
	}
}
