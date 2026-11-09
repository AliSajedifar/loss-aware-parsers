package main

import (
	"example.invalid/goparser/extractor/internal/extract"
	"flag"
	"fmt"
	"os"
)

func main() {
	root := flag.String("root", "", "module source root")
	repositoryRoot := flag.String("repository-root", "", "repository source root (defaults to module root)")
	repository := flag.String("repository", "", "repository identity (required)")
	cgo := flag.Bool("cgo", false, "enable cgo; requires a bound existing C compiler")
	out := flag.String("out", "", "new extraction attempt directory")
	revision := flag.String("revision", "", "declared input revision (required)")
	producer := flag.String("producer", "", "extractor source tree SHA-256")
	roles := flag.String("roles", "", "explicit source-role override JSON")
	flag.Parse()
	if *root == "" || *out == "" || *producer == "" || *repository == "" || *revision == "" {
		flag.Usage()
		os.Exit(2)
	}
	overrides, err := extract.ReadRoleOverrides(*roles)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	if err := extract.Run(*root, *out, *revision, *producer, extract.Context{RepositoryRoot: *repositoryRoot, Repository: *repository, Cgo: *cgo, Roles: overrides}); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
