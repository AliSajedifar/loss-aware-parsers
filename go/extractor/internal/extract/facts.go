package extract

import (
	"bufio"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"hash"
	"io"
	"os"
	"path/filepath"
	"time"
)

type factsWriter struct {
	target     io.Writer
	hash       hash.Hash
	count      int64
	writeNanos int64
	hashNanos  int64
}

func (w *factsWriter) Write(p []byte) (int, error) {
	start := time.Now()
	n, err := w.target.Write(p)
	w.writeNanos += time.Since(start).Nanoseconds()
	if err == nil && n != len(p) {
		err = io.ErrShortWrite
	}
	if n > 0 {
		start = time.Now()
		_, _ = w.hash.Write(p[:n])
		w.hashNanos += time.Since(start).Nanoseconds()
		w.count += int64(n)
	}
	return n, err
}

func streamFacts(target io.WriteCloser, records []Record) (result M, err error) {
	start := time.Now()
	defer func() {
		closeErr := target.Close()
		if err == nil {
			err = closeErr
		}
		if result != nil {
			result["inclusive_stream_milliseconds"] = time.Since(start).Seconds() * 1000
		}
	}()
	w := &factsWriter{target: target, hash: sha256.New()}
	buffer := bufio.NewWriterSize(w, 64*1024)
	seen := map[string]bool{}
	for _, r := range records {
		k := string(bytesOf(r.Key))
		if seen[k] {
			return nil, fmt.Errorf("duplicate logical key")
		}
		seen[k] = true
		if _, err = buffer.Write(bytesOf(r)); err != nil {
			return nil, err
		}
		if err = buffer.WriteByte('\n'); err != nil {
			return nil, err
		}
	}
	if err = buffer.Flush(); err != nil {
		return nil, err
	}
	return M{"sha256": hex.EncodeToString(w.hash.Sum(nil)), "bytes": w.count,
		"inclusive_stream_milliseconds": time.Since(start).Seconds() * 1000,
		"write_milliseconds":            float64(w.writeNanos) / 1e6,
		"hash_milliseconds":             float64(w.hashNanos) / 1e6}, nil
}

func newFactsFile(path string) (io.WriteCloser, error) {
	return os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0644)
}

// Attempt directory is exclusive. No scientific completion is published until
// serialization, flush, close, rename and the remaining transport writes succeed.
// create is a local fault-injection seam; production always uses newFactsFile.
func publishFacts(out string, input []byte, records []Record, completion, telemetry M, create func(string) (io.WriteCloser, error)) error {
	candidate := filepath.Join(out, "facts.ndjson.tmp")
	f, err := create(candidate)
	if err != nil {
		return err
	}
	metrics, err := streamFacts(f, records)
	if err != nil {
		return err
	}
	if err = os.Rename(candidate, filepath.Join(out, "facts.ndjson")); err != nil {
		return err
	}
	completion["facts_sha256"], completion["facts_bytes"] = metrics["sha256"], metrics["bytes"]
	telemetry["facts_stream"] = metrics
	if err = writeNew(filepath.Join(out, "input.json"), input); err != nil {
		return err
	}
	if err = writeNew(filepath.Join(out, "telemetry.json"), bytesOf(telemetry)); err != nil {
		return err
	}
	completeCandidate := filepath.Join(out, "complete.json.tmp")
	if err = writeNew(completeCandidate, bytesOf(completion)); err != nil {
		return err
	}
	return os.Rename(completeCandidate, filepath.Join(out, "complete.json"))
}
