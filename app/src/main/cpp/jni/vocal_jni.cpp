/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard).
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into BitChord -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

// JNI bridge to the vocal-separation front end.
//
// Unlike the mel front end this one is stereo and linear-frequency, because
// that is what open-unmix was trained on. The layout it produces is bin-major
// rather than frame-major specifically so it matches the model's tensor shape
// [1, 2, bins, frames] with no transpose on the Kotlin side.

#include <jni.h>

#include <vector>

#include "analyzer/vocal_spectrogram.h"

extern "C" {

// Takes the two channels as separate arrays rather than one interleaved one,
// mirroring the planar layout the front end wants and avoiding a deinterleave
// on either side of the boundary.
JNIEXPORT jfloatArray JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeCompute(
    JNIEnv* env,
    jclass /* clazz */,
    jfloatArray left,
    jfloatArray right,
    jdouble sample_rate) {
  if (left == nullptr || right == nullptr) return nullptr;
  const jsize left_count = env->GetArrayLength(left);
  const jsize right_count = env->GetArrayLength(right);

  std::vector<std::vector<float>> channels(2);
  channels[0].resize(static_cast<size_t>(left_count));
  channels[1].resize(static_cast<size_t>(right_count));
  if (left_count > 0) env->GetFloatArrayRegion(left, 0, left_count, channels[0].data());
  if (right_count > 0) env->GetFloatArrayRegion(right, 0, right_count, channels[1].data());

  const bitchord::smart::VocalSpectrogram spectrogram =
      bitchord::smart::ComputeVocalSpectrogram(channels, sample_rate);

  const jsize produced = static_cast<jsize>(spectrogram.values.size());
  jfloatArray result = env->NewFloatArray(produced);
  if (result == nullptr) return nullptr;
  if (produced > 0) {
    env->SetFloatArrayRegion(result, 0, produced, spectrogram.values.data());
  }
  return result;
}

JNIEXPORT jfloatArray JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeInstrumental(
    JNIEnv* env, jclass /* clazz */, jfloatArray left, jfloatArray right,
    jfloatArray vocal_magnitude, jint frames, jfloat amount) {
  const jsize left_count = env->GetArrayLength(left);
  const jsize right_count = env->GetArrayLength(right);
  const jsize mask_count = env->GetArrayLength(vocal_magnitude);
  if (left_count != right_count || left_count <= 0 || frames <= 0) return env->NewFloatArray(0);

  std::vector<std::vector<float>> channels(2);
  channels[0].resize(static_cast<size_t>(left_count));
  channels[1].resize(static_cast<size_t>(right_count));
  std::vector<float> mask(static_cast<size_t>(mask_count));
  env->GetFloatArrayRegion(left, 0, left_count, channels[0].data());
  env->GetFloatArrayRegion(right, 0, right_count, channels[1].data());
  env->GetFloatArrayRegion(vocal_magnitude, 0, mask_count, mask.data());

  const auto separated = bitchord::smart::ReconstructInstrumental(
      channels, mask, static_cast<size_t>(frames), amount);
  if (separated.size() != 2 || separated[0].size() != static_cast<size_t>(left_count)) {
    return env->NewFloatArray(0);
  }
  std::vector<float> interleaved(static_cast<size_t>(left_count) * 2);
  for (jsize i = 0; i < left_count; ++i) {
    interleaved[static_cast<size_t>(i) * 2] = separated[0][static_cast<size_t>(i)];
    interleaved[static_cast<size_t>(i) * 2 + 1] = separated[1][static_cast<size_t>(i)];
  }
  jfloatArray result = env->NewFloatArray(static_cast<jsize>(interleaved.size()));
  if (result != nullptr) env->SetFloatArrayRegion(result, 0, static_cast<jsize>(interleaved.size()), interleaved.data());
  return result;
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeBins(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(bitchord::smart::kVocalSpectrogramBins);
}

JNIEXPORT jdouble JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeSampleRate(
    JNIEnv* /* env */, jclass /* clazz */) {
  return bitchord::smart::kVocalSpectrogramSampleRate;
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeHop(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(bitchord::smart::kVocalSpectrogramHop);
}

JNIEXPORT jint JNICALL
Java_com_music_bitchord_playback_smart_VocalSpectrogram_nativeFftSize(
    JNIEnv* /* env */, jclass /* clazz */) {
  return static_cast<jint>(bitchord::smart::kVocalSpectrogramFft);
}

}  // extern "C"
