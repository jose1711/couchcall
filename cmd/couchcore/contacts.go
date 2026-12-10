package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/types"
)

// How long an answer "can this number be called" is trusted.
const registrationMaxAge = 7 * 24 * time.Hour

type contact struct {
	ID   string `json:"id"`
	Name string `json:"name"`
	// PN is the phone number address, so the app can migrate settings when ID changes.
	PN string `json:"pn,omitempty"`
}

type registration struct {
	On      bool      `json:"on"`
	Checked time.Time `json:"checked"`
}

// addressBook sends the app the saved contacts that are on WhatsApp.
type addressBook struct {
	mu   sync.Mutex
	path string
	// Registered by phone number.
	known map[string]registration
}

func newAddressBook(data string) *addressBook {
	b := &addressBook{path: filepath.Join(data, "callable.json"), known: map[string]registration{}}
	if raw, err := os.ReadFile(b.path); err == nil {
		_ = json.Unmarshal(raw, &b.known)
	}
	return b
}

// reset forgets what was loaded for a previous account.
func (b *addressBook) reset() {
	b.mu.Lock()
	defer b.mu.Unlock()
	b.known = map[string]registration{}
}

// send emits the list. It queries the server, so it must not be called from an event handler
// directly (use a goroutine).
func (b *addressBook) send(ctx context.Context, wa *whatsmeow.Client) {
	b.mu.Lock()
	defer b.mu.Unlock()
	all, err := wa.Store.Contacts.GetAllContacts(ctx)
	if err != nil {
		return
	}
	var unknown []string
	servers := map[string]int{}
	for jid, info := range all {
		if info.FullName != "" {
			servers[jid.Server]++
		}
	}
	fmt.Fprintln(logOutput, "contacts by address:", servers)
	for jid, info := range all {
		if info.FullName == "" || jid.Server != types.DefaultUserServer {
			continue
		}
		if r, ok := b.known[jid.User]; !ok || time.Since(r.Checked) > registrationMaxAge {
			unknown = append(unknown, "+"+jid.User)
		}
	}
	if len(unknown) > 0 {
		b.check(ctx, wa, unknown)
	}

	byID := map[string]contact{}
	hidden := 0
	for jid, info := range all {
		if info.FullName == "" || (jid.Server != types.DefaultUserServer && jid.Server != types.HiddenUserServer) {
			continue
		}
		c := contact{ID: jid.String(), Name: info.FullName}
		if jid.Server == types.DefaultUserServer {
			// A number without an answer stays listed.
			if r, ok := b.known[jid.User]; ok && !r.On {
				hidden++
				continue
			}
			c.PN = jid.String()
			if lid, err := wa.Store.LIDs.GetLIDForPN(ctx, jid); err == nil && !lid.IsEmpty() {
				c.ID = lid.String()
			}
		}
		// The same person can be stored under both addresses.
		if old, ok := byID[c.ID]; !ok || old.PN == "" {
			byID[c.ID] = c
		}
	}
	list := make([]contact, 0, len(byID))
	for _, c := range byID {
		list = append(list, c)
	}
	sort.Slice(list, func(i, j int) bool { return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name) })
	fmt.Fprintf(logOutput, "contacts: %d on WhatsApp, %d without it hidden\n", len(list), hidden)
	event("contacts", map[string]any{"list": list})
}

func (b *addressBook) check(ctx context.Context, wa *whatsmeow.Client, phones []string) {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	answers, err := wa.IsOnWhatsApp(ctx, phones)
	if err != nil {
		fmt.Fprintln(logOutput, "contact check:", err)
		return
	}
	// Being registered is not enough: a number without any active device cannot be called.
	var registered []types.JID
	numbers := map[types.JID]string{}
	for _, a := range answers {
		number := strings.TrimPrefix(a.Query, "+")
		if number == "" {
			number = a.PhoneNumber.User
		}
		if number == "" {
			continue
		}
		b.known[number] = registration{Checked: time.Now()}
		if a.IsIn {
			jid := a.JID.ToNonAD()
			registered = append(registered, jid)
			numbers[jid] = number
		}
	}
	devices, err := wa.GetUserDevices(ctx, registered)
	if err != nil {
		fmt.Fprintln(logOutput, "device check:", err)
		// Better to list too many than to hide a contact that works.
		for _, number := range numbers {
			b.known[number] = registration{On: true, Checked: time.Now()}
		}
	}
	active := 0
	for _, device := range devices {
		if number, ok := numbers[device.ToNonAD()]; ok && !b.known[number].On {
			b.known[number] = registration{On: true, Checked: time.Now()}
			active++
		}
	}
	fmt.Fprintf(logOutput, "contact check: asked %d, answered %d, registered %d, with a device %d (%d devices)\n",
		len(phones), len(answers), len(registered), active, len(devices))
	if raw, err := json.Marshal(b.known); err == nil {
		_ = os.WriteFile(b.path, raw, 0o600)
	}
}
