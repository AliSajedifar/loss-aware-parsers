package extract

import (
	"bytes"
	"encoding/base64"
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"go/types"
	"golang.org/x/tools/go/packages"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"runtime/debug"
	"sort"
	"strings"
	"sync"
	"time"
)

type source struct {
	path             string
	content          []byte
	ast              *ast.File
	pkg              *packages.Package
	key              Key
	counts           map[string]int
	record           *Record
	observed         map[string]int
	parents          map[ast.Node]ast.Node
	definingTypes    map[ast.Expr]*ast.TypeSpec
	parseError       bool
	parseStatus      string
	coverageLost     bool
	declarationTypes []declarationType
}
type extractor struct {
	root, context string
	moduleRoot    string
	moduleDir     string
	fset          *token.FileSet
	packages      []*packages.Package
	sources       map[string]*source
	records       []*Record
	objects       map[types.Object]*Record
	nodes         map[ast.Node]*Record
	packageKeys   map[string]Key
	slots         map[string]int
	memberOwners  map[types.Object]string
	partial       bool
	rawErrors     []string
	byKey         map[string]*Record
	origins       map[string]packageOrigin
	instances     []instanceWitness
	originStats   M
}

func inventory(root string) ([]any, map[string][]byte, error) {
	return inventoryWithContents(root, true)
}

func inventoryWithContents(root string, retain bool) ([]any, map[string][]byte, error) {
	var rows []any
	var content map[string][]byte
	if retain {
		content = map[string][]byte{}
	}
	fold := map[string]bool{}
	err := filepath.WalkDir(root, func(p string, d fs.DirEntry, e error) error {
		if e != nil {
			return e
		}
		if d.IsDir() {
			if d.Name() == ".git" {
				return filepath.SkipDir
			}
			return nil
		}
		rel, e := pathInside(root, p)
		if e != nil {
			return e
		}
		lower := strings.ToLower(rel)
		if fold[lower] {
			return fmt.Errorf("case-colliding path: %s", rel)
		}
		fold[lower] = true
		kind := "REGULAR"
		var b []byte
		if d.Type()&os.ModeSymlink != 0 {
			kind = "SYMLINK"
			s, e := os.Readlink(p)
			if e != nil {
				return e
			}
			b = []byte(s)
		} else if d.Type().IsRegular() {
			b, e = os.ReadFile(p)
			if e != nil {
				return e
			}
		} else {
			return fmt.Errorf("unsupported entry: %s", rel)
		}
		if retain {
			content[rel] = b
		}
		rows = append(rows, M{"path": rel, "sha256": digest(b), "byte_length": len(b), "entry_kind": kind})
		return nil
	})
	sort.Slice(rows, func(i, j int) bool { return rows[i].(M)["path"].(string) < rows[j].(M)["path"].(string) })
	return rows, content, err
}
func treeDigest(root string, rows []any) (string, error) {
	entries := refs()
	for _, row := range rows {
		original := row.(M)
		entry := M{}
		for k, v := range original {
			entry[k] = v
		}
		info, e := os.Lstat(filepath.Join(root, filepath.FromSlash(original["path"].(string))))
		if e != nil {
			return "", e
		}
		entry["mode"] = uint32(info.Mode())
		entries = append(entries, entry)
	}
	return digest(bytesOf(entries)), nil
}

