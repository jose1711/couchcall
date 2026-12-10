package main

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"github.com/polymorfa/hypermeow"
)

func TestAdoptAccount(t *testing.T) {
	data := t.TempDir()
	cache := filepath.Join(data, "callable.json")
	fill := func() { _ = os.WriteFile(cache, []byte("{}"), 0o600) }
	exists := func() bool { _, err := os.Stat(cache); return err == nil }

	fill() // left by a version which did not record the owner
	if adoptAccount(data, "a"); !exists() {
		t.Fatal("data of the linked account removed on upgrade")
	}
	if adoptAccount(data, ""); !exists() {
		t.Fatal("unlinking alone must keep the data")
	}
	if adoptAccount(data, "a"); !exists() {
		t.Fatal("same account linked again lost its data")
	}
	if !adoptAccount(data, "b") || exists() {
		t.Fatal("data of another account kept")
	}

	data = t.TempDir()
	cache = filepath.Join(data, "callable.json")
	fill()
	if !adoptAccount(data, "") || exists() {
		t.Fatal("data of an unknown owner kept")
	}
}

func TestPictureGone(t *testing.T) {
	for _, err := range []error{whatsmeow.ErrProfilePictureNotSet, whatsmeow.ErrProfilePictureUnauthorized} {
		if !pictureGone(err) {
			t.Errorf("%v should remove the cached picture", err)
		}
	}
	if pictureGone(errors.New("network is down")) {
		t.Error("a network error must keep the cached picture")
	}
}
