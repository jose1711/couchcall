package main

import (
	"context"
	"errors"
	"fmt"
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

// avatars fetches the picture (cached in data/avatars) and the "about" text of one contact
// at a time, when the app asks.
func avatars(ctx context.Context, wa *whatsmeow.Client, data string, requests <-chan string) {
	dir := filepath.Join(data, "avatars")
	for {
		select {
		case <-ctx.Done():
			return
		case id := <-requests:
			jid, err := types.ParseJID(id)
			if err != nil || strings.ContainsAny(jid.User, `/\.`) {
				continue
			}
			fetchAbout(ctx, wa, id, jid)
			path := filepath.Join(dir, jid.User+".jpg")
			stat, err := os.Stat(path)
			if err == nil {
				event("avatar", map[string]any{"id": id, "path": path})
				if time.Since(stat.ModTime()) < avatarMaxAge {
					continue
				}
			}
			// The directory is removed when the account changes.
			if err := os.MkdirAll(dir, 0o700); err != nil {
				continue
			}
			if err := fetchAvatar(ctx, wa, jid, path); err != nil {
				if pictureGone(err) {
					// Removed or no longer shared with us: drop our copy and tell the app.
					_ = os.Remove(path)
					event("avatar", map[string]any{"id": id, "path": ""})
					continue
				}
				fmt.Fprintln(logOutput, "contact picture:", err)
				continue
			}
			event("avatar", map[string]any{"id": id, "path": path})
		}
	}
}

func fetchAbout(ctx context.Context, wa *whatsmeow.Client, id string, jid types.JID) {
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()
	users, err := wa.GetUserInfo(ctx, []types.JID{jid})
	if err != nil {
		fmt.Fprintln(logOutput, "contact info:", err)
		return
	}
	for _, user := range users {
		event("about", map[string]any{"id": id, "text": user.Status})
		return
	}
}

func pictureGone(err error) bool {
	return errors.Is(err, whatsmeow.ErrProfilePictureNotSet) || errors.Is(err, whatsmeow.ErrProfilePictureUnauthorized)
}

// httpsClient refuses redirects away from HTTPS.
var httpsClient = &http.Client{CheckRedirect: func(req *http.Request, via []*http.Request) error {
	if req.URL.Scheme != "https" || len(via) >= 10 {
		return errors.New("redirect refused")
	}
	return nil
}}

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
	resp, err := httpsClient.Do(req)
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
