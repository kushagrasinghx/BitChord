#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <node_api.h>
#include <poll.h>
#include <signal.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {

// Minimal opaque ALSA C ABI declarations loaded dynamically from libasound.so.2.
using snd_pcm_t = struct _snd_pcm;
using snd_pcm_hw_params_t = struct _snd_pcm_hw_params;
using snd_ctl_t = struct _snd_ctl;
using snd_ctl_card_info_t = struct _snd_ctl_card_info;
using snd_pcm_info_t = struct _snd_pcm_info;
using snd_pcm_uframes_t = unsigned long;
using snd_pcm_sframes_t = long;

constexpr int kSndPcmStreamPlayback = 0;
constexpr int kSndPcmAccessRwInterleaved = 3;
constexpr int kSndPcmFormatS16Le = 2;
constexpr int kSndPcmFormatS32Le = 10;
constexpr int kSndPcmFormatS24_3Le = 32;

struct AlsaApi {
  void* handle = nullptr;
  bool loaded = false;

  int (*snd_card_next)(int* card) = nullptr;
  int (*snd_ctl_open)(snd_ctl_t** ctlp, const char* name, int mode) = nullptr;
  int (*snd_ctl_close)(snd_ctl_t* ctl) = nullptr;
  int (*snd_ctl_card_info_malloc)(snd_ctl_card_info_t** ptr) = nullptr;
  void (*snd_ctl_card_info_free)(snd_ctl_card_info_t* obj) = nullptr;
  int (*snd_ctl_card_info)(snd_ctl_t* ctl, snd_ctl_card_info_t* info) = nullptr;
  const char* (*snd_ctl_card_info_get_name)(const snd_ctl_card_info_t* obj) = nullptr;
  const char* (*snd_ctl_card_info_get_longname)(const snd_ctl_card_info_t* obj) = nullptr;
  const char* (*snd_ctl_card_info_get_driver)(const snd_ctl_card_info_t* obj) = nullptr;
  int (*snd_ctl_pcm_next_device)(snd_ctl_t* ctl, int* device) = nullptr;
  int (*snd_ctl_pcm_info)(snd_ctl_t* ctl, snd_pcm_info_t* info) = nullptr;

  int (*snd_pcm_info_malloc)(snd_pcm_info_t** ptr) = nullptr;
  void (*snd_pcm_info_free)(snd_pcm_info_t* obj) = nullptr;
  void (*snd_pcm_info_set_device)(snd_pcm_info_t* obj, unsigned int val) = nullptr;
  void (*snd_pcm_info_set_subdevice)(snd_pcm_info_t* obj, unsigned int val) = nullptr;
  void (*snd_pcm_info_set_stream)(snd_pcm_info_t* obj, int val) = nullptr;
  const char* (*snd_pcm_info_get_name)(const snd_pcm_info_t* obj) = nullptr;

  int (*snd_pcm_open)(snd_pcm_t** pcmp, const char* name, int stream, int mode) = nullptr;
  int (*snd_pcm_close)(snd_pcm_t* pcm) = nullptr;
  int (*snd_pcm_prepare)(snd_pcm_t* pcm) = nullptr;
  int (*snd_pcm_drop)(snd_pcm_t* pcm) = nullptr;
  int (*snd_pcm_pause)(snd_pcm_t* pcm, int enable) = nullptr;
  snd_pcm_sframes_t (*snd_pcm_writei)(snd_pcm_t* pcm, const void* buffer, snd_pcm_uframes_t size) = nullptr;
  int (*snd_pcm_recover)(snd_pcm_t* pcm, int err, int silent) = nullptr;
  int (*snd_pcm_delay)(snd_pcm_t* pcm, snd_pcm_sframes_t* delayp) = nullptr;

  int (*snd_pcm_hw_params_malloc)(snd_pcm_hw_params_t** ptr) = nullptr;
  void (*snd_pcm_hw_params_free)(snd_pcm_hw_params_t* obj) = nullptr;
  int (*snd_pcm_hw_params_any)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params) = nullptr;
  int (*snd_pcm_hw_params_set_access)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, int access) = nullptr;
  int (*snd_pcm_hw_params_set_format)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, int format) = nullptr;
  int (*snd_pcm_hw_params_test_format)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, int format) = nullptr;
  int (*snd_pcm_hw_params_set_channels)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, unsigned int val) = nullptr;
  int (*snd_pcm_hw_params_set_rate_near)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, unsigned int* val, int* dir) = nullptr;
  int (*snd_pcm_hw_params_set_buffer_size_near)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, snd_pcm_uframes_t* val) = nullptr;
  int (*snd_pcm_hw_params_set_period_size_near)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params, snd_pcm_uframes_t* val, int* dir) = nullptr;
  int (*snd_pcm_hw_params_get_rate_max)(const snd_pcm_hw_params_t* params, unsigned int* val, int* dir) = nullptr;
  int (*snd_pcm_hw_params)(snd_pcm_t* pcm, snd_pcm_hw_params_t* params) = nullptr;
  const char* (*snd_strerror)(int errnum) = nullptr;

  bool ensureLoaded() {
    if (loaded) return true;
    static std::mutex loadMu;
    std::lock_guard<std::mutex> lk(loadMu);
    if (loaded) return true;
    handle = dlopen("libasound.so.2", RTLD_LAZY);
    if (!handle) handle = dlopen("libasound.so", RTLD_LAZY);
    if (!handle) return false;

    auto sym = [&](auto& fn, const char* name) -> bool {
      fn = reinterpret_cast<std::remove_reference_t<decltype(fn)>>(dlsym(handle, name));
      return fn != nullptr;
    };

    bool ok = sym(snd_card_next, "snd_card_next") &&
              sym(snd_ctl_open, "snd_ctl_open") &&
              sym(snd_ctl_close, "snd_ctl_close") &&
              sym(snd_ctl_card_info_malloc, "snd_ctl_card_info_malloc") &&
              sym(snd_ctl_card_info_free, "snd_ctl_card_info_free") &&
              sym(snd_ctl_card_info, "snd_ctl_card_info") &&
              sym(snd_ctl_card_info_get_name, "snd_ctl_card_info_get_name") &&
              sym(snd_ctl_card_info_get_longname, "snd_ctl_card_info_get_longname") &&
              sym(snd_ctl_card_info_get_driver, "snd_ctl_card_info_get_driver") &&
              sym(snd_ctl_pcm_next_device, "snd_ctl_pcm_next_device") &&
              sym(snd_ctl_pcm_info, "snd_ctl_pcm_info") &&
              sym(snd_pcm_info_malloc, "snd_pcm_info_malloc") &&
              sym(snd_pcm_info_free, "snd_pcm_info_free") &&
              sym(snd_pcm_info_set_device, "snd_pcm_info_set_device") &&
              sym(snd_pcm_info_set_subdevice, "snd_pcm_info_set_subdevice") &&
              sym(snd_pcm_info_set_stream, "snd_pcm_info_set_stream") &&
              sym(snd_pcm_info_get_name, "snd_pcm_info_get_name") &&
              sym(snd_pcm_open, "snd_pcm_open") &&
              sym(snd_pcm_close, "snd_pcm_close") &&
              sym(snd_pcm_prepare, "snd_pcm_prepare") &&
              sym(snd_pcm_drop, "snd_pcm_drop") &&
              sym(snd_pcm_pause, "snd_pcm_pause") &&
              sym(snd_pcm_writei, "snd_pcm_writei") &&
              sym(snd_pcm_recover, "snd_pcm_recover") &&
              sym(snd_pcm_delay, "snd_pcm_delay") &&
              sym(snd_pcm_hw_params_malloc, "snd_pcm_hw_params_malloc") &&
              sym(snd_pcm_hw_params_free, "snd_pcm_hw_params_free") &&
              sym(snd_pcm_hw_params_any, "snd_pcm_hw_params_any") &&
              sym(snd_pcm_hw_params_set_access, "snd_pcm_hw_params_set_access") &&
              sym(snd_pcm_hw_params_set_format, "snd_pcm_hw_params_set_format") &&
              sym(snd_pcm_hw_params_test_format, "snd_pcm_hw_params_test_format") &&
              sym(snd_pcm_hw_params_set_channels, "snd_pcm_hw_params_set_channels") &&
              sym(snd_pcm_hw_params_set_rate_near, "snd_pcm_hw_params_set_rate_near") &&
              sym(snd_pcm_hw_params_set_buffer_size_near, "snd_pcm_hw_params_set_buffer_size_near") &&
              sym(snd_pcm_hw_params_set_period_size_near, "snd_pcm_hw_params_set_period_size_near") &&
              sym(snd_pcm_hw_params_get_rate_max, "snd_pcm_hw_params_get_rate_max") &&
              sym(snd_pcm_hw_params, "snd_pcm_hw_params") &&
              sym(snd_strerror, "snd_strerror");
    loaded = ok;
    return ok;
  }
};

