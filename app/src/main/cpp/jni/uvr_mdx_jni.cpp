#include <jni.h>

#include <dlfcn.h>
#include <cstdint>
#include <limits>
#include <vector>

namespace {

// ABI-compatible definitions from sherpa-onnx's public c-api.h. The C API is
// loaded from its Android AAR at runtime, keeping sherpa's implementation
// outside this app's own native target.
struct SpleeterConfig { const char* vocals; const char* accompaniment; };
struct UvrConfig { const char* model; };
struct SeparationModelConfig {
  SpleeterConfig spleeter;
  UvrConfig uvr;
  int32_t num_threads;
  int32_t debug;
  const char* provider;
};
struct SeparationConfig { SeparationModelConfig model; };
struct SeparationStem { float** samples; int32_t num_channels; int32_t n; };
struct SeparationOutput {
  const SeparationStem* stems;
  int32_t num_stems;
  int32_t sample_rate;
};

using Engine = void;
using CreateFn = const Engine* (*)(const SeparationConfig*);
using DestroyFn = void (*)(const Engine*);
using OutputRateFn = int32_t (*)(const Engine*);
using ProcessFn = const SeparationOutput* (*)(
    const Engine*, const float* const*, int32_t, int32_t, int32_t);
using DestroyOutputFn = void (*)(const SeparationOutput*);

struct Api {
  void* library = nullptr;
  CreateFn create = nullptr;
  DestroyFn destroy = nullptr;
  OutputRateFn output_rate = nullptr;
  ProcessFn process = nullptr;
  DestroyOutputFn destroy_output = nullptr;
};

Api& GetApi() {
  static Api api;
  if (api.library) return api;
  api.library = dlopen("libsherpa-onnx-c-api.so", RTLD_NOW | RTLD_LOCAL);
  if (!api.library) return api;
  api.create = reinterpret_cast<CreateFn>(dlsym(api.library, "SherpaOnnxCreateOfflineSourceSeparation"));
  api.destroy = reinterpret_cast<DestroyFn>(dlsym(api.library, "SherpaOnnxDestroyOfflineSourceSeparation"));
  api.output_rate = reinterpret_cast<OutputRateFn>(dlsym(api.library, "SherpaOnnxOfflineSourceSeparationGetOutputSampleRate"));
  api.process = reinterpret_cast<ProcessFn>(dlsym(api.library, "SherpaOnnxOfflineSourceSeparationProcess"));
  api.destroy_output = reinterpret_cast<DestroyOutputFn>(dlsym(api.library, "SherpaOnnxDestroySourceSeparationOutput"));
  return api;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_music_bitchord_playback_UvrMdxNative_create(
    JNIEnv* env, jobject /* thiz */, jstring model_path, jint threads) {
  Api& api = GetApi();
  if (!api.create || !api.destroy || !api.output_rate || !api.process || !api.destroy_output) return 0;

  const char* path = env->GetStringUTFChars(model_path, nullptr);
  if (!path) return 0;
  SeparationConfig config{};
  config.model.uvr.model = path;
  config.model.num_threads = threads > 0 ? threads : 1;
  config.model.debug = 0;
  config.model.provider = "cpu";
  const Engine* engine = api.create(&config);
  env->ReleaseStringUTFChars(model_path, path);
  return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_UvrMdxNative_outputSampleRate(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle) {
  Api& api = GetApi();
  if (!api.output_rate || handle == 0) return 0;
  return api.output_rate(reinterpret_cast<const Engine*>(handle));
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_music_bitchord_playback_UvrMdxNative_separate(
    JNIEnv* env, jobject /* thiz */, jlong handle, jfloatArray left_array,
    jfloatArray right_array, jint sample_rate, jint stem_index) {
  Api& api = GetApi();
  if (!api.process || !api.destroy_output || handle == 0 || sample_rate <= 0) return nullptr;
  const jsize n = env->GetArrayLength(left_array);
  if (n <= 0 || env->GetArrayLength(right_array) != n) return nullptr;

  std::vector<float> left(static_cast<size_t>(n));
  std::vector<float> right(static_cast<size_t>(n));
  env->GetFloatArrayRegion(left_array, 0, n, left.data());
  env->GetFloatArrayRegion(right_array, 0, n, right.data());
  if (env->ExceptionCheck()) return nullptr;
  const float* channels[] = {left.data(), right.data()};
  const SeparationOutput* result = api.process(
      reinterpret_cast<const Engine*>(handle), channels, 2, n, sample_rate);
  if (!result) return nullptr;

  jfloatArray output = nullptr;
  // sherpa-onnx puts the direct model output in stems[0] and (input - output) in stems[1].
  // Instrumental models (e.g. Inst_HQ_5) use stem_index = 0; vocal models use stem_index = 1.
  const int32_t idx = (stem_index >= 0 && stem_index < result->num_stems) ? stem_index : 0;
  if (result->num_stems > idx && result->stems[idx].num_channels >= 2 &&
      result->stems[idx].samples && result->stems[idx].samples[0] &&
      result->stems[idx].samples[1] && result->stems[idx].n > 0 &&
      static_cast<int64_t>(result->stems[idx].n) * 2 <= std::numeric_limits<jsize>::max()) {
    const auto& stem = result->stems[idx];
    const jsize frames = stem.n;
    output = env->NewFloatArray(frames * 2);
    if (output) {
      std::vector<float> interleaved(static_cast<size_t>(frames) * 2);
      for (jsize frame = 0; frame < frames; ++frame) {
        interleaved[static_cast<size_t>(frame) * 2] = stem.samples[0][frame];
        interleaved[static_cast<size_t>(frame) * 2 + 1] = stem.samples[1][frame];
      }
      env->SetFloatArrayRegion(output, 0, frames * 2, interleaved.data());
    }
  }
  api.destroy_output(result);
  return output;
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_bitchord_playback_UvrMdxNative_destroy(
    JNIEnv* /* env */, jobject /* thiz */, jlong handle) {
  Api& api = GetApi();
  if (api.destroy && handle != 0) api.destroy(reinterpret_cast<const Engine*>(handle));
}
