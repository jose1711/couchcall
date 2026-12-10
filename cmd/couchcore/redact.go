package main

import (
	"io"
	"os"
	"regexp"
)

// Everything on stderr ends up in the Android log, which other tools and bug reports can read.
// Account identifiers, call IDs, phone numbers and URLs are removed unless -debug is set.
var private = []struct {
	pattern *regexp.Regexp
	with    []byte
}{
	{regexp.MustCompile(`[0-9]+([.:][0-9]+)*@(lid|s\.whatsapp\.net|c\.us|g\.us)`), []byte("<id>")},
	{regexp.MustCompile(`https?://[^\s"]+`), []byte("<url>")},
	{regexp.MustCompile(`\b[0-9A-F]{20,}\b`), []byte("<call>")},
	{regexp.MustCompile(`\+?\b[0-9]{9,}\b`), []byte("<number>")},
}

func redact(data []byte) []byte {
	for _, p := range private {
		data = p.pattern.ReplaceAll(data, p.with)
	}
	return data
}

type redactor struct{ out io.Writer }

func (r redactor) Write(data []byte) (int, error) {
	if _, err := r.out.Write(redact(data)); err != nil {
		return 0, err
	}
	return len(data), nil
}

// logOutput is where all diagnostics go; replaced by plain stderr with -debug.
var logOutput io.Writer = redactor{os.Stderr}
