package extract

import (
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

// Context separates repository identity from the selected module's import path.
type Context struct {
	RepositoryRoot string
	Repository     string
	Cgo            bool
	Roles          []RoleOverride
}

func (c Context) roots(module string) (string, string, error) {
	if c.Repository == "" {
		return "", "", fmt.Errorf("repository identity is required")
	}
	root := c.RepositoryRoot
	if root == "" {
		root = module
	}
	root, err := filepath.Abs(root)
	if err != nil {
		return "", "", err
	}
	// Resolve directory links before checking containment; source bytes are not changed.
	root, err = filepath.EvalSymlinks(root)
	if err != nil {
		return "", "", err
	}
	module, err = filepath.EvalSymlinks(module)
	if err != nil {
		return "", "", err
	}
	rel, err := filepath.Rel(root, module)
	if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return "", "", fmt.Errorf("module root must be inside repository root")
	}
	return root, filepath.ToSlash(rel), nil
}

func (c Context) environment() []string {
	overrides := map[string]string{"GOTOOLCHAIN": "local", "GOWORK": "off", "CGO_ENABLED": "0", "GOOS": "linux", "GOARCH": "amd64", "GOPROXY": "off", "GOSUMDB": "off", "GOFLAGS": ""}
	if c.Cgo {
		overrides["CGO_ENABLED"] = "1"
	}
	env := []string{}
	for _, e := range os.Environ() {
		name, _, _ := strings.Cut(e, "=")
		if _, replaced := overrides[name]; !replaced {
			env = append(env, e)
		}
	}
	for _, name := range sortedKeys(overrides) {
		env = append(env, name+"="+overrides[name])
	}
	return env
}

func compilerBinding(enabled bool, env []string) (M, error) {
	if !enabled {
		return M{"status": "NOT_USED"}, nil
	}
	command := exec.Command("go", "env", "-json", "CC", "CGO_CFLAGS", "CGO_CPPFLAGS", "CGO_CXXFLAGS", "CGO_LDFLAGS", "PKG_CONFIG")
	command.Env = env
	raw, err := command.Output()
	if err != nil {
		return nil, fmt.Errorf("cgo compiler context: %w", err)
	}
	settings := map[string]string{}
	if err = json.Unmarshal(raw, &settings); err != nil {
		return nil, err
	}
	return bindCompiler(settings)
}

func bindCompiler(settings map[string]string) (M, error) {
	// Refuse composite commands rather than misrepresent a wrapper or its flags.
	cc := settings["CC"]
	if cc == "" || strings.ContainsAny(cc, " \t\n") {
		return nil, fmt.Errorf("cgo requires one explicit compiler executable; CC=%q", cc)
	}
	path, err := exec.LookPath(cc)
	if err != nil {
		return nil, fmt.Errorf("CGO_COMPILER_UNAVAILABLE: CC=%q: %w; cgo=1 retained, no fallback", cc, err)
	}
	raw, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	version, err := exec.Command(path, "--version").CombinedOutput()
	if err != nil {
		return nil, fmt.Errorf("C compiler identity: %w: %s", err, version)
	}
	target, err := exec.Command(path, "-dumpmachine").CombinedOutput()
	if err != nil {
		return nil, fmt.Errorf("C compiler target: %w: %s", err, target)
	}
	triple := strings.TrimSpace(string(target))
	if !strings.HasPrefix(triple, "x86_64-") || !strings.Contains(triple, "linux") {
		return nil, fmt.Errorf("C compiler target %q is not linux/amd64", triple)
	}
	binding := M{"executable_sha256": digest(raw), "version": string(version), "target": triple, "settings": settings}
	return M{"status": "BOUND", "identity": strings.TrimSpace(string(version)), "target": triple, "inputs_sha256": digest(bytesOf(binding))}, nil
}