AlsaApi g_alsa;

struct ExclusiveDeviceInfo {
  std::string id;
  std::string name;
  std::string kind;
  std::string enumerator;
  bool isDefault = false;
  bool isExternal = false;
  uint32_t defaultSampleRateHz = 48000;
  uint32_t defaultChannels = 2;
  uint32_t defaultBitDepth = 24;
};

struct ExclusiveStateSnapshot {
  bool active = false;
  bool paused = false;
  bool ended = false;
  bool deviceLost = false;
  std::string deviceId;
  std::string deviceName;
  double currentTimeSec = 0.0;
  double durationSec = 0.0;
  uint32_t sourceSampleRateHz = 0;
  uint32_t sourceBitDepth = 0;
  uint32_t sourceChannels = 0;
  uint32_t outputSampleRateHz = 0;
  uint32_t outputBitDepth = 0;
  uint32_t outputContainerBits = 0;
  uint32_t bufferFrames = 0;
  double latencyMs = 0.0;
  std::string error;
};

class PcmRingBuffer {
 public:
  explicit PcmRingBuffer(size_t capacityBytes) : buf_(capacityBytes) {}

  void clear() {
    std::lock_guard<std::mutex> lk(mu_);
    head_ = 0;
    tail_ = 0;
    size_ = 0;
    eof_ = false;
    spaceCv_.notify_all();
  }

  void wakeAll() { spaceCv_.notify_all(); }

  void markEof(bool eof) {
    std::lock_guard<std::mutex> lk(mu_);
    eof_ = eof;
  }

  bool isDrainedAndEof() const {
    std::lock_guard<std::mutex> lk(mu_);
    return eof_ && size_ == 0;
  }

  size_t availableRead() const {
    std::lock_guard<std::mutex> lk(mu_);
    return size_;
  }

  void write(const uint8_t* data, size_t len, const std::atomic<bool>& stopFlag, const std::atomic<bool>& seekFlag) {
    size_t offset = 0;
    while (offset < len && !stopFlag.load(std::memory_order_relaxed) && !seekFlag.load(std::memory_order_acquire)) {
      std::unique_lock<std::mutex> lk(mu_);
      if (size_ == buf_.size()) {
        spaceCv_.wait_for(lk, std::chrono::milliseconds(15));
        continue;
      }
      const size_t freeBytes = buf_.size() - size_;
      const size_t chunk = std::min(len - offset, freeBytes);
      const size_t first = std::min(chunk, buf_.size() - tail_);
      std::memcpy(buf_.data() + tail_, data + offset, first);
      if (chunk > first) {
        std::memcpy(buf_.data(), data + offset + first, chunk - first);
      }
      tail_ = (tail_ + chunk) % buf_.size();
      size_ += chunk;
      offset += chunk;
    }
  }

  size_t read(uint8_t* out, size_t len) {
    std::lock_guard<std::mutex> lk(mu_);
    const size_t avail = std::min(len, size_);
    if (avail == 0) return 0;
    const size_t first = std::min(avail, buf_.size() - head_);
    std::memcpy(out, buf_.data() + head_, first);
    if (avail > first) {
      std::memcpy(out + first, buf_.data(), avail - first);
    }
    head_ = (head_ + avail) % buf_.size();
    size_ -= avail;
    spaceCv_.notify_all();
    return avail;
  }

 private:
  mutable std::mutex mu_;
  std::condition_variable spaceCv_;
  std::vector<uint8_t> buf_;
  size_t head_ = 0;
  size_t tail_ = 0;
  size_t size_ = 0;
  bool eof_ = false;
};

static bool ContainsIgnoreCase(const std::string& haystack, const char* needle) {
  if (!needle || !*needle) return false;
  std::string h = haystack;
  std::string n = needle;
  for (char& c : h) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
  for (char& c : n) c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
  return h.find(n) != std::string::npos;
}

