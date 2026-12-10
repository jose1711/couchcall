// mlowbench measures whether a device can run the MLow codec in real time.
package main

import (
	"fmt"
	"math"
	"math/rand"
	"runtime"
	"time"

	"github.com/purpshell/meowcaller/mlow"
)

const (
	rate    = 16000
	samples = 960 // 60 ms
	seconds = 30
)

func main() {
	rng := rand.New(rand.NewSource(1))
	frames := make([][]float32, seconds*rate/samples)
	for f := range frames {
		pcm := make([]float32, samples)
		for i := range pcm {
			t := float64(f*samples+i) / rate
			pcm[i] = float32(0.3*math.Sin(2*math.Pi*220*t) + 0.2*math.Sin(2*math.Pi*1375*t) + 0.05*(rng.Float64()*2-1))
		}
		frames[f] = pcm
	}

	enc, dec := mlow.NewMlowEncoder(), mlow.NewMlowDecoder()
	var encTime, decTime time.Duration
	for _, pcm := range frames {
		start := time.Now()
		data, err := enc.Encode(pcm)
		encTime += time.Since(start)
		if err != nil {
			panic(err)
		}
		start = time.Now()
		dec.Decode(data)
		decTime += time.Since(start)
	}
	audio := time.Duration(len(frames)) * samples * time.Second / rate
	fmt.Printf("%s/%s, audio %v\n", runtime.GOOS, runtime.GOARCH, audio)
	for _, r := range []struct {
		name string
		t    time.Duration
	}{{"encode", encTime}, {"decode", decTime}} {
		fmt.Printf("%s: %v = %.1f %% of one core\n", r.name, r.t.Round(time.Millisecond), 100*r.t.Seconds()/audio.Seconds())
	}
}
