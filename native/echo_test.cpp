// On-device test: a synthetic delayed echo; measures suppression and CPU load.
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include "echo.h"

using tvecho::kBlock;
using tvecho::kRate;

int main() {
  const int seconds = 20, delay = kRate * 300 / 1000;
  std::vector<int16_t> far(seconds * kRate);
  unsigned seed = 1;
  double low = 0;
  for (size_t i = 0; i < far.size(); i++) {
    // Noise with a varying level, roughly like speech.
    low = 0.7 * low + 0.3 * ((rand_r(&seed) % 2001) - 1000);
    double envelope = 0.5 + 0.5 * std::sin(2 * M_PI * 1.3 * i / kRate);
    far[i] = static_cast<int16_t>(8 * low * envelope * envelope);
  }
  tvecho::Canceller canceller;
  double before = 0, after = 0;
  auto start = std::chrono::steady_clock::now();
  for (size_t at = 0; at + kBlock <= far.size(); at += kBlock) {
    canceller.Render(&far[at]);
    int16_t mic[kBlock];
    for (int i = 0; i < kBlock; i++) mic[i] = at + i >= delay ? far[at + i - delay] / 3 : 0;
    double input = 0;
    for (int v : mic) input += double(v) * v;
    canceller.Capture(mic, 200);
    if (at > far.size() / 2) {  // after convergence
      before += input;
      for (int v : mic) after += double(v) * v;
    }
  }
  double spent = std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
  printf("suppression %.1f dB (with +9 dB gain), CPU %.1f %% of one core\n",
         10 * std::log10(before / (after + 1)), 100 * spent / seconds);
}