static bool FileExists(const std::string& p) {
  struct stat st{};
  return stat(p.c_str(), &st) == 0;
}

static std::vector<ExclusiveDeviceInfo> EnumerateOutputDevices() {
  std::vector<ExclusiveDeviceInfo> result;
  if (!g_alsa.ensureLoaded()) return result;

  int card = -1;
  bool firstAssignedDefault = false;
  while (g_alsa.snd_card_next(&card) >= 0 && card >= 0) {
    char ctlName[32];
    std::snprintf(ctlName, sizeof(ctlName), "hw:%d", card);
    snd_ctl_t* ctl = nullptr;
    if (g_alsa.snd_ctl_open(&ctl, ctlName, 0) < 0 || !ctl) continue;

    snd_ctl_card_info_t* cardInfo = nullptr;
    g_alsa.snd_ctl_card_info_malloc(&cardInfo);
    if (g_alsa.snd_ctl_card_info(ctl, cardInfo) < 0) {
      g_alsa.snd_ctl_card_info_free(cardInfo);
      g_alsa.snd_ctl_close(ctl);
      continue;
    }

    std::string cardName = g_alsa.snd_ctl_card_info_get_name(cardInfo) ?: ctlName;
    std::string longName = g_alsa.snd_ctl_card_info_get_longname(cardInfo) ?: cardName;
    std::string driver = g_alsa.snd_ctl_card_info_get_driver(cardInfo) ?: "";

    bool isUsb = FileExists("/proc/asound/card" + std::to_string(card) + "/usbid") ||
                 ContainsIgnoreCase(driver, "usb") ||
                 ContainsIgnoreCase(longName, "usb");

    int dev = -1;
    while (g_alsa.snd_ctl_pcm_next_device(ctl, &dev) >= 0 && dev >= 0) {
      snd_pcm_info_t* pcmInfo = nullptr;
      g_alsa.snd_pcm_info_malloc(&pcmInfo);
      g_alsa.snd_pcm_info_set_device(pcmInfo, static_cast<unsigned int>(dev));
      g_alsa.snd_pcm_info_set_subdevice(pcmInfo, 0);
      g_alsa.snd_pcm_info_set_stream(pcmInfo, kSndPcmStreamPlayback);
      if (g_alsa.snd_ctl_pcm_info(ctl, pcmInfo) >= 0) {
        std::string devName = g_alsa.snd_pcm_info_get_name(pcmInfo) ?: "";
        std::string hwId = "hw:" + std::to_string(card) + "," + std::to_string(dev);

        bool isHdmi = ContainsIgnoreCase(devName, "hdmi") || ContainsIgnoreCase(devName, "displayport");
        bool isHeadphones = ContainsIgnoreCase(devName, "headphone");
        bool isExternal = isUsb || isHdmi || isHeadphones;

        ExclusiveDeviceInfo info;
        info.id = hwId;
        info.name = devName.empty() ? cardName : (cardName + " (" + devName + ")");
        info.enumerator = isUsb ? "USB" : (isHdmi ? "HDMI" : (driver.empty() ? "ALSA" : driver));
        info.kind = isUsb ? "dac" : (isHdmi ? "hdmi" : (isHeadphones ? "headphones" : "speakers"));
        info.isExternal = isExternal;
        info.isDefault = !firstAssignedDefault;
        firstAssignedDefault = true;
        result.push_back(std::move(info));
      }
      g_alsa.snd_pcm_info_free(pcmInfo);
    }

    g_alsa.snd_ctl_card_info_free(cardInfo);
    g_alsa.snd_ctl_close(ctl);
  }
  return result;
}

struct TrackAudioInfo {
  uint32_t sampleRateHz = 44100;
  uint32_t channels = 2;
  uint32_t bitDepth = 16;
  double durationSec = 0.0;
};

static bool ProbeWithFlacHeader(const std::string& path, TrackAudioInfo& out) {
  std::ifstream f(path, std::ios::binary);
  if (!f.good()) return false;
  uint8_t hdr[42]{};
  f.read(reinterpret_cast<char*>(hdr), sizeof(hdr));
  if (f.gcount() < 42) return false;
  if (hdr[0] != 'f' || hdr[1] != 'L' || hdr[2] != 'a' || hdr[3] != 'C') return false;
  if ((hdr[4] & 0x7F) != 0) return false;  // First metadata block must be STREAMINFO (type 0).
  const uint8_t* si = hdr + 8;
  uint32_t sr = (static_cast<uint32_t>(si[10]) << 12) | (static_cast<uint32_t>(si[11]) << 4) | (si[12] >> 4);
  uint32_t ch = ((si[12] >> 1) & 0x07) + 1;
  uint32_t bps = (((si[12] & 0x01) << 4) | (si[13] >> 4)) + 1;
  uint64_t totalSamples =
      (static_cast<uint64_t>(si[13] & 0x0F) << 32) |
      (static_cast<uint64_t>(si[14]) << 24) |
      (static_cast<uint64_t>(si[15]) << 16) |
      (static_cast<uint64_t>(si[16]) << 8) |
      static_cast<uint64_t>(si[17]);
  if (sr == 0 || ch == 0) return false;
  out.sampleRateHz = sr;
  out.channels = ch;
  out.bitDepth = bps;
  if (totalSamples > 0) out.durationSec = static_cast<double>(totalSamples) / static_cast<double>(sr);
  return true;
}

