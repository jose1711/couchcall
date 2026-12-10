// couchcore is the core of the TV app: the WhatsApp connection and calls.
// It talks to the app over stdin/stdout.
package main

import (
	"bufio"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"flag"
	"os"
	"path/filepath"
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
		logOutput = os.Stderr
	}
	logger := zerolog.New(logOutput).Level(level)
	wa := whatsmeow.NewClient(device, waLog.Noop)
	calls := meowcaller.NewClient(wa, meowcaller.WithLogger(logger))
	c := &core{ctx: ctx, avatarRequests: make(chan string, 64)}
	go avatars(ctx, wa, data, c.avatarRequests)

	calls.OnIncomingCall(func(call *meowcaller.Call) {
		if c.adopt(call) == nil {
			// Busy: reject, but let the user know somebody tried.
			reportMissed(ctx, wa, call.Peer(), time.Now(), call.IsVideo())
			_ = call.Reject()
			return
		}
		event("incoming", map[string]any{"id": call.Peer().ToNonAD().String(), "name": displayName(ctx, wa, call.Peer()), "video": call.IsVideo()})
	})
	var missed missedCalls
	book := newAddressBook(data)
	wa.AddEventHandler(func(evt any) {
		missed.handle(ctx, wa, evt)
		switch e := evt.(type) {
		case *events.Connected:
			event("ready", map[string]any{"account": accountOf(data, wa)})
			go book.send(ctx, wa)
		case *events.Disconnected:
			event("offline", nil)
		case *events.AppStateSyncComplete:
			go book.send(ctx, wa)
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
			event("ended", map[string]any{"reason": string(redact([]byte(err.Error())))})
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

// accountOf identifies the linked account. When it differs from the previous one, cached
// data of the old account is removed.
func accountOf(data string, wa *whatsmeow.Client) string {
	jid := wa.Store.GetJID()
	sum := sha256.Sum256([]byte(jid.User))
	account := hex.EncodeToString(sum[:8])
	path := filepath.Join(data, "account")
	old, err := os.ReadFile(path)
	if err == nil && string(old) != account {
		_ = os.RemoveAll(filepath.Join(data, "avatars"))
		_ = os.Remove(filepath.Join(data, "callable.json"))
	}
	_ = os.WriteFile(path, []byte(account), 0o600)
	return account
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
