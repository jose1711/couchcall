package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/binary"
	"fmt"
	"io"
	"os"
	"os/exec"
	"sync/atomic"
	"time"

	"github.com/purpshell/meowcaller"
)

// media holds the ffmpeg/ffplay processes and files of one call.
type media struct {
	cmds    []*exec.Cmd
	closers []io.Closer

	audioIn, videoIn, videoOut atomic.Int64
}

func (m *media) start(cmd *exec.Cmd) error {
	cmd.Stderr = os.Stderr
	if err := cmd.Start(); err != nil {
		return fmt.Errorf("%s: %w", cmd.Args[0], err)
	}
	m.cmds = append(m.cmds, cmd)
	return nil
}

func (m *media) close() {
	for _, c := range m.closers {
		_ = c.Close()
	}
	for _, cmd := range m.cmds {
		_ = cmd.Process.Kill()
		_ = cmd.Wait()
	}
	fmt.Printf("audio frames received: %d, video frames received: %d, video frames sent: %d\n",
		m.audioIn.Load(), m.videoIn.Load(), m.videoOut.Load())
}

// pipeTo starts a player and returns a non-blocking write; data is dropped when it lags.
func (m *media) pipeTo(cmd *exec.Cmd) (func([]byte), error) {
	stdin, err := cmd.StdinPipe()
	if err != nil {
		return nil, err
	}
	if err := m.start(cmd); err != nil {
		return nil, err
	}
	queue := make(chan []byte, 64)
	go func() {
		for b := range queue {
			if _, err := stdin.Write(b); err != nil {
				return
			}
		}
	}()
	return func(b []byte) {
		select {
		case queue <- b:
		default:
		}
	}, nil
}

type micSource struct{ r io.ReadCloser }

func (s micSource) ReadFrame() ([]float32, error) {
	var raw [meowcaller.FrameSamples]int16
	if err := binary.Read(s.r, binary.LittleEndian, &raw); err != nil {
		return nil, io.EOF
	}
	pcm := make([]float32, len(raw))
	for i, v := range raw {
		pcm[i] = float32(v) / 32768
	}
	return pcm, nil
}

func (s micSource) Close() error { return s.r.Close() }

func attach(ctx context.Context, call *meowcaller.Call, video bool, camera string, record bool) (*media, error) {
	m := &media{}
	speaker, err := m.pipeTo(exec.Command("ffplay", "-loglevel", "error", "-nodisp", "-fflags", "nobuffer",
		"-f", "s16le", "-ar", "16000", "-ch_layout", "mono", "-"))
	if err != nil {
		return m, err
	}
	call.Receive(meowcaller.SinkFunc(func(pcm []float32) {
		m.audioIn.Add(1)
		out := make([]byte, 2*len(pcm))
		for i, v := range pcm {
			binary.LittleEndian.PutUint16(out[2*i:], uint16(int16(max(-1, min(1, v))*32767)))
		}
		speaker(out)
	}))

	mic := exec.Command("ffmpeg", "-loglevel", "error", "-f", "pulse", "-fragment_size", "1920", "-i", "default",
		"-ar", "16000", "-ac", "1", "-f", "s16le", "-")
	micOut, err := mic.StdoutPipe()
	if err != nil {
		return m, err
	}
	if err := m.start(mic); err != nil {
		return m, err
	}
	call.Play(micSource{micOut})

	// Received video goes to an ffplay window, and to a file only when asked for.
	var file io.Writer = io.Discard
	if record {
		if err := os.MkdirAll("recordings", 0o700); err != nil {
			return m, err
		}
		f, err := os.OpenFile("recordings/received.h264", os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
		if err != nil {
			return m, err
		}
		m.closers = append(m.closers, f)
		file = f
	}
	var window func([]byte)
	call.ReceiveVideo(meowcaller.VideoSinkFunc(func(unit []byte) {
		if m.videoIn.Add(1) == 1 {
			window, err = m.pipeTo(exec.Command("ffplay", "-loglevel", "error", "-fflags", "nobuffer",
				"-flags", "low_delay", "-window_title", "peer", "-f", "h264", "-"))
			if err != nil {
				fmt.Fprintln(os.Stderr, err)
			}
		}
		unit = bytes.Clone(unit)
		_, _ = file.Write(unit)
		if window != nil {
			window(unit)
		}
	}))

	if video {
		return m, m.sendCamera(ctx, call, camera)
	}
	return m, nil
}

// accessUnitDelimiter starts a type 9 NAL unit, which x264 with aud=1 puts before every frame.
var accessUnitDelimiter = []byte{0, 0, 0, 1, 9}

func splitAccessUnits(data []byte, atEOF bool) (int, []byte, error) {
	if len(data) > 5 {
		if i := bytes.Index(data[5:], accessUnitDelimiter); i >= 0 {
			return i + 5, data[:i+5], nil
		}
	}
	if atEOF && len(data) > 0 {
		return len(data), data, nil
	}
	return 0, nil, nil
}

func (m *media) sendCamera(ctx context.Context, call *meowcaller.Call, camera string) error {
	cam := exec.CommandContext(ctx, "ffmpeg", "-loglevel", "error", "-f", "v4l2", "-framerate", "30",
		"-video_size", "640x480", "-i", camera, "-vf", "fps=15", "-pix_fmt", "yuv420p",
		"-c:v", "libx264", "-profile:v", "baseline", "-preset", "veryfast", "-tune", "zerolatency",
		"-b:v", "500k", "-g", "30", "-x264-params", "aud=1:repeat-headers=1", "-f", "h264", "-")
	out, err := cam.StdoutPipe()
	if err != nil {
		return err
	}
	if err := m.start(cam); err != nil {
		return err
	}
	go func() {
		scan := bufio.NewScanner(out)
		scan.Buffer(make([]byte, 64<<10), 4<<20)
		scan.Split(splitAccessUnits)
		for scan.Scan() {
			// Sending fails until the call is established, the frame is dropped then.
			if call.SendVideoWithDuration(bytes.Clone(scan.Bytes()), time.Second/15) == nil {
				m.videoOut.Add(1)
			}
		}
	}()
	return nil
}