static bool ProbeWithFfprobe(const std::string& path, TrackAudioInfo& out) {
  int pipeFd[2];
  if (pipe(pipeFd) != 0) return false;
  pid_t pid = fork();
  if (pid < 0) {
    close(pipeFd[0]);
    close(pipeFd[1]);
    return false;
  }
  if (pid == 0) {
    dup2(pipeFd[1], STDOUT_FILENO);
    int devNull = open("/dev/null", O_WRONLY);
    if (devNull >= 0) {
      dup2(devNull, STDERR_FILENO);
      close(devNull);
    }
    close(pipeFd[0]);
    close(pipeFd[1]);
    const char* argv[] = {
        "ffprobe", "-v", "quiet", "-select_streams", "a:0",
        "-show_entries", "stream=sample_rate,channels,bits_per_raw_sample,bits_per_sample",
        "-show_entries", "format=duration",
        "-of", "default=nw=1:nk=0", path.c_str(), nullptr};
    execvp("ffprobe", const_cast<char* const*>(argv));
    _exit(127);
  }
  close(pipeFd[1]);
  std::string output;
  char buf[1024];
  ssize_t n = 0;
  while ((n = read(pipeFd[0], buf, sizeof(buf))) > 0) output.append(buf, static_cast<size_t>(n));
  close(pipeFd[0]);
  int status = 0;
  waitpid(pid, &status, 0);
  if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) return false;

  uint32_t rawBits = 0;
  uint32_t sampleBits = 0;
  std::istringstream iss(output);
  std::string line;
  while (std::getline(iss, line)) {
    auto eq = line.find('=');
    if (eq == std::string::npos) continue;
    std::string k = line.substr(0, eq);
    std::string v = line.substr(eq + 1);
    if (!v.empty() && v.back() == '\r') v.pop_back();
    if (v == "N/A" || v.empty()) continue;
    if (k == "sample_rate") out.sampleRateHz = static_cast<uint32_t>(std::strtoul(v.c_str(), nullptr, 10));
    else if (k == "channels") out.channels = static_cast<uint32_t>(std::strtoul(v.c_str(), nullptr, 10));
    else if (k == "bits_per_raw_sample") rawBits = static_cast<uint32_t>(std::strtoul(v.c_str(), nullptr, 10));
    else if (k == "bits_per_sample") sampleBits = static_cast<uint32_t>(std::strtoul(v.c_str(), nullptr, 10));
    else if (k == "duration") out.durationSec = std::strtod(v.c_str(), nullptr);
  }
  uint32_t bits = rawBits > 0 ? rawBits : sampleBits;
  out.bitDepth = bits > 0 ? bits : 16;
  return out.sampleRateHz > 0 && out.channels > 0;
}

class AlsaExclusiveSession {
 public:
  AlsaExclusiveSession() : ring_(4 * 1024 * 1024) {}
  ~AlsaExclusiveSession() { stop(); }

  bool start(const std::string& path,
             std::vector<uint8_t> memBytes,
             const std::string& requestedDeviceId,
             double startSec,
             bool startPaused,
             std::string& outError) {
    stop();
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMu_);

    if (!g_alsa.ensureLoaded()) {
      outError = "ALSA shared library (libasound.so.2) not found on this Linux system";
      return false;
    }

