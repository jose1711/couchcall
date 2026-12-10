package main

import (
	"context"
	"errors"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/types"
)

const (
	avatarMaxAge   = 24 * time.Hour
	avatarMaxBytes = 2 << 20
)

// avatars downloads pictures one at a time, when the app asks, and caches them in data/avatars.
func avatars(ctx context.Context, wa *whatsmeow.Client, data string, requests <-chan string) {
	dir := filepath.Join(data, "avatars")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return
	}
	for {
		select {
		case <-ctx.Done():
			return
		case id := <-requests:
			jid, err := types.ParseJID(id)
			if err != nil || strings.ContainsAny(jid.User, `/\.`) {
				continue
			}
			path := filepath.Join(dir, jid.User+".jpg")
			stat, err := os.Stat(path)
			if err == nil {
				event("avatar", map[string]any{"id": id, "path": path})
				if time.Since(stat.ModTime()) < avatarMaxAge {
					continue
				}
			}
			if err := fetchAvatar(ctx, wa, jid, path); err != nil {
				os.Stderr.WriteString("contact picture: " + err.Error() + "\n")
				continue
			}
			event("avatar", map[string]any{"id": id, "path": path})
		}
	}
}

func fetchAvatar(ctx context.Context, wa *whatsmeow.Client, jid types.JID, path string) error {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	info, err := wa.GetProfilePictureInfo(ctx, jid, &whatsmeow.GetProfilePictureParams{})
	if err != nil && jid.Server == types.HiddenUserServer {
		if pn, lidErr := wa.Store.LIDs.GetPNForLID(ctx, jid); lidErr == nil && !pn.IsEmpty() {
			info, err = wa.GetProfilePictureInfo(ctx, pn, &whatsmeow.GetProfilePictureParams{})
		}
	}
	if err != nil || info == nil {
		return err
	}
	if !strings.HasPrefix(info.URL, "https://") {
		return errors.New("picture URL is not https")
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, info.URL, nil)
	if err != nil {
		return err
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return &httpError{resp.Status}
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, avatarMaxBytes))
	if err != nil {
		return err
	}
	if err := os.WriteFile(path+".tmp", body, 0o600); err != nil {
		return err
	}
	return os.Rename(path+".tmp", path)
}

type httpError struct{ status string }

func (e *httpError) Error() string { return "HTTP " + e.status }
