package extract

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path"
	"sort"
	"strings"
)

type RoleOverride struct {
	Path   string `json:"path"`
	Role   string `json:"role"`
	Reason string `json:"reason"`
}

func ReadRoleOverrides(filename string) ([]RoleOverride, error) {
	if filename == "" {
		return []RoleOverride{}, nil
	}
	raw, err := os.ReadFile(filename)
	if err != nil {
		return nil, err
	}
	decoder := json.NewDecoder(bytes.NewReader(raw))
	decoder.DisallowUnknownFields()
	var rows []RoleOverride
	if err = decoder.Decode(&rows); err != nil {
		return nil, err
	}
	var extra any
	if decoder.Decode(&extra) != io.EOF {
		return nil, fmt.Errorf("trailing role override content")
	}
	seen := map[string]bool{}
	for _, r := range rows {
		if r.Path == "" || r.Path == "." || path.Clean(r.Path) != r.Path || strings.HasPrefix(r.Path, "/") || strings.HasPrefix(r.Path, "../") || strings.ContainsAny(r.Path, "\\:") || seen[r.Path] || strings.TrimSpace(r.Reason) == "" {
			return nil, fmt.Errorf("invalid or duplicate role override: %s", r.Path)
		}
		if !strings.Contains("|PRODUCTION|TEST|TOOL|EXAMPLE|MAINTENANCE|TEMPLATE|ASSET|CONFIG|UNKNOWN|", "|"+r.Role+"|") || r.Role == "" {
			return nil, fmt.Errorf("invalid source role: %s", r.Role)
		}
		seen[r.Path] = true
	}
	sort.Slice(rows, func(i, j int) bool { return rows[i].Path < rows[j].Path })
	return rows, nil
}

func (c Context) roleFor(filename, fallback string) string {
	length := -1
	for _, row := range c.Roles {
		if (filename == row.Path || strings.HasPrefix(filename, row.Path+"/")) && len(row.Path) > length {
			fallback = row.Role
			length = len(row.Path)
		}
	}
	return fallback
}