    stopRequested_.store(false, std::memory_order_release);
    paused_.store(startPaused, std::memory_order_release);
    ended_.store(false, std::memory_order_release);
    deviceLost_.store(false, std::memory_order_release);
    framesRendered_.store(0, std::memory_order_release);
    seekPending_.store(false, std::memory_order_release);
    seekTargetSec_ = std::max(0.0, startSec);
    ring_.clear();

    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_ = ExclusiveStateSnapshot{};
      meta_.paused = startPaused;
    }

    if (!prepareMediaSource(path, std::move(memBytes), outError) ||
        !openAlsaHardware(requestedDeviceId, outError)) {
      cleanupResources();
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.error = outError;
      meta_.active = false;
      return false;
    }

    if (seekTargetSec_ > 0.02) {
      framesRendered_.store(static_cast<uint64_t>(std::llround(seekTargetSec_ * static_cast<double>(sampleRateHz_))),
                            std::memory_order_relaxed);
    }

    active_.store(true, std::memory_order_release);
    decoderThread_ = std::thread(&AlsaExclusiveSession::decoderLoop, this, seekTargetSec_);
    renderThread_ = std::thread(&AlsaExclusiveSession::renderLoop, this);
    return true;
  }

  void pause() { paused_.store(true, std::memory_order_release); }
  void resume() { paused_.store(false, std::memory_order_release); }

  void seek(double sec) {
    if (!active_.load(std::memory_order_acquire)) return;
    double clamped = std::max(0.0, sec);
    {
      std::lock_guard<std::mutex> lk(seekMu_);
      seekTargetSec_ = clamped;
      seekPending_.store(true, std::memory_order_release);
    }
    ring_.clear();
    ring_.wakeAll();
    killFfmpeg();
    ended_.store(false, std::memory_order_release);
  }

  void stop() {
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMu_);
    stopRequested_.store(true, std::memory_order_release);
    ring_.wakeAll();
    killFfmpeg();
    if (decoderThread_.joinable()) decoderThread_.join();
    if (renderThread_.joinable()) renderThread_.join();
    cleanupResources();
    active_.store(false, std::memory_order_release);
    std::lock_guard<std::mutex> lk(metaMu_);
    meta_.active = false;
  }

  ExclusiveStateSnapshot state() const {
    std::lock_guard<std::mutex> lk(metaMu_);
    ExclusiveStateSnapshot s = meta_;
    s.active = active_.load(std::memory_order_acquire) && !ended_.load(std::memory_order_relaxed) && !deviceLost_.load(std::memory_order_relaxed);
    s.paused = paused_.load(std::memory_order_relaxed);
    s.ended = ended_.load(std::memory_order_relaxed);
    s.deviceLost = deviceLost_.load(std::memory_order_relaxed);
    if (s.outputSampleRateHz > 0) {
      const uint64_t rendered = framesRendered_.load(std::memory_order_relaxed);
      const uint64_t hwDelay = (!s.paused && g_alsa.snd_pcm_delay) ? hwDelayFrames_.load(std::memory_order_relaxed) : 0;
      const uint64_t audible = rendered > hwDelay ? (rendered - hwDelay) : 0;
      double sec = static_cast<double>(audible) / static_cast<double>(s.outputSampleRateHz);
      if (s.durationSec > 0.0) sec = std::min(sec, s.durationSec);
      s.currentTimeSec = sec;
    }
    return s;
  }

 private:
  bool prepareMediaSource(const std::string& path, std::vector<uint8_t> memBytes, std::string& outError) {
    if (!memBytes.empty()) {
      char tmpl[] = "/tmp/bitchord-alsa-XXXXXX";
      int fd = mkstemp(tmpl);
      if (fd < 0) {
        outError = "Failed creating temporary buffer for ALSA decoder";
        return false;
      }
      size_t written = 0;
      while (written < memBytes.size()) {
        ssize_t n = write(fd, memBytes.data() + written, memBytes.size() - written);
        if (n <= 0) {
          close(fd);
          unlink(tmpl);
          outError = "Failed writing audio buffer for ALSA decoder";
          return false;
        }
        written += static_cast<size_t>(n);
      }
      close(fd);
      tempFilePath_ = tmpl;
      mediaPath_ = tmpl;
    } else if (!path.empty()) {
      mediaPath_ = path;
    } else {
      outError = "No audio file or buffer provided";
      return false;
    }

    TrackAudioInfo info;
    if (!ProbeWithFlacHeader(mediaPath_, info) && !ProbeWithFfprobe(mediaPath_, info)) {
      // Fall back to safe 48kHz stereo if ffprobe isn't available; ffmpeg will still resample cleanly if needed.
      info = TrackAudioInfo{48000, 2, 16, 0.0};
    }
    trackInfo_ = info;
    return true;
  }

  bool openAlsaHardware(const std::string& requestedDeviceId, std::string& outError) {
    auto devices = EnumerateOutputDevices();
    if (devices.empty()) {
      outError = "No ALSA hardware playback devices found";
      return false;
    }
    const ExclusiveDeviceInfo* chosen = nullptr;
    if (!requestedDeviceId.empty()) {
      for (const auto& d : devices) {
        if (d.id == requestedDeviceId) {
          chosen = &d;
          break;
        }
      }
      if (!chosen) {
        outError = "Selected external ALSA device is disconnected";
        return false;
      }
    } else {
      chosen = &devices[0];
    }

    int err = g_alsa.snd_pcm_open(&pcm_, chosen->id.c_str(), kSndPcmStreamPlayback, 0);
    if (err < 0 || !pcm_) {
      std::string alsaMsg = g_alsa.snd_strerror ? g_alsa.snd_strerror(err) : "open failed";
      outError = (err == -EBUSY)
          ? "ALSA hardware device " + chosen->id + " is busy (held by PipeWire/PulseAudio)"
          : "Failed opening ALSA hardware device " + chosen->id + ": " + alsaMsg;
      return false;
    }

    snd_pcm_hw_params_t* hw = nullptr;
    g_alsa.snd_pcm_hw_params_malloc(&hw);
    g_alsa.snd_pcm_hw_params_any(pcm_, hw);
    g_alsa.snd_pcm_hw_params_set_access(pcm_, hw, kSndPcmAccessRwInterleaved);

    // Select bit-exact hardware integer format matching source bit depth.
    int chosenFmt = -1;
    uint32_t validBits = trackInfo_.bitDepth <= 16 ? 16 : 24;
    uint32_t containerBits = 32;
    const int candidatesHiRes[] = {kSndPcmFormatS32Le, kSndPcmFormatS24_3Le, kSndPcmFormatS16Le};
    const int candidatesStd[] = {kSndPcmFormatS16Le, kSndPcmFormatS32Le, kSndPcmFormatS24_3Le};
    const int* order = trackInfo_.bitDepth <= 16 ? candidatesStd : candidatesHiRes;

    for (int i = 0; i < 3; ++i) {
      if (g_alsa.snd_pcm_hw_params_test_format(pcm_, hw, order[i]) >= 0 &&
          g_alsa.snd_pcm_hw_params_set_format(pcm_, hw, order[i]) >= 0) {
        chosenFmt = order[i];
        break;
      }
    }
    if (chosenFmt < 0) {
      g_alsa.snd_pcm_hw_params_free(hw);
      outError = "No supported integer PCM format found on ALSA hardware device";
      return false;
    }

    if (chosenFmt == kSndPcmFormatS16Le) {
      ffmpegFormat_ = "s16le";
      containerBits = 16;
      validBits = std::min<uint32_t>(validBits, 16);
    } else if (chosenFmt == kSndPcmFormatS24_3Le) {
      ffmpegFormat_ = "s24le";
      containerBits = 24;
    } else {
      ffmpegFormat_ = "s32le";
      containerBits = 32;
    }

    unsigned int ch = std::max<unsigned int>(1, trackInfo_.channels);
    if (g_alsa.snd_pcm_hw_params_set_channels(pcm_, hw, ch) < 0) {
      ch = 2;
      g_alsa.snd_pcm_hw_params_set_channels(pcm_, hw, ch);
    }

    unsigned int rate = std::max<unsigned int>(8000, trackInfo_.sampleRateHz);
    int dir = 0;
    g_alsa.snd_pcm_hw_params_set_rate_near(pcm_, hw, &rate, &dir);

    snd_pcm_uframes_t periodFrames = static_cast<snd_pcm_uframes_t>(rate / 100);  // ~10ms period
    snd_pcm_uframes_t bufFrames = periodFrames * 4;                               // ~40ms hardware buffer
    g_alsa.snd_pcm_hw_params_set_period_size_near(pcm_, hw, &periodFrames, &dir);
    g_alsa.snd_pcm_hw_params_set_buffer_size_near(pcm_, hw, &bufFrames);

    err = g_alsa.snd_pcm_hw_params(pcm_, hw);
    g_alsa.snd_pcm_hw_params_free(hw);
    if (err < 0) {
      std::string alsaMsg = g_alsa.snd_strerror ? g_alsa.snd_strerror(err) : "hw_params failed";
      outError = "Failed committing ALSA direct hardware parameters: " + alsaMsg;
      return false;
    }

    sampleRateHz_ = rate;
    channels_ = ch;
    containerBytes_ = containerBits / 8;
    periodFrames_ = static_cast<uint32_t>(periodFrames > 0 ? periodFrames : 512);
    double latencyMs = (static_cast<double>(bufFrames > 0 ? bufFrames : periodFrames_ * 4) / static_cast<double>(rate)) * 1000.0;

    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.active = true;
      meta_.deviceId = chosen->id;
      meta_.deviceName = chosen->name;
      meta_.durationSec = trackInfo_.durationSec;
      meta_.sourceSampleRateHz = trackInfo_.sampleRateHz;
      meta_.sourceBitDepth = trackInfo_.bitDepth;
      meta_.sourceChannels = trackInfo_.channels;
      meta_.outputSampleRateHz = sampleRateHz_;
      meta_.outputBitDepth = validBits;
      meta_.outputContainerBits = containerBits;
      meta_.bufferFrames = periodFrames_;
      meta_.latencyMs = latencyMs;
    }
    return true;
  }

  void killFfmpeg() {
    std::lock_guard<std::mutex> lk(procMu_);
    if (ffmpegPid_ > 0) {
      kill(ffmpegPid_, SIGKILL);
    }
    if (ffmpegPipeFd_ >= 0) {
      close(ffmpegPipeFd_);
      ffmpegPipeFd_ = -1;
    }
  }

  void decoderLoop(double initialStartSec) {
    double seekSec = initialStartSec;
    std::vector<uint8_t> buf(32768);

    while (!stopRequested_.load(std::memory_order_acquire)) {
      if (seekPending_.load(std::memory_order_acquire)) {
        std::lock_guard<std::mutex> lk(seekMu_);
        seekSec = seekTargetSec_;
        seekPending_.store(false, std::memory_order_release);
        ring_.clear();
        framesRendered_.store(static_cast<uint64_t>(std::llround(seekSec * static_cast<double>(sampleRateHz_))),
                              std::memory_order_relaxed);
      }

      if (ring_.isDrainedAndEof()) {
        std::this_thread::sleep_for(std::chrono::milliseconds(15));
        continue;
      }

      int pipeFd[2];
      if (pipe(pipeFd) != 0) break;

      char ssArg[32];
      std::snprintf(ssArg, sizeof(ssArg), "%.3f", seekSec);
      std::string acArg = std::to_string(channels_);
      std::string arArg = std::to_string(sampleRateHz_);

      pid_t pid = fork();
      if (pid < 0) {
        close(pipeFd[0]);
        close(pipeFd[1]);
        ring_.markEof(true);
        break;
      }
      if (pid == 0) {
        dup2(pipeFd[1], STDOUT_FILENO);
        int devNull = open("/dev/null", O_WRONLY);
        if (devNull >= 0) {
          dup2(devNull, STDERR_FILENO);
          close(devNull);
        }
        close(pipeFd[0]);
        close(pipeFd[1]);
        const char* argv[] = {
            "ffmpeg", "-v", "error", "-ss", ssArg, "-i", mediaPath_.c_str(),
            "-vn", "-sn", "-dn", "-f", ffmpegFormat_.c_str(), "-ac", acArg.c_str(), "-ar", arArg.c_str(),
            "pipe:1", nullptr};
        execvp("ffmpeg", const_cast<char* const*>(argv));
        _exit(127);
      }

      close(pipeFd[1]);
      {
        std::lock_guard<std::mutex> lk(procMu_);
        ffmpegPid_ = pid;
        ffmpegPipeFd_ = pipeFd[0];
      }

      while (!stopRequested_.load(std::memory_order_acquire) && !seekPending_.load(std::memory_order_acquire)) {
        ssize_t n = read(pipeFd[0], buf.data(), buf.size());
        if (n > 0) {
          ring_.write(buf.data(), static_cast<size_t>(n), stopRequested_, seekPending_);
        } else if (n == 0) {
          break;
        } else if (errno != EINTR) {
          break;
        }
      }

      {
        std::lock_guard<std::mutex> lk(procMu_);
        if (ffmpegPipeFd_ == pipeFd[0]) {
          close(ffmpegPipeFd_);
          ffmpegPipeFd_ = -1;
        }
        if (ffmpegPid_ == pid) ffmpegPid_ = -1;
      }
      int status = 0;
      waitpid(pid, &status, 0);

      if (!seekPending_.load(std::memory_order_acquire) && !stopRequested_.load(std::memory_order_acquire)) {
        ring_.markEof(true);
      }
    }
  }

  void renderLoop() {
    const size_t frameBytes = static_cast<size_t>(channels_) * containerBytes_;
    const size_t minPrefill = std::min<size_t>(frameBytes * periodFrames_ * 4, frameBytes * sampleRateHz_ / 4);
    for (int i = 0; i < 100 && !stopRequested_.load(std::memory_order_relaxed); ++i) {
      if (ring_.availableRead() >= minPrefill || ring_.isDrainedAndEof()) break;
      std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }

    const size_t chunkFrames = periodFrames_;
    std::vector<uint8_t> pcm(chunkFrames * frameBytes);

    while (!stopRequested_.load(std::memory_order_acquire)) {
      if (paused_.load(std::memory_order_relaxed) || seekPending_.load(std::memory_order_relaxed)) {
        std::this_thread::sleep_for(std::chrono::milliseconds(15));
        continue;
      }

      size_t got = ring_.read(pcm.data(), pcm.size());
      size_t gotFrames = frameBytes > 0 ? (got / frameBytes) : 0;
      if (gotFrames == 0) {
        if (ring_.isDrainedAndEof()) {
          ended_.store(true, std::memory_order_relaxed);
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
        continue;
      }

      size_t writtenFrames = 0;
      while (writtenFrames < gotFrames && !stopRequested_.load(std::memory_order_acquire)) {
        snd_pcm_sframes_t res = g_alsa.snd_pcm_writei(
            pcm_, pcm.data() + writtenFrames * frameBytes, static_cast<snd_pcm_uframes_t>(gotFrames - writtenFrames));
        if (res > 0) {
          writtenFrames += static_cast<size_t>(res);
          framesRendered_.fetch_add(static_cast<uint64_t>(res), std::memory_order_relaxed);
          snd_pcm_sframes_t delay = 0;
          if (g_alsa.snd_pcm_delay && g_alsa.snd_pcm_delay(pcm_, &delay) == 0 && delay >= 0) {
            hwDelayFrames_.store(static_cast<uint64_t>(delay), std::memory_order_relaxed);
          }
        } else if (res == -ENODEV) {
          deviceLost_.store(true, std::memory_order_relaxed);
          std::lock_guard<std::mutex> lk(metaMu_);
          meta_.error = "External ALSA audio device was disconnected";
          return;
        } else {
          int rec = g_alsa.snd_pcm_recover(pcm_, static_cast<int>(res), 1);
          if (rec < 0) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
            break;
          }
        }
      }
    }
  }

  void cleanupResources() {
    killFfmpeg();
    if (pcm_) {
      g_alsa.snd_pcm_drop(pcm_);
      g_alsa.snd_pcm_close(pcm_);
      pcm_ = nullptr;
    }
    if (!tempFilePath_.empty()) {
      unlink(tempFilePath_.c_str());
      tempFilePath_.clear();
    }
    mediaPath_.clear();
  }

  mutable std::mutex metaMu_;
  std::mutex lifecycleMu_;
  std::mutex seekMu_;
  std::mutex procMu_;
  ExclusiveStateSnapshot meta_;
  PcmRingBuffer ring_;

  snd_pcm_t* pcm_ = nullptr;
  TrackAudioInfo trackInfo_;
  std::string mediaPath_;
  std::string tempFilePath_;
  std::string ffmpegFormat_ = "s32le";
  uint32_t sampleRateHz_ = 44100;
  uint32_t channels_ = 2;
  uint32_t containerBytes_ = 4;
  uint32_t periodFrames_ = 512;

  pid_t ffmpegPid_ = -1;
  int ffmpegPipeFd_ = -1;

  std::thread decoderThread_;
  std::thread renderThread_;
  std::atomic<bool> active_{false};
  std::atomic<bool> stopRequested_{false};
  std::atomic<bool> paused_{false};
  std::atomic<bool> ended_{false};
  std::atomic<bool> deviceLost_{false};
  std::atomic<uint64_t> framesRendered_{0};
  std::atomic<uint64_t> hwDelayFrames_{0};
  double seekTargetSec_ = 0.0;
  std::atomic<bool> seekPending_{false};
};

