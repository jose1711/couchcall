// couchcore is the core of the TV app: the WhatsApp connection and calls.
// It talks to the app over stdin/stdout.
package main

import (
	"bufio"
	"context"
	"encoding/base64"
	"encoding/json"
	"flag"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/store"
	"github.com/polymorfa/hypermeow/store/sqlstore"
	"github.com/polymorfa/hypermeow/types"
	"github.com/polymorfa/hypermeow/types/events"
	waLog "github.com/polymorfa/hypermeow/util/log"
	"github.com/purpshell/meowcaller"
	"github.com/rs/zerolog"
	"google.golang.org/protobuf/proto"
	_ "modernc.org/sqlite"
	"rsc.io/qr"
)

type command struct {
	Cmd   string `json:"cmd"`
	ID    string `json:"id"`
	Video bool   `json:"video"`
}

type contact struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

func main() {
	data := flag.String("data", ".", "directory for the linked device keys")
	debug := flag.Bool("debug", false, "verbose logging")
	flag.Parse()
	if err := run(*data, *debug); err != nil {
		event("fatal", map[string]any{"message": err.Error()})
		os.Exit(1)
	}
}

func run(data string, debug bool) error {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	dsn := "file:" + filepath.Join(data, "device.db") + "?_pragma=foreign_keys(1)&_pragma=busy_timeout(5000)"
	container, err := sqlstore.New(ctx, "sqlite", dsn, waLog.Noop)
	if err != nil {
		return err
	}
	device, err := container.GetFirstDevice(ctx)
	if err != nil {
		return err
	}
	store.DeviceProps.Os = proto.String("Couchcall")
	if latest, err := whatsmeow.GetLatestVersion(ctx, nil); err == nil {
		store.SetWAVersion(*latest)
	}

	// stdout belongs to the protocol, logs go to stderr (and from there to logcat).
	level := zerolog.InfoLevel
	if debug {
		level = zerolog.DebugLevel
	}
	logger := zerolog.New(os.Stderr).Level(level)
	wa := whatsmeow.NewClient(device, waLog.Noop)
	calls := meowcaller.NewClient(wa, meowcaller.WithLogger(logger))
	c := &core{ctx: ctx, avatarRequests: make(chan string, 64)}
	go avatars(ctx, wa, data, c.avatarRequests)

	calls.OnIncomingCall(func(call *meowcaller.Call) {
		if c.adopt(call) == nil {
			_ = call.Reject()
			return
		}
		event("incoming", map[string]any{"id": call.Peer().ToNonAD().String(), "name": displayName(ctx, wa, call.Peer()), "video": call.IsVideo()})
	})
	wa.AddEventHandler(func(evt any) {
		switch e := evt.(type) {
		case *events.Connected:
			event("ready", nil)
			sendContacts(ctx, wa)
		case *events.Disconnected:
			event("offline", nil)
		case *events.AppStateSyncComplete:
			sendContacts(ctx, wa)
		case *events.LoggedOut:
			event("fatal", map[string]any{"code": "logged_out", "message": e.Reason.String()})
			os.Exit(1)
		}
	})

	if wa.Store.ID == nil {
		codes, err := wa.GetQRChannel(ctx)
		if err != nil {
			return err
		}
		go func() {
			for item := range codes {
				switch item.Event {
				case "code":
					if code, err := qr.Encode(item.Code, qr.L); err == nil {
						event("qr", map[string]any{"png": base64.StdEncoding.EncodeToString(code.PNG())})
					}
				case "success":
				default:
					// The codes have expired; the app starts the core again.
					os.Exit(2)
				}
			}
		}()
	}
	// Right after the TV boots there may be no network yet.
	for {
		if err := wa.Connect(); err == nil {
			break
		}
		event("offline", nil)
		time.Sleep(3 * time.Second)
	}
	defer wa.Disconnect()

	in := bufio.NewReaderSize(os.Stdin, 64<<10)
	for {
		kind, payload, err := receive(in)
		if err != nil {
			// The app is gone: hang up a running call.
			if s := c.session(); s != nil {
				_ = s.call.Hangup()
			}
			return nil
		}
		switch kind {
		case kindMicAudio:
			if s := c.session(); s != nil {
				s.pushMic(payload)
			}
		case kindCamVideo:
			if s := c.session(); s != nil {
				s.pushVideo(payload)
			}
		case kindCommand:
			var cmd command
			if json.Unmarshal(payload, &cmd) == nil {
				c.handle(calls, cmd)
			}
		}
	}
}

func (c *core) handle(calls *meowcaller.Client, cmd command) {
	if cmd.Cmd == "call" {
		if c.session() != nil {
			return
		}
		call, err := calls.CallWithOptions(c.ctx, cmd.ID, meowcaller.CallOptions{Video: cmd.Video})
		if err != nil {
			event("ended", map[string]any{"reason": err.Error()})
			return
		}
		c.adopt(call)
		return
	}
	if cmd.Cmd == "avatar" {
		select {
		case c.avatarRequests <- cmd.ID:
		default:
		}
		return
	}
	s := c.session()
	if s == nil {
		return
	}
	var err error
	switch cmd.Cmd {
	case "answer":
		err = s.call.Answer()
	case "reject":
		err = s.call.Reject()
		c.end(s, "rejected")
	case "hangup":
		err = s.call.Hangup()
		c.end(s, "hangup")
	}
	if err != nil {
		c.end(s, err.Error())
	}
}

func displayName(ctx context.Context, wa *whatsmeow.Client, jid types.JID) string {
	jid = jid.ToNonAD()
	if jid.Server == types.HiddenUserServer {
		if pn, err := wa.Store.LIDs.GetPNForLID(ctx, jid); err == nil && !pn.IsEmpty() {
			jid = pn
		}
	}
	if info, err := wa.Store.Contacts.GetContact(ctx, jid); err == nil && info.Found {
		if name := contactName(info); name != "" {
			return name
		}
	}
	if jid.Server == types.DefaultUserServer {
		return "+" + jid.User
	}
	return "" // the app shows a localised "unknown"
}

func contactName(info types.ContactInfo) string {
	for _, name := range []string{info.FullName, info.FirstName, info.PushName, info.BusinessName} {
		if name != "" {
			return name
		}
	}
	return ""
}

// sendContacts sends the app the address book contacts (those with a saved name).
func sendContacts(ctx context.Context, wa *whatsmeow.Client) {
	all, err := wa.Store.Contacts.GetAllContacts(ctx)
	if err != nil {
		return
	}
	list := []contact{}
	for jid, info := range all {
		if info.FullName == "" || (jid.Server != types.DefaultUserServer && jid.Server != types.HiddenUserServer) {
			continue
		}
		target := jid
		if jid.Server == types.DefaultUserServer {
			if lid, err := wa.Store.LIDs.GetLIDForPN(ctx, jid); err == nil && !lid.IsEmpty() {
				target = lid
			}
		}
		list = append(list, contact{ID: target.String(), Name: info.FullName})
	}
	sort.Slice(list, func(i, j int) bool { return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name) })
	event("contacts", map[string]any{"list": list})
}
