package main

import (
	"crypto/sha256"
	"encoding/hex"
	"os"
	"path/filepath"
)

// accountHash identifies a linked account without storing its number.
func accountHash(user string) string {
	sum := sha256.Sum256([]byte(user))
	return hex.EncodeToString(sum[:8])
}

// adoptAccount records whose data is cached and removes the caches of anybody else. It returns
// true when something may have been removed, so in-memory copies have to be dropped too.
// An empty account means no device is linked: caches of an unknown owner are removed then.
func adoptAccount(data, account string) bool {
	path := filepath.Join(data, "account")
	old, err := os.ReadFile(path)
	known := err == nil
	drop := false
	if account == "" {
		drop = !known
	} else {
		drop = known && string(old) != account
		_ = os.WriteFile(path, []byte(account), 0o600)
	}
	if drop {
		_ = os.RemoveAll(filepath.Join(data, "avatars"))
		_ = os.Remove(filepath.Join(data, "callable.json"))
	}
	return drop
}