AlsaExclusiveSession g_session;

static napi_value MakeString(napi_env env, const std::string& s) {
  napi_value val = nullptr;
  napi_create_string_utf8(env, s.c_str(), s.size(), &val);
  return val;
}
static napi_value MakeBool(napi_env env, bool b) {
  napi_value val = nullptr;
  napi_get_boolean(env, b, &val);
  return val;
}
static napi_value MakeUint32(napi_env env, uint32_t u) {
  napi_value val = nullptr;
  napi_create_uint32(env, u, &val);
  return val;
}
static napi_value MakeDouble(napi_env env, double d) {
  napi_value val = nullptr;
  napi_create_double(env, d, &val);
  return val;
}

static napi_value SnapshotToJs(napi_env env, const ExclusiveStateSnapshot& s) {
  napi_value obj = nullptr;
  napi_create_object(env, &obj);
  napi_set_named_property(env, obj, "active", MakeBool(env, s.active));
  napi_set_named_property(env, obj, "paused", MakeBool(env, s.paused));
  napi_set_named_property(env, obj, "ended", MakeBool(env, s.ended));
  napi_set_named_property(env, obj, "deviceLost", MakeBool(env, s.deviceLost));
  napi_set_named_property(env, obj, "deviceId", MakeString(env, s.deviceId));
  napi_set_named_property(env, obj, "deviceName", MakeString(env, s.deviceName));
  napi_set_named_property(env, obj, "currentTimeSec", MakeDouble(env, s.currentTimeSec));
  napi_set_named_property(env, obj, "durationSec", MakeDouble(env, s.durationSec));
  napi_set_named_property(env, obj, "sourceSampleRateHz", MakeUint32(env, s.sourceSampleRateHz));
  napi_set_named_property(env, obj, "sourceBitDepth", MakeUint32(env, s.sourceBitDepth));
  napi_set_named_property(env, obj, "sourceChannels", MakeUint32(env, s.sourceChannels));
  napi_set_named_property(env, obj, "outputSampleRateHz", MakeUint32(env, s.outputSampleRateHz));
  napi_set_named_property(env, obj, "outputBitDepth", MakeUint32(env, s.outputBitDepth));
  napi_set_named_property(env, obj, "outputContainerBits", MakeUint32(env, s.outputContainerBits));
  napi_set_named_property(env, obj, "bufferFrames", MakeUint32(env, s.bufferFrames));
  napi_set_named_property(env, obj, "latencyMs", MakeDouble(env, s.latencyMs));
  napi_set_named_property(env, obj, "error", MakeString(env, s.error));
  return obj;
}

