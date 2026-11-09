package extract

import (
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"io/fs"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

// originDigest binds every actual installed entry, including modes and symlink
// targets. A bounded worker pool avoids serial file-open latency on WSL/DrvFS;
// bytes are streamed, not retained as a second copy of the SDK in memory.
func originDigest(root string) (string, error) {
	value, _, err := originDigestMeasured(root)
	return value, err
}

// Wall phases are disjoint. Worker time is summed across concurrent workers and
// must not be added to inclusive wall time. Counts include symlink target bytes.
func originDigestMeasured(root string) (string, M, error) {
	totalStart := time.Now()
	metrics := M{}
	var paths []string
	err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if entry.IsDir() {
			if entry.Name() == ".git" {
				return filepath.SkipDir
			}
			return nil
		}
		paths = append(paths, path)
		return nil
	})
	if err != nil {
		return "", metrics, err
	}
	sort.Strings(paths)
	metrics["walk_sort_milliseconds"] = time.Since(totalStart).Seconds() * 1000
	hashStart := time.Now()
	rows := make([]any, len(paths))
	errors := make([]error, len(paths))
	workerNanos := make([]int64, len(paths))
	jobs := make(chan int)
	var workers sync.WaitGroup
	for worker := 0; worker < 16; worker++ {
		workers.Add(1)
		go func() {
			defer workers.Done()
			for index := range jobs {
				start := time.Now()
				rows[index], errors[index] = fingerprintEntry(root, paths[index])
				workerNanos[index] = time.Since(start).Nanoseconds()
			}
		}()
	}
	for index := range paths {
		jobs <- index
	}
	close(jobs)
	workers.Wait()
	for _, err := range errors {
		if err != nil {
			return "", metrics, err
		}
	}
	metrics["entry_hash_wall_milliseconds"] = time.Since(hashStart).Seconds() * 1000
	var byteCount, workerTotal int64
	for i, row := range rows {
		byteCount += row.(M)["byte_length"].(int64)
		workerTotal += workerNanos[i]
	}
	metrics["entries"] = len(rows)
	metrics["bytes"] = byteCount
	metrics["summed_worker_milliseconds"] = float64(workerTotal) / 1e6
	canonicalStart := time.Now()
	value := digest(bytesOf(rows))
	metrics["canonical_digest_milliseconds"] = time.Since(canonicalStart).Seconds() * 1000
	metrics["inclusive_wall_milliseconds"] = time.Since(totalStart).Seconds() * 1000
	return value, metrics, nil
}

func fingerprintEntry(root, path string) (M, error) {
	info, err := os.Lstat(path)
	if err != nil {
		return nil, err
	}
	rel, err := pathInside(root, path)
	if err != nil {
		return nil, err
	}
	kind, hash, size := "REGULAR", "", int64(0)
	if info.Mode()&os.ModeSymlink != 0 {
		kind = "SYMLINK"
		target, err := os.Readlink(path)
		if err != nil {
			return nil, err
		}
		hash, size = digest([]byte(target)), int64(len(target))
	} else if info.Mode().IsRegular() {
		file, err := os.Open(path)
		if err != nil {
			return nil, err
		}
		h := sha256.New()
		size, err = io.Copy(h, file)
		closeErr := file.Close()
		if err != nil {
			return nil, err
		}
		if closeErr != nil {
			return nil, closeErr
		}
		hash = hex.EncodeToString(h.Sum(nil))
	} else {
		return nil, fmt.Errorf("unsupported origin entry: %s", rel)
	}
	return M{"path": rel, "sha256": hash, "byte_length": size, "entry_kind": kind, "mode": uint32(info.Mode())}, nil
}
