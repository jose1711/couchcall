#include <jni.h>
#include <vector>
#include "echo.h"

using tvecho::Canceller;
using tvecho::kBlock;

namespace {
Canceller* self(jlong handle) { return reinterpret_cast<Canceller*>(handle); }

std::vector<int16_t> samples(JNIEnv* env, jbyteArray pcm) {
  std::vector<int16_t> data(env->GetArrayLength(pcm) / 2);
  env->GetByteArrayRegion(pcm, 0, data.size() * 2, reinterpret_cast<jbyte*>(data.data()));
  return data;
}
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_io_github_jose1711_couchcall_Echo_create(JNIEnv*, jclass) {
  return reinterpret_cast<jlong>(new Canceller());
}

JNIEXPORT void JNICALL Java_io_github_jose1711_couchcall_Echo_destroy(JNIEnv*, jclass, jlong handle) {
  delete self(handle);
}

JNIEXPORT void JNICALL Java_io_github_jose1711_couchcall_Echo_render(JNIEnv* env, jclass, jlong handle, jbyteArray pcm) {
  auto data = samples(env, pcm);
  for (size_t i = 0; i + kBlock <= data.size(); i += kBlock) self(handle)->Render(&data[i]);
}

JNIEXPORT void JNICALL Java_io_github_jose1711_couchcall_Echo_capture(JNIEnv* env, jclass, jlong handle, jbyteArray pcm,
                                                          jint delayMs) {
  auto data = samples(env, pcm);
  for (size_t i = 0; i + kBlock <= data.size(); i += kBlock) self(handle)->Capture(&data[i], delayMs);
  env->SetByteArrayRegion(pcm, 0, data.size() * 2, reinterpret_cast<const jbyte*>(data.data()));
}

// For the log: echo return loss enhancement (ERLE) in dB and estimated delay in ms.
JNIEXPORT jstring JNICALL Java_io_github_jose1711_couchcall_Echo_stats(JNIEnv* env, jclass, jlong handle) {
  auto stats = self(handle)->Stats();
  char text[96];
  snprintf(text, sizeof text, "ERLE %.1f dB, delay %d ms",
           stats.echo_return_loss_enhancement.value_or(0.0), stats.delay_ms.value_or(-1));
  return env->NewStringUTF(text);
}

}  // extern "C"