static std::string GetStringProp(napi_env env, napi_value obj, const char* key) {
  bool has = false;
  if (napi_has_named_property(env, obj, key, &has) != napi_ok || !has) return "";
  napi_value val = nullptr;
  if (napi_get_named_property(env, obj, key, &val) != napi_ok || !val) return "";
  napi_valuetype type = napi_undefined;
  if (napi_typeof(env, val, &type) != napi_ok || type != napi_string) return "";
  size_t len = 0;
  napi_get_value_string_utf8(env, val, nullptr, 0, &len);
  std::string out(len, '\0');
  napi_get_value_string_utf8(env, val, out.data(), len + 1, &len);
  return out;
}

static double GetDoubleProp(napi_env env, napi_value obj, const char* key, double def) {
  bool has = false;
  if (napi_has_named_property(env, obj, key, &has) != napi_ok || !has) return def;
  napi_value val = nullptr;
  if (napi_get_named_property(env, obj, key, &val) != napi_ok || !val) return def;
  double out = def;
  if (napi_get_value_double(env, val, &out) == napi_ok && std::isfinite(out)) return out;
  return def;
}

static bool GetBoolProp(napi_env env, napi_value obj, const char* key, bool def) {
  bool has = false;
  if (napi_has_named_property(env, obj, key, &has) != napi_ok || !has) return def;
  napi_value val = nullptr;
  if (napi_get_named_property(env, obj, key, &val) != napi_ok || !val) return def;
  bool out = def;
  if (napi_get_value_bool(env, val, &out) == napi_ok) return out;
  return def;
}

static std::vector<uint8_t> ExtractBytesProp(napi_env env, napi_value obj) {
  std::vector<uint8_t> memBytes;
  bool hasBytes = false;
  napi_value bytesVal = nullptr;
  if (napi_has_named_property(env, obj, "bytes", &hasBytes) == napi_ok && hasBytes &&
      napi_get_named_property(env, obj, "bytes", &bytesVal) == napi_ok && bytesVal) {
    bool isBuf = false;
    bool isTyped = false;
    napi_is_buffer(env, bytesVal, &isBuf);
    napi_is_typedarray(env, bytesVal, &isTyped);
    if (isBuf) {
      void* data = nullptr;
      size_t len = 0;
      if (napi_get_buffer_info(env, bytesVal, &data, &len) == napi_ok && data && len > 0) {
        const auto* p = static_cast<const uint8_t*>(data);
        memBytes.assign(p, p + len);
      }
    } else if (isTyped) {
      napi_typedarray_type ttype;
      size_t len = 0;
      void* data = nullptr;
      if (napi_get_typedarray_info(env, bytesVal, &ttype, &len, &data, nullptr, nullptr) == napi_ok &&
          ttype == napi_uint8_array && data && len > 0) {
        const auto* p = static_cast<const uint8_t*>(data);
        memBytes.assign(p, p + len);
      }
    }
  }
  return memBytes;
}

