// Echo and noise cancellation (WebRTC AEC3) for 16 kHz mono PCM in 10 ms blocks.
#pragma once
#include <cstddef>
#include <cstdint>
#include <modules/audio_processing/include/audio_processing.h>

namespace tvecho {

constexpr int kRate = 16000;
constexpr int kBlock = kRate / 100;  // 10 ms

class Canceller {
 public:
  Canceller() : apm_(webrtc::AudioProcessingBuilder().Create()), format_(kRate, 1) {
    webrtc::AudioProcessing::Config config;
    config.high_pass_filter.enabled = true;
    config.echo_canceller.enabled = true;
    config.echo_canceller.mobile_mode = false;  // AEC3, estimates the delay itself
    config.noise_suppression.enabled = true;
    config.noise_suppression.level = webrtc::AudioProcessing::Config::NoiseSuppression::kModerate;
    // Gain only after echo cancellation, with a limiter.
    config.gain_controller2.enabled = true;
    config.gain_controller2.fixed_digital.gain_db = 9.0f;
    apm_->ApplyConfig(config);
  }

  // Audio going to the speakers.
  void Render(const int16_t* in) {
    int16_t out[kBlock];
    apm_->ProcessReverseStream(in, format_, format_, out);
  }

  // Microphone audio, processed in place.
  void Capture(int16_t* data, int delay_ms) {
    apm_->set_stream_delay_ms(delay_ms);
    apm_->ProcessStream(data, format_, format_, data);
  }

  webrtc::AudioProcessingStats Stats() { return apm_->GetStatistics(); }

 private:
  rtc::scoped_refptr<webrtc::AudioProcessing> apm_;
  const webrtc::StreamConfig format_;
};

}  // namespace tvecho