func Run(root, out, revision, producer string, context Context) error {
	phaseStart := time.Now()
	phases := []any{}
	phase := func(name string) {
		elapsed := time.Since(phaseStart).Milliseconds()
		phases = append(phases, M{"name": name, "elapsed_milliseconds": elapsed})
		fmt.Fprintf(os.Stderr, "phase %s: %d ms\n", name, elapsed)
		phaseStart = time.Now()
	}
	if runtime.Version() != "go1.27.1" {
		return fmt.Errorf("requires Go 1.27.1, found %s; no automatic toolchain switch", runtime.Version())
	}
	if runtime.GOOS != "linux" || runtime.GOARCH != "amd64" {
		return fmt.Errorf("extraction context requires linux/amd64")
	}
	bi, ok := debug.ReadBuildInfo()
	found := false
	if ok {
		for _, d := range bi.Deps {
			if d.Path == "golang.org/x/tools" && d.Version == "v0.50.0" && d.Replace == nil {
				found = true
			}
		}
	}
	if !found {
		return fmt.Errorf("requires unmodified x/tools v0.50.0")
	}
	if len(producer) != 64 {
		return fmt.Errorf("producer must be source digest")
	}
	if os.Getenv("GOEXPERIMENT") != "" {
		return fmt.Errorf("extraction context does not support GOEXPERIMENT")
	}
	var err error
	root, err = filepath.Abs(root)
	if err != nil {
		return err
	}
	root, err = filepath.EvalSymlinks(root)
	if err != nil {
		return err
	}
	repositoryRoot, moduleRoot, err := context.roots(root)
	if err != nil {
		return err
	}
	if revision == "" {
		return fmt.Errorf("input revision is required")
	}
	env := context.environment()
	compiler, err := compilerBinding(context.Cgo, env)
	if err != nil {
		return err
	}
	out, err = filepath.Abs(out)
	if err != nil {
		return err
	}
	if _, e := os.Stat(out); !os.IsNotExist(e) {
		return fmt.Errorf("destination exists or cannot be inspected: %s", out)
	}
	if rel, e := filepath.Rel(repositoryRoot, out); e == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return fmt.Errorf("output must not be inside inventoried repository")
	}
	rows, contents, err := inventory(repositoryRoot)
	if err != nil {
		return err
	}
	treeHash, err := treeDigest(repositoryRoot, rows)
	if err != nil {
		return err
	}
	phase("inventory")
	x := &extractor{root: repositoryRoot, moduleRoot: moduleRoot, moduleDir: root, fset: token.NewFileSet(), sources: map[string]*source{}, objects: map[types.Object]*Record{}, nodes: map[ast.Node]*Record{}, packageKeys: map[string]Key{}, slots: map[string]int{}, memberOwners: map[types.Object]string{}, rawErrors: []string{}}
	// ParseFile receives the actual loader bytes; map by file-set identity later.
	parsed := map[string]parseResult{}
	var parseMu sync.Mutex
	cfg := &packages.Config{Dir: root, Fset: x.fset, Tests: false, Mode: packages.NeedName | packages.NeedFiles | packages.NeedCompiledGoFiles | packages.NeedImports | packages.NeedTypes | packages.NeedTypesInfo | packages.NeedSyntax | packages.NeedModule,
		Env: env, BuildFlags: []string{"-mod=readonly", "-buildvcs=false"},
		ParseFile: func(fset *token.FileSet, name string, b []byte) (*ast.File, error) {
			a, err := parser.ParseFile(fset, name, b, parser.ParseComments|parser.AllErrors)
			parseMu.Lock()
			parsed[filepath.Clean(name)] = parseResult{a, append([]byte{}, b...), err}
			parseMu.Unlock()
			return a, err
		}}
	deps, err := x.discoverOrigins(cfg.Env)
	if err != nil {
		return err
	}
	phase("origin-metadata-and-fingerprints")
	x.packages, err = packages.Load(cfg, "./...")
	if err != nil {
		return err
	}
	phase("semantic-package-load")
	if len(x.packages) == 0 {
		return fmt.Errorf("no packages loaded")
	}
	var main *packages.Module
	for _, p := range x.packages {
		if p.Module != nil && p.Module.Main {
			main = p.Module
			break
		}
	}
	if main == nil {
		return fmt.Errorf("main module metadata unavailable")
	}
	goexe, err := exec.LookPath("go")
	if err != nil {
		return err
	}
	goBytes, err := os.ReadFile(goexe)
	if err != nil {
		return err
	}
	input := M{"format_version": "go-facts-v1", "repository": M{"identity": context.Repository, "revision": revision, "tree_sha256": treeHash}, "module": M{"root": moduleRoot, "path": main.Path, "go_directive": main.GoVersion},
		"build":     M{"go_version": runtime.Version(), "go_binary_sha256": digest(goBytes), "x_tools_version": "v0.50.0", "goos": "linux", "goarch": "amd64", "tags": refs(), "cgo_enabled": context.Cgo, "tests": false, "go_work": "OFF", "dependency_mode": "MOD_READONLY", "compiler": compiler},
		"extractor": M{"revision": producer, "configuration_sha256": digest(bytesOf(M{"policy": "production-v1", "cgo": context.Cgo, "tests": false, "candidates": false, "buildvcs": false, "roles": context.Roles})), "meaning_version": "go-extraction-v1"}, "scope": M{"policy": "go-production-authored-files-v1", "overrides": context.Roles}, "files": rows, "dependencies": deps}
	inputBytes := bytesOf(input)
	x.context = digest(inputBytes)
	sort.Slice(x.packages, func(i, j int) bool { return x.packages[i].PkgPath < x.packages[j].PkgPath })
	for _, p := range x.packages {
		pk := key(x.context, "go-package", M{"import_path": p.PkgPath})
		x.packageKeys[p.PkgPath] = pk
		x.add("package", pk, M{"import_path": p.PkgPath, "name": p.Name, "module_root": moduleRoot, "status": "COMPLETE", "diagnostic_refs": refs()})
		if e := x.associate(p, contents, parsed); e != nil {
			return e
		}
	}
	for _, row := range rows {
		r := row.(M)
		path := r["path"].(string)
		s, active := x.sources[path]
		if !active {
			s = &source{path: path, content: contents[path], counts: map[string]int{}}
			x.sources[path] = s
		}
		s.key = key(x.context, "go-file", M{"path": path})
		membership, role := "NON_GO", "CONFIG"
		inclusion, parse := "INVENTORY_ONLY", "NOT_ATTEMPTED"
		origin := "UNKNOWN"
		if strings.HasSuffix(path, ".go") {
			membership = "INACTIVE_BUILD"
			role = "PRODUCTION"
		}
		if strings.HasSuffix(path, "_test.go") {
			membership = "EXCLUDED_TEST"
			role = "TEST"
		}
		if active {
			membership = "ACTIVE"
			inclusion = "SELECTED"
			parse = s.parseStatus
			origin = "AUTHORED"
		}
		role = context.roleFor(path, role)
		unobserved := refs()
		for _, cat := range categories {
			unobserved = append(unobserved, M{"category": cat, "reason": membership})
		}
		d := M{"path": path, "sha256": r["sha256"], "byte_length": r["byte_length"], "role": role, "membership": membership, "semantic_inclusion": inclusion, "origin": origin, "parse_status": parse, "diagnostic_refs": refs(), "inventory": M{"status": "UNOBSERVABLE", "categories": unobserved}}
		if active {
			d["content_base64"] = base64.StdEncoding.EncodeToString(s.content)
			d["package"] = ref(x.packageKeys[s.pkg.PkgPath])
			if s.ast != nil && ast.IsGenerated(s.ast) {
				d["origin"] = "GENERATED"
				d["generated_evidence"] = M{"kind": "STANDARD_HEADER", "reason": "go/ast.IsGenerated"}
			}
		}
		s.record = x.add("file", s.key, d)
		if active && s.parseError {
			code, stage := "PARSE_ERROR", "PARSE"
			if parse == "NOT_ATTEMPTED" {
				code, stage = "SOURCE_UNAVAILABLE", "LOAD"
			}
			d["diagnostic_refs"] = []any{x.diag(s.key, code, stage, 0, len(s.content))}
		}
		if !active {
			if origin, ok := x.inventoryOrigin(path); ok {
				d["membership"] = "ACTIVE"
				if boundary := x.boundaryOrigin(origin.metadata.ImportPath); boundary != nil {
					boundary["object_kind"] = "PACKAGE"
					boundary["name"] = origin.metadata.Name
					boundary["locator"] = M{"status": "EXACT", "form": "PACKAGE"}
					d["package"] = boundary
				}
			}
		}
	}
	for _, p := range x.packages {
		x.loaderDiagnostics(p)
	}
	// Allocation of source keys precedes semantic references; Go never computes IDs.
	for _, path := range sortedKeys(x.sources) {
		if s := x.sources[path]; s.ast != nil {
			x.observe(s)
		}
	}
	for _, path := range sortedKeys(x.sources) {
		s := x.sources[path]
		if s.ast != nil {
			x.declarations(s)
		}
	}
	x.indexMembers()
	phase("source-association-and-declarations")
	for _, path := range sortedKeys(x.sources) {
		s := x.sources[path]
		if s.ast != nil {
			x.occurrences(s)
			x.finishInventory(s)
		}
	}
	phase("occurrences")
	x.implements()
	phase("implements")
	after, _, err := inventoryWithContents(repositoryRoot, false)
	if err != nil || !bytes.Equal(bytesOf(rows), bytesOf(after)) {
		return fmt.Errorf("inventory changed during extraction")
	}
	afterTree, err := treeDigest(repositoryRoot, after)
	if err != nil || afterTree != treeHash {
		return fmt.Errorf("inventory modes changed during extraction")
	}
	phase("inventory-recheck")
	values := make([]Record, len(x.records))
	counts := M{}
	for _, f := range families {
		counts[f] = 0
	}
	for i, r := range x.records {
		values[i] = *r
		counts[r.Family] = counts[r.Family].(int) + 1
	}
	sort.Slice(values, func(i, j int) bool { return recordLess(values[i], values[j]) })
	phase("facts-sort")
	status := "COMPLETE"
	if x.partial {
		status = "PARTIAL"
	}
	if err = os.MkdirAll(filepath.Dir(out), 0755); err != nil {
		return err
	}
	if err = os.Mkdir(out, 0755); err != nil {
		return err
	}
	completion := M{"version": "go-facts-completion-v1", "input_sha256": x.context, "record_counts": counts, "transport_status": "COMPLETE", "semantic_status": status, "producer_exit_code": 0}
	telemetry := M{"loader_messages": x.rawErrors, "phases": phases, "origins": x.originStats}
	return publishFacts(out, inputBytes, values, completion, telemetry, newFactsFile)
}

