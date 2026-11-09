package extract

import (
	"golang.org/x/tools/go/packages"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

var errorPosition = regexp.MustCompile(`^(.*):([0-9]+):([0-9]+)$`)

func (x *extractor) loaderDiagnostics(p *packages.Package) {
	type entry struct {
		anchor               Key
		code, stage, message string
		start, end           int
	}
	var entries []entry
	for _, e := range p.Errors {
		x.rawErrors = append(x.rawErrors, e.Error())
		v := entry{anchor: x.packageKeys[p.PkgPath], code: "TYPE_ERROR", stage: "TYPE", message: strings.ReplaceAll(strings.ReplaceAll(e.Msg, x.root, "<repository>"), "\\", "/")}
		if e.Kind == packages.ListError {
			v.code = "LIST_ERROR"
			v.stage = "LOAD"
		}
		if e.Kind == packages.ParseError {
			v.code = "PARSE_ERROR"
			v.stage = "PARSE"
		}
		if parts := errorPosition.FindStringSubmatch(e.Pos); parts != nil {
			if rel, err := pathInside(x.root, filepath.Clean(parts[1])); err == nil {
				if s := x.sources[rel]; s != nil && s.pkg == p {
					line, _ := strconv.Atoi(parts[2])
					column, _ := strconv.Atoi(parts[3])
					offset := 0
					for i := 1; i < line && offset < len(s.content); i++ {
						end := strings.IndexByte(string(s.content[offset:]), '\n')
						if end < 0 {
							offset = len(s.content)
							break
						}
						offset += end + 1
					}
					offset += column - 1
					if offset >= 0 && offset <= len(s.content) {
						v.anchor = s.key
						v.start = offset
						v.end = offset
					}
				}
			}
		}
		entries = append(entries, v)
	}
	group := func(v entry) string {
		return string(bytesOf(M{"anchor": ingredient(v.anchor), "code": v.code, "start": v.start, "end": v.end}))
	}
	sort.Slice(entries, func(i, j int) bool {
		a, b := group(entries[i]), group(entries[j])
		if a != b {
			return a < b
		}
		return entries[i].message < entries[j].message
	})
	priorGroup, priorMessage := "", ""
	ordinal := -1
	for _, v := range entries {
		g := group(v)
		if g == priorGroup && v.message == priorMessage {
			continue
		}
		if g != priorGroup {
			ordinal = 0
		} else {
			ordinal++
		}
		x.diagOrdinal(v.anchor, v.code, v.stage, v.start, v.end, ordinal)
		priorGroup, priorMessage = g, v.message
	}
}

func appendUniqueRef(d M, field string, r M) {
	for _, prior := range d[field].([]any) {
		if string(bytesOf(prior)) == string(bytesOf(r)) {
			return
		}
	}
	d[field] = append(d[field].([]any), r)
}

func (x *extractor) diagOrdinal(anchor Key, code, stage string, start, end, ordinal int) M {
	x.partial = true
	k := key(x.context, "go-diagnostic", M{"anchor": ingredient(anchor), "code": code, "start": start, "end": end, "ordinal": ordinal})
	if x.recordForKey(k) != nil {
		return ref(k)
	}
	d := M{"code": code, "severity": "ERROR", "stage": stage, "anchor": ref(anchor), "related_refs": refs(), "affects_required_semantics": true}
	if anchor.Kind == "go-file" {
		d["span"] = M{"file": ref(anchor), "start": start, "end": end}
	}
	x.add("diagnostic", k, d)
	var pkg *Record
	if anchor.Kind == "go-package" {
		pkg = x.recordForKey(anchor)
	} else if s := x.sources[anchor.Ingredients["path"].(string)]; s != nil {
		if s.record != nil {
			appendUniqueRef(s.record.Data, "diagnostic_refs", ref(k))
		}
		if s.pkg != nil {
			pkg = x.recordForKey(x.packageKeys[s.pkg.PkgPath])
		}
	}
	if pkg != nil {
		pkg.Data["status"] = "PARTIAL"
		appendUniqueRef(pkg.Data, "diagnostic_refs", ref(k))
	}
	return ref(k)
}
