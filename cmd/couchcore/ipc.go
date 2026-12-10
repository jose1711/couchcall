package main

import (
	"bufio"
	"encoding/binary"
	"encoding/json"
	"io"
	"os"
	"sync"
)

// A frame between the app and the core: 1 byte kind, 4 bytes length (big endian), data.
const (
	kindEvent     = 'E' // core → app, JSON
	kindPeerAudio = 'A' // core → app, 16 kHz mono s16le PCM
	kindPeerVideo = 'V' // core → app, H.264 Annex-B access unit
	kindCommand   = 'C' // app → core, JSON
	kindMicAudio  = 'a' // app → core, PCM, exactly one frame (960 samples)
	kindCamVideo  = 'v' // app → core, H.264 Annex-B access unit

	maxFrame = 4 << 20
)

var (
	outMu sync.Mutex
	out   = bufio.NewWriter(os.Stdout)
)

func send(kind byte, data []byte) {
	outMu.Lock()
	defer outMu.Unlock()
	var head [5]byte
	head[0] = kind
	binary.BigEndian.PutUint32(head[1:], uint32(len(data)))
	_, _ = out.Write(head[:])
	_, _ = out.Write(data)
	if err := out.Flush(); err != nil {
		os.Exit(0) // the app is gone
	}
}

func event(name string, fields map[string]any) {
	if fields == nil {
		fields = map[string]any{}
	}
	fields["event"] = name
	data, err := json.Marshal(fields)
	if err == nil {
		send(kindEvent, data)
	}
}

func receive(r io.Reader) (byte, []byte, error) {
	var head [5]byte
	if _, err := io.ReadFull(r, head[:]); err != nil {
		return 0, nil, err
	}
	n := binary.BigEndian.Uint32(head[1:])
	if n > maxFrame {
		return 0, nil, io.ErrShortBuffer
	}
	data := make([]byte, n)
	_, err := io.ReadFull(r, data)
	return head[0], data, err
}
