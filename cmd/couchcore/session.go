package main

import (
	"context"
	"encoding/binary"
	"io"
	"sync"
	"time"

	"github.com/purpshell/meowcaller"
)

// session is one call.
type session struct {
	call  *meowcaller.Call
	mic   chan []float32
	done  chan struct{}
	close sync.Once

	videoMu   sync.Mutex
	lastVideo time.Time
}

func (s *session) ReadFrame() ([]float32, error) {
	select {
	case frame := <-s.mic:
		return frame, nil
	case <-s.done:
		return nil, io.EOF
	}
}

func (s *session) Close() error {
	s.close.Do(func() { close(s.done) })
	return nil
}

// pushMic never blocks; when falling behind it drops the oldest frame so latency does not grow.
func (s *session) pushMic(data []byte) {
	if len(data) != 2*meowcaller.FrameSamples {
		return
	}
	pcm := make([]float32, meowcaller.FrameSamples)
	for i := range pcm {
		pcm[i] = float32(int16(binary.LittleEndian.Uint16(data[2*i:]))) / 32768
	}
	for {
		select {
		case s.mic <- pcm:
			return
		default:
		}
		select {
		case <-s.mic:
		default:
		}
	}
}

func (s *session) pushVideo(unit []byte) {
	s.videoMu.Lock()
	defer s.videoMu.Unlock()
	now := time.Now()
	var step time.Duration
	if !s.lastVideo.IsZero() {
		step = min(now.Sub(s.lastVideo), time.Second)
	}
	// Until the call is established sending fails and the frame is dropped.
	if s.call.SendVideoWithDuration(unit, step) == nil {
		s.lastVideo = now
	}
}

// peerVideo forwards the peer's video to the app.
type peerVideo struct{}

func (peerVideo) WriteVideo(unit []byte) error {
	send(kindPeerVideo, unit)
	return nil
}

func (peerVideo) Close() error { return nil }

// SetOrientation: the phone's orientation travels with the video packets and the library
// only reports it to a sink implementing this method.
func (peerVideo) SetOrientation(orientation int) {
	event("videoState", map[string]any{"orientation": orientation})
}

type core struct {
	ctx            context.Context
	avatarRequests chan string

	mu      sync.Mutex
	current *session
}

func (c *core) session() *session {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.current
}

func (c *core) end(s *session, reason string) {
	c.mu.Lock()
	active := c.current == s
	if active {
		c.current = nil
	}
	c.mu.Unlock()
	_ = s.Close()
	if active {
		event("ended", map[string]any{"reason": string(redact([]byte(reason)))})
	}
}

// adopt wires up the call's media and callbacks. Returns nil when another call is running.
func (c *core) adopt(call *meowcaller.Call) *session {
	s := &session{call: call, mic: make(chan []float32, 4), done: make(chan struct{})}
	c.mu.Lock()
	if c.current != nil {
		c.mu.Unlock()
		return nil
	}
	c.current = s
	c.mu.Unlock()

	call.OnEnd(func(reason string) { c.end(s, reason) })
	call.OnReady(func() { event("active", nil) })
	call.OnVideoKeyframeRequest(func() { event("keyframe", nil) })
	call.Receive(meowcaller.SinkFunc(func(pcm []float32) {
		data := make([]byte, 2*len(pcm))
		for i, v := range pcm {
			binary.LittleEndian.PutUint16(data[2*i:], uint16(int16(max(-1, min(1, v))*32767)))
		}
		send(kindPeerAudio, data)
	}))
	call.ReceiveVideo(peerVideo{})
	call.Play(s)
	return s
}
