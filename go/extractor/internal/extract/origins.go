package extract

import (
	"bytes"
	"encoding/json"
	"fmt"
	"go/ast"
	"golang.org/x/tools/go/packages"
	"io"
	"os/exec"
	"path/filepath"
	"runtime"
	"sort"
	"time"
)

type packageMetadata struct {
	ImportPath string
	Name       string
	Dir        string
	Standard   bool
	GoFiles    []string
	Module     *packages.Module
}
type packageOrigin struct {
	metadata   packageMetadata
	dependency M
}

// go list supplies origin/build metadata only, never a second semantic type universe.
// Fingerprints are memoized per origin within this invocation.
func (x *extractor) discoverOrigins(env []string) ([]any, error) {
	start := time.Now()
	x.originStats = M{"fingerprints": []any{}}
	command := exec.Command("go", "list", "-e", "-deps", "-json", "-mod=readonly", "-buildvcs=false", "./...")
	command.Dir = x.moduleDir
	command.Env = env
	var stderr bytes.Buffer
	command.Stderr = &stderr
	output, err := command.Output()
	x.originStats["metadata_subprocess_milliseconds"] = time.Since(start).Seconds() * 1000
	x.originStats["metadata_bytes"] = len(output)
	if err != nil && len(output) == 0 {
		return nil, fmt.Errorf("origin metadata: %w: %s", err, stderr.String())
	}
	if stderr.Len() > 0 {
		x.rawErrors = append(x.rawErrors, stderr.String())
	}
	decoder := json.NewDecoder(bytes.NewReader(output))
	x.origins = map[string]packageOrigin{}
	origins := map[string]M{}
	fingerprints := map[string]string{}
	fingerprint := func(dir string) (string, error) {
		if value, ok := fingerprints[dir]; ok {
			return value, nil
		}
		value, metrics, e := originDigestMeasured(dir)
		if e != nil {
			return "", e
		}
		fingerprints[dir] = value
		metrics["kind"] = "DEPENDENCY"
		if dir == runtime.GOROOT() {
			metrics["kind"] = "SDK"
		}
		x.originStats["fingerprints"] = append(x.originStats["fingerprints"].([]any), metrics)
		return value, nil
	}
	var decodeNanos int64
	metadataRecords := 0
	for {
		var p packageMetadata
		decodeStart := time.Now()
		e := decoder.Decode(&p)
		decodeNanos += time.Since(decodeStart).Nanoseconds()
		if e == io.EOF {
			break
		} else if e != nil {
			return nil, e
		}
		metadataRecords++
		origin := packageOrigin{metadata: p}
		switch {
		case p.Standard:
			d, ok := origins["std"]
			if !ok {
				sha, e := fingerprint(runtime.GOROOT())
				if e != nil {
					return nil, e
				}
				d = M{"module_path": "std", "version": "", "input_sha256": sha, "origin": "STANDARD_LIBRARY"}
				origins["std"] = d
			}
			origin.dependency = d
		case p.Module != nil && !p.Module.Main:
			m := p.Module
			k := m.Path + "@" + m.Version
			d, ok := origins[k]
			if !ok {
				dir := m.Dir
				kind := "MODULE_CACHE"
				if m.Replace != nil {
					dir = m.Replace.Dir
					kind = "LOCAL_REPLACE"
				}
				if dir == "" {
					x.origins[p.ImportPath] = origin
					continue
				}
				sha, e := fingerprint(dir)
				if e != nil {
					return nil, e
				}
				d = M{"module_path": m.Path, "version": m.Version, "input_sha256": sha, "origin": kind}
				if m.Replace != nil {
					rel, e := pathInside(x.root, dir)
					if e != nil {
						return nil, fmt.Errorf("replacement must be bound under this repository root: %w", e)
					}
					d["replace_path"] = rel
					d["replace_input_sha256"] = sha
				}
				origins[k] = d
			}
			origin.dependency = d
		}
		x.origins[p.ImportPath] = origin
	}
	out := refs()
	for _, d := range origins {
		out = append(out, d)
	}
	sort.Slice(out, func(i, j int) bool {
		a, b := out[i].(M), out[j].(M)
		if a["module_path"] != b["module_path"] {
			return a["module_path"].(string) < b["module_path"].(string)
		}
		return a["version"].(string) < b["version"].(string)
	})
	x.originStats["decode_milliseconds"] = float64(decodeNanos) / 1e6
	x.originStats["metadata_records"] = metadataRecords
	x.originStats["inclusive_wall_milliseconds"] = time.Since(start).Seconds() * 1000
	return out, nil
}

func (x *extractor) boundaryOrigin(path string) M {
	origin, ok := x.origins[path]
	if !ok {
		return nil
	}
	if origin.dependency != nil {
		d := origin.dependency
		return M{"scope": "EXTERNAL", "module_path": d["module_path"], "version": d["version"], "dependency_input_sha256": d["input_sha256"], "package_path": path}
	}
	if origin.metadata.Module != nil && origin.metadata.Module.Main {
		return M{"scope": "OUT_OF_SCOPE", "module_root": x.moduleRoot, "package_path": path, "reason": "UNSELECTED_PACKAGE"}
	}
	return nil
}
func (x *extractor) packageRef(s *source, n ast.Node, path, name string) M {
	if k, ok := x.packageKeys[path]; ok {
		return ref(k)
	}
	result := x.boundaryOrigin(path)
	if result == nil {
		a, b := x.offsets(n)
		return M{"scope": "UNRESOLVED", "reason": "STATIC_BINDING_MISSING", "diagnostic_refs": []any{x.diag(s.key, "BINDING_UNAVAILABLE", "EXTRACT", a, b)}}
	}
	result["object_kind"] = "PACKAGE"
	result["name"] = name
	result["locator"] = M{"status": "EXACT", "form": "PACKAGE"}
	return result
}

func (x *extractor) inventoryOrigin(path string) (packageOrigin, bool) {
	full := filepath.Join(x.root, filepath.FromSlash(path))
	for _, origin := range x.origins {
		for _, file := range origin.metadata.GoFiles {
			if filepath.Clean(filepath.Join(origin.metadata.Dir, file)) == full {
				return origin, true
			}
		}
	}
	return packageOrigin{}, false
}