func (x *extractor) add(f string, k Key, d M) *Record {
	r := &Record{f, k, d}
	x.records = append(x.records, r)
	if x.byKey == nil {
		x.byKey = map[string]*Record{}
	}
	x.byKey[string(bytesOf(k))] = r
	return r
}
func (x *extractor) diag(anchor Key, code, stage string, start, end int) M {
	return x.diagOrdinal(anchor, code, stage, start, end, 0)
}
func (x *extractor) unsupported(s *source, n ast.Node) {
	s.coverageLost = true
	a, b := x.offsets(n)
	x.diag(s.key, "UNSUPPORTED_NATIVE_FACT", "EXTRACT", a, b)
	if s.pkg != nil {
		if p := x.recordForKey(x.packageKeys[s.pkg.PkgPath]); p != nil {
			p.Data["status"] = "PARTIAL"
		}
	}
}
func (x *extractor) offsets(n ast.Node) (int, int) {
	return x.fset.PositionFor(n.Pos(), false).Offset, x.fset.PositionFor(n.End(), false).Offset
}
func (x *extractor) span(s *source, n ast.Node) M {
	a, b := x.offsets(n)
	return M{"file": ref(s.key), "start": a, "end": b}
}
func (x *extractor) text(s *source, n ast.Node) string {
	a, b := x.offsets(n)
	return string(s.content[a:b])
}
func (x *extractor) sourceKey(s *source, n ast.Node, family, kind string) Key {
	a, b := x.offsets(n)
	base := fmt.Sprintf("%s:%s:%d:%d:%s", s.path, family, a, b, kind)
	slot := x.slots[base]
	x.slots[base] = slot + 1
	ingredientName := "declaration_kind"
	prefix := "go-decl"
	if family == "occurrence" {
		ingredientName = "occurrence_kind"
		prefix = "go-occurrence"
	}
	return key(x.context, prefix, M{"file": ingredient(s.key), "start": a, "end": b, ingredientName: kind, "slot": slot})
}
