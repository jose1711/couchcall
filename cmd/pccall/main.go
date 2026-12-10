// pccall is a PC test client for trying calls through meowcaller without a TV.
//
//	pccall                         wait for an incoming call (Enter = answer)
//	pccall -call +421900000000     call a number
//	pccall -video                  send the camera picture too
//	pccall -record                 save the received video to recordings/
//
// Needs ffmpeg and ffplay. Use headphones, there is no echo cancellation.
// Ctrl+C hangs up and quits.
package main

import (
	"bufio"
	"context"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"

	"github.com/mdp/qrterminal/v3"
	"github.com/polymorfa/hypermeow"
	"github.com/polymorfa/hypermeow/store"
	"github.com/polymorfa/hypermeow/store/sqlstore"
	"github.com/polymorfa/hypermeow/types/events"
	waLog "github.com/polymorfa/hypermeow/util/log"
	"github.com/purpshell/meowcaller"
	"github.com/rs/zerolog"
	"google.golang.org/protobuf/proto"
	_ "modernc.org/sqlite"
)

func main() {
	number := flag.String("call", "", "number to call, in international format")
	video := flag.Bool("video", false, "send the camera picture")
	camera := flag.String("camera", "/dev/video0", "camera device")
	record := flag.Bool("record", false, "save the received video to recordings/")
	flag.Parse()
	if err := run(*number, *video, *camera, *record); err != nil {
		fmt.Fprintln(os.Stderr, "pccall:", err)
		os.Exit(1)
	}
}

// openStore opens the linked device keys. They are outside the repository, owner-readable only.
func openStore(ctx context.Context) (*store.Device, error) {
	base, err := os.UserConfigDir()
	if err != nil {
		return nil, err
	}
	dir := filepath.Join(base, "couchcall")
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	dsn := "file:" + filepath.Join(dir, "device.db") + "?_pragma=foreign_keys(1)&_pragma=busy_timeout(5000)"
	container, err := sqlstore.New(ctx, "sqlite", dsn, waLog.Noop)
	if err != nil {
		return nil, err
	}
	return container.GetFirstDevice(ctx)
}

func run(number string, video bool, camera string, record bool) error {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt)
	defer stop()

	device, err := openStore(ctx)
	if err != nil {
		return err
	}
	store.DeviceProps.Os = proto.String("Couchcall PC test")
	// WhatsApp rejects outdated versions (405) and the one built into the library gets old.
	if latest, err := whatsmeow.GetLatestVersion(ctx, nil); err != nil {
		fmt.Fprintln(os.Stderr, "could not get the current version:", err)
	} else {
		store.SetWAVersion(*latest)
	}
	wa := whatsmeow.NewClient(device, waLog.Stdout("wa", "WARN", true))
	// meowcaller has to hook in before connecting.
	// Info level shows the signalling progress, keys are not logged.
	logger := zerolog.New(zerolog.ConsoleWriter{Out: os.Stderr, TimeFormat: "15:04:05.000"}).
		Level(zerolog.InfoLevel).With().Timestamp().Logger()
	calls := meowcaller.NewClient(wa, meowcaller.WithLogger(logger))

	connected := make(chan struct{}, 1)
	wa.AddEventHandler(func(evt any) {
		if _, ok := evt.(*events.Connected); ok {
			select {
			case connected <- struct{}{}:
			default:
			}
		}
	})

	enter := make(chan struct{}, 1)
	go func() {
		for in := bufio.NewScanner(os.Stdin); in.Scan(); {
			select {
			case enter <- struct{}{}:
			default:
			}
		}
	}()

	incoming := make(chan *meowcaller.Call, 1)
	calls.OnIncomingCall(func(call *meowcaller.Call) {
		select {
		case incoming <- call:
		default:
			_ = call.Reject()
		}
	})

	if wa.Store.ID == nil {
		qr, err := wa.GetQRChannel(ctx)
		if err != nil {
			return err
		}
		if err := wa.Connect(); err != nil {
			return err
		}
		for item := range qr {
			if item.Event == "code" {
				fmt.Println("Scan with: WhatsApp → Linked devices → Link a device")
				qrterminal.GenerateHalfBlock(item.Code, qrterminal.L, os.Stdout)
			} else {
				fmt.Println("pairing:", item.Event)
			}
		}
	} else if err := wa.Connect(); err != nil {
		return err
	}
	defer wa.Disconnect()

	select {
	case <-connected:
	case <-ctx.Done():
		return nil
	}
	fmt.Println("connected")

	var call *meowcaller.Call
	if number != "" {
		call, err = calls.CallWithOptions(ctx, number, meowcaller.CallOptions{Video: video})
		if err != nil {
			return err
		}
	} else {
		fmt.Println("waiting for a call…")
		select {
		case call = <-incoming:
		case <-ctx.Done():
			return nil
		}
		ringing := make(chan string, 1)
		call.OnEnd(func(reason string) { ringing <- reason })
		// An Enter pressed before the ringing does not count.
		select {
		case <-enter:
		default:
		}
		fmt.Printf("%s is calling (video: %v) – Enter answers, Ctrl+C rejects\n", call.Peer().User, call.IsVideo())
		select {
		case reason := <-ringing:
			return fmt.Errorf("the call ended before it was answered: %s", reason)
		case <-enter:
		case <-ctx.Done():
			return call.Reject()
		}
	}

	ended := make(chan string, 1)
	call.OnEnd(func(reason string) { ended <- reason })
	call.OnStateChange(func(phase meowcaller.CallPhase) { fmt.Println("state:", phase) })
	media, err := attach(ctx, call, video, camera, record)
	if err != nil {
		_ = call.Hangup()
		return err
	}
	defer media.close()
	if number == "" {
		if err := call.Answer(); err != nil {
			return err
		}
	}

	select {
	case reason := <-ended:
		fmt.Println("call ended:", reason)
		return nil
	case <-ctx.Done():
		return call.Hangup()
	}
}