static napi_value ListDevicesJs(napi_env env, napi_callback_info) {
  auto devs = EnumerateOutputDevices();
  napi_value arr = nullptr;
  napi_create_array_with_length(env, devs.size(), &arr);
  for (size_t i = 0; i < devs.size(); ++i) {
    const auto& d = devs[i];
    napi_value item = nullptr;
    napi_create_object(env, &item);
    napi_set_named_property(env, item, "id", MakeString(env, d.id));
    napi_set_named_property(env, item, "name", MakeString(env, d.name));
    napi_set_named_property(env, item, "kind", MakeString(env, d.kind));
    napi_set_named_property(env, item, "enumerator", MakeString(env, d.enumerator));
    napi_set_named_property(env, item, "isDefault", MakeBool(env, d.isDefault));
    napi_set_named_property(env, item, "isExternal", MakeBool(env, d.isExternal));
    napi_set_named_property(env, item, "defaultSampleRateHz", MakeUint32(env, d.defaultSampleRateHz));
    napi_set_named_property(env, item, "defaultChannels", MakeUint32(env, d.defaultChannels));
    napi_set_named_property(env, item, "defaultBitDepth", MakeUint32(env, d.defaultBitDepth));
    napi_set_element(env, arr, static_cast<uint32_t>(i), item);
  }
  return arr;
}

static napi_value StartJs(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value argv[1]{};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (argc < 1) return nullptr;
  std::string err;
  bool ok = g_session.start(
      GetStringProp(env, argv[0], "path"),
      ExtractBytesProp(env, argv[0]),
      GetStringProp(env, argv[0], "deviceId"),
      GetDoubleProp(env, argv[0], "startSec", 0.0),
      GetBoolProp(env, argv[0], "paused", false),
      err);
  napi_value res = nullptr;
  napi_create_object(env, &res);
  napi_set_named_property(env, res, "ok", MakeBool(env, ok));
  napi_set_named_property(env, res, "error", MakeString(env, err));
  napi_set_named_property(env, res, "state", SnapshotToJs(env, g_session.state()));
  return res;
}

struct StartAsyncWork {
  napi_async_work work = nullptr;
  napi_deferred deferred = nullptr;
  std::string path;
  std::vector<uint8_t> bytes;
  std::string deviceId;
  double startSec = 0.0;
  bool paused = false;
  bool ok = false;
  std::string error;
  ExclusiveStateSnapshot state;
};

static napi_value StartAsyncJs(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value argv[1]{};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (argc < 1) return nullptr;
  auto* w = new StartAsyncWork();
  w->path = GetStringProp(env, argv[0], "path");
  w->bytes = ExtractBytesProp(env, argv[0]);
  w->deviceId = GetStringProp(env, argv[0], "deviceId");
  w->startSec = GetDoubleProp(env, argv[0], "startSec", 0.0);
  w->paused = GetBoolProp(env, argv[0], "paused", false);
  napi_value promise = nullptr;
  napi_create_promise(env, &w->deferred, &promise);
  napi_value name = MakeString(env, "alsa_start");
  napi_create_async_work(
      env, nullptr, name,
      [](napi_env, void* data) {
        auto* work = static_cast<StartAsyncWork*>(data);
        work->ok = g_session.start(work->path, std::move(work->bytes), work->deviceId, work->startSec, work->paused, work->error);
        work->state = g_session.state();
      },
      [](napi_env e, napi_status, void* data) {
        auto* work = static_cast<StartAsyncWork*>(data);
        napi_value res = nullptr;
        napi_create_object(e, &res);
        napi_set_named_property(e, res, "ok", MakeBool(e, work->ok));
        napi_set_named_property(e, res, "error", MakeString(e, work->error));
        napi_set_named_property(e, res, "state", SnapshotToJs(e, work->state));
        napi_resolve_deferred(e, work->deferred, res);
        napi_delete_async_work(e, work->work);
        delete work;
      },
      w, &w->work);
  napi_queue_async_work(env, w->work);
  return promise;
}

struct StopAsyncWork {
  napi_async_work work = nullptr;
  napi_deferred deferred = nullptr;
};

static napi_value StopAsyncJs(napi_env env, napi_callback_info) {
  auto* w = new StopAsyncWork();
  napi_value promise = nullptr;
  napi_create_promise(env, &w->deferred, &promise);
  napi_value name = MakeString(env, "alsa_stop");
  napi_create_async_work(
      env, nullptr, name,
      [](napi_env, void*) { g_session.stop(); },
      [](napi_env e, napi_status, void* data) {
        auto* work = static_cast<StopAsyncWork*>(data);
        napi_value u = nullptr;
        napi_get_undefined(e, &u);
        napi_resolve_deferred(e, work->deferred, u);
        napi_delete_async_work(e, work->work);
        delete work;
      },
      w, &w->work);
  napi_queue_async_work(env, w->work);
  return promise;
}

static napi_value PauseJs(napi_env env, napi_callback_info) {
  g_session.pause();
  napi_value u = nullptr;
  napi_get_undefined(env, &u);
  return u;
}

static napi_value ResumeJs(napi_env env, napi_callback_info) {
  g_session.resume();
  napi_value u = nullptr;
  napi_get_undefined(env, &u);
  return u;
}

static napi_value SeekJs(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value argv[1]{};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  double sec = 0.0;
  if (argc >= 1) napi_get_value_double(env, argv[0], &sec);
  g_session.seek(sec);
  napi_value u = nullptr;
  napi_get_undefined(env, &u);
  return u;
}

static napi_value StopJs(napi_env env, napi_callback_info) {
  g_session.stop();
  napi_value u = nullptr;
  napi_get_undefined(env, &u);
  return u;
}

static napi_value GetStateJs(napi_env env, napi_callback_info) {
  return SnapshotToJs(env, g_session.state());
}

static napi_value Init(napi_env env, napi_value exports) {
  napi_property_descriptor props[] = {
    {"listDevices", nullptr, ListDevicesJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"start", nullptr, StartJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"startAsync", nullptr, StartAsyncJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"pause", nullptr, PauseJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"resume", nullptr, ResumeJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"seek", nullptr, SeekJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"stop", nullptr, StopJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"stopAsync", nullptr, StopAsyncJs, nullptr, nullptr, nullptr, napi_default, nullptr},
    {"getState", nullptr, GetStateJs, nullptr, nullptr, nullptr, napi_default, nullptr},
  };
  napi_define_properties(env, exports, sizeof(props) / sizeof(props[0]), props);
  return exports;
}

}  // namespace

NAPI_MODULE(alsa_exclusive, Init)
