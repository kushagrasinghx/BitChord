#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif

#include <initguid.h>
#include <windows.h>
#include <delayimp.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <avrt.h>
#include <functiondiscoverykeys_devpkey.h>
#include <propvarutil.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <mferror.h>
#include <shlwapi.h>
#include <ksmedia.h>
#include <node_api.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

// Redirect delay-loaded node.exe imports to whichever host EXE loaded this addon
// (electron.exe in Electron, node.exe in Node/Vitest).
static FARPROC WINAPI DelayLoadExeHook(unsigned int event, DelayLoadInfo* info) {
  if (event == dliNotePreLoadLibrary && info && info->szDll && _stricmp(info->szDll, "node.exe") == 0) {
    return reinterpret_cast<FARPROC>(GetModuleHandleW(nullptr));
  }
  return nullptr;
}
extern "C" const PfnDliHook __pfnDliNotifyHook2 = DelayLoadExeHook;

namespace {

template <typename T>
class ComPtr {
 public:
  ComPtr() = default;
  ~ComPtr() { reset(); }
  ComPtr(const ComPtr&) = delete;
  ComPtr& operator=(const ComPtr&) = delete;
  ComPtr(ComPtr&& other) noexcept : ptr_(other.ptr_) { other.ptr_ = nullptr; }
  ComPtr& operator=(ComPtr&& other) noexcept {
    if (this != &other) {
      reset();
      ptr_ = other.ptr_;
      other.ptr_ = nullptr;
    }
    return *this;
  }

  T** put() {
    reset();
    return &ptr_;
  }
  void reset(T* next = nullptr) {
    if (ptr_) ptr_->Release();
    ptr_ = next;
  }
  T* get() const { return ptr_; }
  T* operator->() const { return ptr_; }
  explicit operator bool() const { return ptr_ != nullptr; }

 private:
  T* ptr_ = nullptr;
};

struct ComScope {
  HRESULT hr;
  ComScope() : hr(CoInitializeEx(nullptr, COINIT_MULTITHREADED)) {}
  ~ComScope() {
    if (hr == S_OK || hr == S_FALSE) CoUninitialize();
  }
};

static std::string WideToUtf8(const wchar_t* wide) {
  if (!wide || !*wide) return {};
  int bytes = WideCharToMultiByte(CP_UTF8, 0, wide, -1, nullptr, 0, nullptr, nullptr);
  if (bytes <= 1) return {};
  std::string out(static_cast<size_t>(bytes - 1), '\0');
  WideCharToMultiByte(CP_UTF8, 0, wide, -1, out.data(), bytes, nullptr, nullptr);
  return out;
}

static std::wstring Utf8ToWide(const std::string& utf8) {
  if (utf8.empty()) return {};
  int chars = MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), nullptr, 0);
  if (chars <= 0) return {};
  std::wstring out(static_cast<size_t>(chars), L'\0');
  MultiByteToWideChar(CP_UTF8, 0, utf8.data(), static_cast<int>(utf8.size()), out.data(), chars);
  return out;
}

static std::string FormatHResult(HRESULT hr) {
  char buf[32];
  std::snprintf(buf, sizeof(buf), "0x%08lX", static_cast<unsigned long>(hr));
  return std::string(buf);
}

static std::string FriendlyError(HRESULT hr, const char* context) {
  if (hr == AUDCLNT_E_DEVICE_IN_USE) return "Audio device is busy in exclusive mode with another application";
  if (hr == AUDCLNT_E_UNSUPPORTED_FORMAT) return "Audio device rejected the track's native sample rate / bit depth in exclusive mode";
  if (hr == AUDCLNT_E_EXCLUSIVE_MODE_NOT_ALLOWED) return "Exclusive mode is disabled for this audio device in Windows Sound settings";
  if (hr == AUDCLNT_E_DEVICE_INVALIDATED) return "Audio device was disconnected";
  return std::string(context) + " (" + FormatHResult(hr) + ")";
}

struct OutputDeviceInfo {
  std::string id;
  std::string name;
  std::string kind;
  std::string enumerator;
  bool isDefault = false;
  bool isExternal = false;
  bool isBluetooth = false;
  uint32_t defaultSampleRateHz = 0;
  uint32_t defaultChannels = 0;
  uint32_t defaultBitDepth = 0;
};

static const char* FormFactorName(UINT32 formFactor) {
  switch (formFactor) {
    case RemoteNetworkDevice: return "network";
    case Speakers: return "speakers";
    case LineLevel: return "line";
    case Headphones: return "headphones";
    case Microphone: return "microphone";
    case Headset: return "headset";
    case Handset: return "handset";
    case UnknownDigitalPassthrough: return "digital";
    case SPDIF: return "spdif";
    case DigitalAudioDisplayDevice: return "hdmi";
    default: return "unknown";
  }
}

static bool ContainsCaseInsensitive(const std::string& haystack, const char* needle) {
  std::string lowerH = haystack;
  std::string lowerN = needle;
  std::transform(lowerH.begin(), lowerH.end(), lowerH.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
  std::transform(lowerN.begin(), lowerN.end(), lowerN.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
  return lowerH.find(lowerN) != std::string::npos;
}

static bool StartsWithCaseInsensitive(const std::string& haystack, const char* prefix) {
  const size_t n = std::strlen(prefix);
  if (haystack.size() < n) return false;
  for (size_t i = 0; i < n; ++i) {
    if (std::tolower(static_cast<unsigned char>(haystack[i])) != std::tolower(static_cast<unsigned char>(prefix[i]))) {
      return false;
    }
  }
  return true;
}

static bool IsBluetoothDevice(const std::string& name, const std::string& enumerator) {
  return StartsWithCaseInsensitive(enumerator, "BTH") ||
         ContainsCaseInsensitive(enumerator, "Bluetooth") ||
         ContainsCaseInsensitive(name, "Bluetooth") ||
         ContainsCaseInsensitive(name, "Hands-Free AG");
}

static bool ClassifyExternal(const std::string& name, const std::string& enumerator, UINT32 formFactor) {
  if (IsBluetoothDevice(name, enumerator)) return false;
  if (ContainsCaseInsensitive(enumerator, "USB")) return true;
  if (formFactor == SPDIF || formFactor == UnknownDigitalPassthrough || formFactor == DigitalAudioDisplayDevice || formFactor == LineLevel) return true;
  if (ContainsCaseInsensitive(name, "dac") ||
      ContainsCaseInsensitive(name, "usb") ||
      ContainsCaseInsensitive(name, "external") ||
      ContainsCaseInsensitive(name, "spdif") ||
      ContainsCaseInsensitive(name, "optical") ||
      ContainsCaseInsensitive(name, "coaxial") ||
      ContainsCaseInsensitive(name, "hdmi") ||
      ContainsCaseInsensitive(name, "displayport") ||
      ContainsCaseInsensitive(name, "topping") ||
      ContainsCaseInsensitive(name, "ifi") ||
      ContainsCaseInsensitive(name, "fiio") ||
      ContainsCaseInsensitive(name, "focusrite") ||
      ContainsCaseInsensitive(name, "schiit") ||
      ContainsCaseInsensitive(name, "smsl") ||
      ContainsCaseInsensitive(name, "moondrop")) {
    return true;
  }
  if (formFactor == Headphones && !ContainsCaseInsensitive(enumerator, "HDAUDIO")) return true;
  return false;
}

static std::vector<OutputDeviceInfo> EnumerateOutputDevices() {
  ComScope com;
  std::vector<OutputDeviceInfo> out;

  ComPtr<IMMDeviceEnumerator> enumerator;
  if (FAILED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(enumerator.put())))) {
    return out;
  }

  std::string defaultId;
  ComPtr<IMMDevice> defDev;
  if (SUCCEEDED(enumerator->GetDefaultAudioEndpoint(eRender, eConsole, defDev.put()))) {
    LPWSTR wid = nullptr;
    if (SUCCEEDED(defDev->GetId(&wid)) && wid) {
      defaultId = WideToUtf8(wid);
      CoTaskMemFree(wid);
    }
  }

  ComPtr<IMMDeviceCollection> collection;
  if (FAILED(enumerator->EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE, collection.put()))) {
    return out;
  }

  UINT count = 0;
  if (FAILED(collection->GetCount(&count))) return out;

  for (UINT i = 0; i < count; ++i) {
    ComPtr<IMMDevice> dev;
    if (FAILED(collection->Item(i, dev.put())) || !dev) continue;

    OutputDeviceInfo info;
    LPWSTR wid = nullptr;
    if (SUCCEEDED(dev->GetId(&wid)) && wid) {
      info.id = WideToUtf8(wid);
      CoTaskMemFree(wid);
    }
    if (info.id.empty()) continue;
    info.isDefault = (info.id == defaultId);

    UINT32 formFactor = UnknownFormFactor;
    ComPtr<IPropertyStore> props;
    if (SUCCEEDED(dev->OpenPropertyStore(STGM_READ, props.put())) && props) {
      PROPVARIANT var;
      PropVariantInit(&var);
      if (SUCCEEDED(props->GetValue(PKEY_Device_FriendlyName, &var)) && var.vt == VT_LPWSTR && var.pwszVal) {
        info.name = WideToUtf8(var.pwszVal);
      }
      PropVariantClear(&var);

      PropVariantInit(&var);
      if (SUCCEEDED(props->GetValue(PKEY_AudioEndpoint_FormFactor, &var)) && (var.vt == VT_UI4 || var.vt == VT_I4)) {
        formFactor = var.ulVal;
      }
      PropVariantClear(&var);

      PropVariantInit(&var);
      if (SUCCEEDED(props->GetValue(PKEY_Device_EnumeratorName, &var)) && var.vt == VT_LPWSTR && var.pwszVal) {
        info.enumerator = WideToUtf8(var.pwszVal);
      }
      PropVariantClear(&var);
    }

    if (info.name.empty()) info.name = info.id;
    info.kind = FormFactorName(formFactor);
    info.isBluetooth = IsBluetoothDevice(info.name, info.enumerator);
    info.isExternal = !info.isBluetooth && ClassifyExternal(info.name, info.enumerator, formFactor);

    ComPtr<IAudioClient> client;
    if (SUCCEEDED(dev->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(client.put()))) && client) {
      WAVEFORMATEX* mix = nullptr;
      if (SUCCEEDED(client->GetMixFormat(&mix)) && mix) {
        info.defaultSampleRateHz = mix->nSamplesPerSec;
        info.defaultChannels = mix->nChannels;
        if (mix->wFormatTag == WAVE_FORMAT_EXTENSIBLE && mix->cbSize >= 22) {
          auto* ext = reinterpret_cast<const WAVEFORMATEXTENSIBLE*>(mix);
          info.defaultBitDepth = ext->Samples.wValidBitsPerSample ? ext->Samples.wValidBitsPerSample : mix->wBitsPerSample;
        } else {
          info.defaultBitDepth = mix->wBitsPerSample;
        }
        CoTaskMemFree(mix);
      }
    }

    out.push_back(std::move(info));
  }

  return out;
}

static DWORD ChannelMaskFor(uint32_t channels) {
  switch (channels) {
    case 1: return SPEAKER_FRONT_CENTER;
    case 2: return KSAUDIO_SPEAKER_STEREO;
    case 4: return KSAUDIO_SPEAKER_QUAD;
    case 6: return KSAUDIO_SPEAKER_5POINT1_SURROUND;
    case 8: return KSAUDIO_SPEAKER_7POINT1_SURROUND;
    default: return (1u << std::min<uint32_t>(channels, 18)) - 1u;
  }
}

struct WireFormatCandidate {
  uint16_t containerBits;
  uint16_t validBits;
  bool extensible;
};

static std::vector<WireFormatCandidate> CandidateWireFormats(uint32_t pcmBits) {
  if (pcmBits <= 16) {
    return {
      {16, 16, true},
      {16, 16, false},
      {32, 16, true},
      {24, 16, true},
      {32, 24, true},
    };
  }
  if (pcmBits == 24) {
    return {
      {32, 24, true},
      {24, 24, true},
      {24, 24, false},
      {32, 32, true},
    };
  }
  return {
    {32, 32, true},
    {32, 24, true},
    {24, 24, true},
  };
}

static WAVEFORMATEXTENSIBLE MakePcmExtensible(uint32_t rate, uint32_t channels, uint16_t containerBits, uint16_t validBits) {
  WAVEFORMATEXTENSIBLE wfx{};
  wfx.Format.wFormatTag = WAVE_FORMAT_EXTENSIBLE;
  wfx.Format.nChannels = static_cast<WORD>(channels);
  wfx.Format.nSamplesPerSec = rate;
  wfx.Format.wBitsPerSample = containerBits;
  wfx.Format.nBlockAlign = static_cast<WORD>(channels * (containerBits / 8));
  wfx.Format.nAvgBytesPerSec = rate * wfx.Format.nBlockAlign;
  wfx.Format.cbSize = sizeof(WAVEFORMATEXTENSIBLE) - sizeof(WAVEFORMATEX);
  wfx.Samples.wValidBitsPerSample = validBits;
  wfx.dwChannelMask = ChannelMaskFor(channels);
  wfx.SubFormat = KSDATAFORMAT_SUBTYPE_PCM;
  return wfx;
}

// Converts decoded little-endian integer PCM samples (2, 3, or 4 bytes/sample) to wire integer format cleanly,
// zero-padding unused LSBs when placing 16-bit or 24-bit samples into a 32-bit DAC container.
static void ConvertPcmToWire(const uint8_t* src, uint8_t* dst, uint32_t sampleCount, uint32_t srcBytes, uint32_t dstBytes) {
  if (srcBytes == dstBytes) {
    std::memcpy(dst, src, static_cast<size_t>(sampleCount) * dstBytes);
    return;
  }
  for (uint32_t i = 0; i < sampleCount; ++i) {
    int32_t v = 0;
    const uint8_t* s = src + static_cast<size_t>(i) * srcBytes;
    if (srcBytes == 2) {
      int16_t raw = static_cast<int16_t>(static_cast<uint16_t>(s[0]) | (static_cast<uint16_t>(s[1]) << 8));
      v = static_cast<int32_t>(raw) << 16;
    } else if (srcBytes == 3) {
      uint32_t raw = static_cast<uint32_t>(s[0]) | (static_cast<uint32_t>(s[1]) << 8) | (static_cast<uint32_t>(s[2]) << 16);
      if (raw & 0x800000u) raw |= 0xFF000000u;
      v = static_cast<int32_t>(raw << 8);
    } else {
      v = static_cast<int32_t>(
          static_cast<uint32_t>(s[0]) |
          (static_cast<uint32_t>(s[1]) << 8) |
          (static_cast<uint32_t>(s[2]) << 16) |
          (static_cast<uint32_t>(s[3]) << 24));
    }

    uint8_t* d = dst + static_cast<size_t>(i) * dstBytes;
    if (dstBytes == 4) {
      uint32_t u = static_cast<uint32_t>(v);
      d[0] = static_cast<uint8_t>(u & 0xFF);
      d[1] = static_cast<uint8_t>((u >> 8) & 0xFF);
      d[2] = static_cast<uint8_t>((u >> 16) & 0xFF);
      d[3] = static_cast<uint8_t>((u >> 24) & 0xFF);
    } else if (dstBytes == 3) {
      uint32_t u = static_cast<uint32_t>(v) >> 8;
      d[0] = static_cast<uint8_t>(u & 0xFF);
      d[1] = static_cast<uint8_t>((u >> 8) & 0xFF);
      d[2] = static_cast<uint8_t>((u >> 16) & 0xFF);
    } else if (dstBytes == 2) {
      uint32_t u = static_cast<uint32_t>(v) >> 16;
      d[0] = static_cast<uint8_t>(u & 0xFF);
      d[1] = static_cast<uint8_t>((u >> 8) & 0xFF);
    }
  }
}

struct ExclusiveStateSnapshot {
  bool active = false;
  bool paused = false;
  bool ended = false;
  bool deviceLost = false;
  bool clockFlowing = false;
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
  void reset(size_t capacityBytes) {
    std::lock_guard<std::mutex> lock(mu_);
    buf_.assign(capacityBytes, 0);
    head_ = 0;
    tail_ = 0;
    size_ = 0;
    eof_ = false;
  }

  void wakeAll() {
    std::lock_guard<std::mutex> lock(mu_);
    cvWrite_.notify_all();
    cvRead_.notify_all();
  }

  void clear() {
    std::lock_guard<std::mutex> lock(mu_);
    head_ = 0;
    tail_ = 0;
    size_ = 0;
    eof_ = false;
    cvWrite_.notify_all();
  }

  size_t availableRead() {
    std::lock_guard<std::mutex> lock(mu_);
    return size_;
  }

  size_t write(const uint8_t* data, size_t len, const std::atomic<bool>& stopFlag, const std::atomic<bool>& seekFlag) {
    size_t written = 0;
    while (written < len && !stopFlag.load(std::memory_order_relaxed) && !seekFlag.load(std::memory_order_relaxed)) {
      std::unique_lock<std::mutex> lock(mu_);
      if (buf_.empty()) break;
      size_t freeSpace = buf_.size() - size_;
      if (freeSpace == 0) {
        cvWrite_.wait_for(lock, std::chrono::milliseconds(15));
        continue;
      }
      size_t chunk = std::min(len - written, freeSpace);
      size_t first = std::min(chunk, buf_.size() - tail_);
      std::memcpy(buf_.data() + tail_, data + written, first);
      if (chunk > first) {
        std::memcpy(buf_.data(), data + written + first, chunk - first);
      }
      tail_ = (tail_ + chunk) % buf_.size();
      size_ += chunk;
      written += chunk;
      cvRead_.notify_all();
    }
    return written;
  }

  size_t read(uint8_t* out, size_t len) {
    std::lock_guard<std::mutex> lock(mu_);
    if (size_ == 0) return 0;
    size_t chunk = std::min(len, size_);
    size_t first = std::min(chunk, buf_.size() - head_);
    std::memcpy(out, buf_.data() + head_, first);
    if (chunk > first) {
      std::memcpy(out + first, buf_.data(), chunk - first);
    }
    head_ = (head_ + chunk) % buf_.size();
    size_ -= chunk;
    cvWrite_.notify_all();
    return chunk;
  }

  void markEof(bool eof) {
    std::lock_guard<std::mutex> lock(mu_);
    eof_ = eof;
    cvRead_.notify_all();
  }

  bool isDrainedAndEof() {
    std::lock_guard<std::mutex> lock(mu_);
    return eof_ && size_ == 0;
  }

 private:
  std::mutex mu_;
  std::condition_variable cvWrite_;
  std::condition_variable cvRead_;
  std::vector<uint8_t> buf_;
  size_t head_ = 0;
  size_t tail_ = 0;
  size_t size_ = 0;
  bool eof_ = false;
};

static bool MemoryHasFlacSeektable(const std::vector<uint8_t>& buf) {
  if (buf.size() < 8 || std::memcmp(buf.data(), "fLaC", 4) != 0) return false;
  size_t pos = 4;
  while (pos + 4 <= buf.size()) {
    uint8_t hdr = buf[pos];
    uint32_t len = (static_cast<uint32_t>(buf[pos + 1]) << 16) |
                   (static_cast<uint32_t>(buf[pos + 2]) << 8) |
                   static_cast<uint32_t>(buf[pos + 3]);
    pos += 4;
    if (pos + len > buf.size()) break;
    if ((hdr & 0x7F) == 3 && len >= 18) return true;
    pos += len;
    if (hdr & 0x80) break;
  }
  return false;
}

static bool FileHasFlacSeektable(const std::wstring& path) {
  HANDLE h = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                         nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
  if (h == INVALID_HANDLE_VALUE) return false;
  uint8_t magic[4]{};
  DWORD read = 0;
  bool ok = false;
  if (ReadFile(h, magic, 4, &read, nullptr) && read == 4 && std::memcmp(magic, "fLaC", 4) == 0) {
    uint8_t hdr[4]{};
    while (ReadFile(h, hdr, 4, &read, nullptr) && read == 4) {
      uint32_t len = (static_cast<uint32_t>(hdr[1]) << 16) |
                     (static_cast<uint32_t>(hdr[2]) << 8) |
                     static_cast<uint32_t>(hdr[3]);
      if ((hdr[0] & 0x7F) == 3 && len >= 18) {
        ok = true;
        break;
      }
      if (hdr[0] & 0x80) break;
      LARGE_INTEGER move{};
      move.QuadPart = static_cast<LONGLONG>(len);
      if (!SetFilePointerEx(h, move, nullptr, FILE_CURRENT)) break;
    }
  }
  CloseHandle(h);
  return ok;
}

class ExclusiveSession {
 public:
  ~ExclusiveSession() { stop(); }

  bool start(
      const std::string& filePath,
      std::vector<uint8_t> memoryBytes,
      const std::string& requestedDeviceId,
      double startSec,
      bool startPaused,
      std::string& errorOut) {
    stop();

    filePath_ = filePath;
    memoryBytes_ = std::move(memoryBytes);
    requestedDeviceId_ = requestedDeviceId;
    paused_.store(startPaused, std::memory_order_relaxed);
    ended_.store(false, std::memory_order_relaxed);
    deviceLost_.store(false, std::memory_order_relaxed);
    stopRequested_.store(false, std::memory_order_relaxed);
    seekPending_.store(false, std::memory_order_relaxed);
    framesRendered_.store(0, std::memory_order_relaxed);
    framesAudible_.store(0, std::memory_order_relaxed);
    clockFlowing_.store(false, std::memory_order_relaxed);
    clockSampleQpc_.store(0, std::memory_order_relaxed);
    firstSampleAligned_ = false;
    readerPrimed_ = false;
    isFlacStream_ = false;
    hasFlacSeektable_ = false;
    seqDecodedFrames_ = 0;
    seqSkipTargetFrames_.store(-1, std::memory_order_relaxed);
    skipUntilTs100ns_.store(-1, std::memory_order_relaxed);
    needHwAnchor_.store(true, std::memory_order_relaxed);
    QueryPerformanceFrequency(&qpcFreq_);

    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_ = ExclusiveStateSnapshot{};
    }

    // Perform COM / Media Foundation / WASAPI Exclusive setup on the dedicated engine thread
    // so COM is strictly initialized as MTA on the thread owning the client.
    std::mutex initMu;
    std::condition_variable initCv;
    bool initDone = false;
    bool initOk = false;

    engineThread_ = std::thread([this, startSec, &initMu, &initCv, &initDone, &initOk, &errorOut]() {
      ComScope com;
      HRESULT mfHr = MFStartup(MF_VERSION, MFSTARTUP_NOSOCKET);
      bool mfStarted = SUCCEEDED(mfHr);

      auto finishInit = [&](bool ok, const std::string& err) {
        std::lock_guard<std::mutex> lk(initMu);
        initOk = ok;
        if (!ok) errorOut = err;
        initDone = true;
        initCv.notify_one();
      };

      if (!mfStarted) {
        finishInit(false, FriendlyError(mfHr, "Media Foundation initialization failed"));
        return;
      }

      std::string err;
      if (!openDecoderAndAudio(startSec, err)) {
        finishInit(false, err);
        MFShutdown();
        return;
      }

      finishInit(true, {});
      runLoop();
      cleanupResources();
      MFShutdown();
    });

    std::unique_lock<std::mutex> lk(initMu);
    initCv.wait(lk, [&] { return initDone; });
    if (!initOk) {
      stop();
      return false;
    }
    return true;
  }

  void pause() { paused_.store(true, std::memory_order_relaxed); }

  void resume() { paused_.store(false, std::memory_order_relaxed); }

  void seek(double sec) {
    if (sec < 0) sec = 0;
    {
      std::lock_guard<std::mutex> lk(seekMu_);
      seekTargetSec_ = sec;
      seekPending_.store(true, std::memory_order_release);
    }
    ended_.store(false, std::memory_order_relaxed);
    ring_.wakeAll();
  }

  void stop() {
    stopRequested_.store(true, std::memory_order_release);
    ring_.wakeAll();
    if (wakeEvent_) SetEvent(wakeEvent_);
    if (engineThread_.joinable()) engineThread_.join();
    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.active = false;
    }
  }

  ExclusiveStateSnapshot state() {
    std::lock_guard<std::mutex> lk(metaMu_);
    ExclusiveStateSnapshot snap = meta_;
    snap.paused = paused_.load(std::memory_order_relaxed);
    snap.ended = ended_.load(std::memory_order_relaxed);
    snap.deviceLost = deviceLost_.load(std::memory_order_relaxed);
    snap.clockFlowing = clockFlowing_.load(std::memory_order_acquire) && !snap.paused && !snap.ended;
    if (snap.outputSampleRateHz > 0) {
      double sec = static_cast<double>(framesAudible_.load(std::memory_order_acquire)) / static_cast<double>(snap.outputSampleRateHz);
      if (clockFlowing_.load(std::memory_order_acquire) && !snap.paused && !snap.ended && qpcFreq_.QuadPart > 0) {
        LARGE_INTEGER nowQpc;
        QueryPerformanceCounter(&nowQpc);
        double dt = static_cast<double>(nowQpc.QuadPart - clockSampleQpc_.load(std::memory_order_relaxed)) /
            static_cast<double>(qpcFreq_.QuadPart);
        if (dt > 0.0 && dt < 0.25) sec += dt;
      }
      if (snap.durationSec > 0 && sec > snap.durationSec) sec = snap.durationSec;
      snap.currentTimeSec = sec;
    }
    return snap;
  }

 private:
  bool openDecoderAndAudio(double startSec, std::string& errOut) {
    ComPtr<IMMDeviceEnumerator> enumerator;
    HRESULT hr = CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), reinterpret_cast<void**>(enumerator.put()));
    if (FAILED(hr)) {
      errOut = FriendlyError(hr, "Failed to create audio device enumerator");
      return false;
    }

    if (!requestedDeviceId_.empty()) {
      std::wstring wId = Utf8ToWide(requestedDeviceId_);
      hr = enumerator->GetDevice(wId.c_str(), device_.put());
    } else {
      hr = enumerator->GetDefaultAudioEndpoint(eRender, eConsole, device_.put());
    }
    if (FAILED(hr) || !device_) {
      errOut = FriendlyError(hr, "Could not open selected output device");
      return false;
    }

    std::string devId;
    std::string devName;
    {
      LPWSTR wid = nullptr;
      if (SUCCEEDED(device_->GetId(&wid)) && wid) {
        devId = WideToUtf8(wid);
        CoTaskMemFree(wid);
      }
      ComPtr<IPropertyStore> props;
      if (SUCCEEDED(device_->OpenPropertyStore(STGM_READ, props.put())) && props) {
        PROPVARIANT var;
        PropVariantInit(&var);
        if (SUCCEEDED(props->GetValue(PKEY_Device_FriendlyName, &var)) && var.vt == VT_LPWSTR && var.pwszVal) {
          devName = WideToUtf8(var.pwszVal);
        }
        PropVariantClear(&var);
      }
    }

    if (!memoryBytes_.empty()) {
      memStream_.reset(SHCreateMemStream(memoryBytes_.data(), static_cast<UINT>(memoryBytes_.size())));
      if (!memStream_) {
        errOut = "Failed to allocate stream for native audio decode";
        return false;
      }
      hr = MFCreateMFByteStreamOnStream(memStream_.get(), mfByteStream_.put());
      if (FAILED(hr)) {
        errOut = FriendlyError(hr, "Failed to wrap audio buffer for Media Foundation");
        return false;
      }
      hr = MFCreateSourceReaderFromByteStream(mfByteStream_.get(), nullptr, reader_.put());
    } else {
      std::wstring wPath = Utf8ToWide(filePath_);
      hr = MFCreateSourceReaderFromURL(wPath.c_str(), nullptr, reader_.put());
    }
    if (FAILED(hr) || !reader_) {
      errOut = FriendlyError(hr, "Failed to open audio stream natively");
      return false;
    }

    reader_->SetStreamSelection(MF_SOURCE_READER_ALL_STREAMS, FALSE);
    reader_->SetStreamSelection(MF_SOURCE_READER_FIRST_AUDIO_STREAM, TRUE);

    ComPtr<IMFMediaType> nativeType;
    hr = reader_->GetNativeMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, nativeType.put());
    if (FAILED(hr) || !nativeType) {
      errOut = FriendlyError(hr, "No audio stream found");
      return false;
    }

    UINT32 srcRate = 0;
    UINT32 srcChannels = 0;
    UINT32 srcBits = 0;
    GUID srcSubType = GUID_NULL;
    nativeType->GetGUID(MF_MT_SUBTYPE, &srcSubType);
    nativeType->GetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, &srcRate);
    nativeType->GetUINT32(MF_MT_AUDIO_NUM_CHANNELS, &srcChannels);
    nativeType->GetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, &srcBits);
    isFlacStream_ = IsEqualGUID(srcSubType, MFAudioFormat_FLAC);
    if (isFlacStream_) {
      if (!memoryBytes_.empty()) {
        hasFlacSeektable_ = MemoryHasFlacSeektable(memoryBytes_);
      } else if (!filePath_.empty() && filePath_.rfind("http://", 0) != 0 && filePath_.rfind("https://", 0) != 0) {
        hasFlacSeektable_ = FileHasFlacSeektable(Utf8ToWide(filePath_));
      } else {
        hasFlacSeektable_ = false;
      }
    }

    if (srcRate == 0 || srcChannels == 0) {
      errOut = "Unsupported audio stream sample rate or channel count";
      return false;
    }

    // Compressed codecs (AAC/MP3) leave native bits unset: 16-bit. Otherwise the narrowest container
    // that holds the source (20-bit in 24), then only ever wider before narrower.
    uint32_t requestedBits = srcBits == 0 ? 16 : srcBits > 24 ? 32 : srcBits > 16 ? 24 : 16;
    bool typeSet = false;
    for (uint32_t tryBits : {requestedBits, 24u, 32u, 16u}) {
      ComPtr<IMFMediaType> pcmReq;
      if (FAILED(MFCreateMediaType(pcmReq.put()))) continue;
      pcmReq->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
      pcmReq->SetGUID(MF_MT_SUBTYPE, MFAudioFormat_PCM);
      pcmReq->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, srcRate);
      pcmReq->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, srcChannels);
      pcmReq->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, tryBits);
      if (SUCCEEDED(reader_->SetCurrentMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, nullptr, pcmReq.get()))) {
        typeSet = true;
        break;
      }
    }
    if (!typeSet) {
      errOut = "Media Foundation could not configure integer PCM output at the source sample rate";
      return false;
    }

    ComPtr<IMFMediaType> curType;
    hr = reader_->GetCurrentMediaType(MF_SOURCE_READER_FIRST_AUDIO_STREAM, curType.put());
    if (FAILED(hr) || !curType) {
      errOut = FriendlyError(hr, "Failed reading negotiated PCM type");
      return false;
    }

    UINT32 pcmRate = 0, pcmChannels = 0, pcmBits = 0;
    curType->GetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, &pcmRate);
    curType->GetUINT32(MF_MT_AUDIO_NUM_CHANNELS, &pcmChannels);
    curType->GetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, &pcmBits);

    if (pcmRate != srcRate) {
      errOut = "Native decoder changed sample rate; refusing hidden resampling";
      return false;
    }

    double durationSec = 0.0;
    PROPVARIANT durVar;
    PropVariantInit(&durVar);
    if (SUCCEEDED(reader_->GetPresentationAttribute(MF_SOURCE_READER_MEDIASOURCE, MF_PD_DURATION, &durVar))) {
      if (durVar.vt == VT_UI8) durationSec = static_cast<double>(durVar.uhVal.QuadPart) / 10000000.0;
      else if (durVar.vt == VT_I8) durationSec = static_cast<double>(durVar.hVal.QuadPart) / 10000000.0;
    }
    PropVariantClear(&durVar);

    if (startSec > 0.02) {
      seekReaderAndArmSkip(startSec, pcmRate);
    }

    // Activate WASAPI Exclusive client at exact pcmRate + pcmChannels.
    hr = device_->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(audioClient_.put()));
    if (FAILED(hr) || !audioClient_) {
      errOut = FriendlyError(hr, "Failed activating WASAPI audio client");
      return false;
    }

    WAVEFORMATEXTENSIBLE chosenExt{};
    WAVEFORMATEX chosenSimple{};
    bool useSimple = false;
    bool formatMatched = false;

    for (const auto& cand : CandidateWireFormats(pcmBits)) {
      if (cand.extensible) {
        WAVEFORMATEXTENSIBLE wfx = MakePcmExtensible(pcmRate, pcmChannels, cand.containerBits, cand.validBits);
        HRESULT sup = audioClient_->IsFormatSupported(AUDCLNT_SHAREMODE_EXCLUSIVE, &wfx.Format, nullptr);
        if (sup == S_OK) {
          chosenExt = wfx;
          useSimple = false;
          formatMatched = true;
          break;
        }
      } else {
        WAVEFORMATEX wfx{};
        wfx.wFormatTag = WAVE_FORMAT_PCM;
        wfx.nChannels = static_cast<WORD>(pcmChannels);
        wfx.nSamplesPerSec = pcmRate;
        wfx.wBitsPerSample = cand.containerBits;
        wfx.nBlockAlign = static_cast<WORD>(pcmChannels * (cand.containerBits / 8));
        wfx.nAvgBytesPerSec = pcmRate * wfx.nBlockAlign;
        wfx.cbSize = 0;
        HRESULT sup = audioClient_->IsFormatSupported(AUDCLNT_SHAREMODE_EXCLUSIVE, &wfx, nullptr);
        if (sup == S_OK) {
          chosenSimple = wfx;
          useSimple = true;
          formatMatched = true;
          break;
        }
      }
    }

    if (!formatMatched) {
      errOut = "DAC rejected " + std::to_string(pcmRate) + " Hz / " + std::to_string(pcmBits) + "-bit in WASAPI Exclusive mode";
      return false;
    }

    const WAVEFORMATEX* fmtPtr = useSimple ? &chosenSimple : &chosenExt.Format;
    REFERENCE_TIME defPeriod = 0, minPeriod = 0;
    audioClient_->GetDevicePeriod(&defPeriod, &minPeriod);
    REFERENCE_TIME bufferDur = std::max<REFERENCE_TIME>(minPeriod, std::max<REFERENCE_TIME>(defPeriod, 200000)); // >= 20ms

    hr = audioClient_->Initialize(AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, bufferDur, bufferDur, fmtPtr, nullptr);
    if (hr == AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED) {
      UINT32 unalignedFrames = 0;
      hr = audioClient_->GetBufferSize(&unalignedFrames);
      if (SUCCEEDED(hr) && unalignedFrames > 0) {
        audioClient_.reset();
        REFERENCE_TIME alignedDur = static_cast<REFERENCE_TIME>((10000.0 * 1000.0 * unalignedFrames / pcmRate) + 0.5);
        hr = device_->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, reinterpret_cast<void**>(audioClient_.put()));
        if (SUCCEEDED(hr) && audioClient_) {
          hr = audioClient_->Initialize(AUDCLNT_SHAREMODE_EXCLUSIVE, AUDCLNT_STREAMFLAGS_EVENTCALLBACK, alignedDur, alignedDur, fmtPtr, nullptr);
        }
      }
    }
    if (FAILED(hr)) {
      errOut = FriendlyError(hr, "WASAPI Exclusive initialization failed");
      return false;
    }

    UINT32 bufferFrames = 0;
    hr = audioClient_->GetBufferSize(&bufferFrames);
    if (FAILED(hr) || bufferFrames == 0) {
      errOut = FriendlyError(hr, "Failed getting exclusive buffer size");
      return false;
    }

    wakeEvent_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    if (!wakeEvent_) {
      errOut = "Failed creating audio wait event";
      return false;
    }
    hr = audioClient_->SetEventHandle(wakeEvent_);
    if (FAILED(hr)) {
      errOut = FriendlyError(hr, "Failed binding exclusive audio event");
      return false;
    }

    hr = audioClient_->GetService(__uuidof(IAudioRenderClient), reinterpret_cast<void**>(renderClient_.put()));
    if (FAILED(hr) || !renderClient_) {
      errOut = FriendlyError(hr, "Failed acquiring audio render client");
      return false;
    }

    audioClock_.reset();
    clockFreq_ = 0;
    if (SUCCEEDED(audioClient_->GetService(__uuidof(IAudioClock), reinterpret_cast<void**>(audioClock_.put()))) && audioClock_) {
      if (FAILED(audioClock_->GetFrequency(&clockFreq_))) clockFreq_ = 0;
    }

    pcmRate_ = pcmRate;
    pcmChannels_ = pcmChannels;
    pcmBytesPerSample_ = pcmBits / 8;
    wireBytesPerSample_ = fmtPtr->wBitsPerSample / 8;
    wireBlockAlign_ = fmtPtr->nBlockAlign;
    bufferFrames_ = bufferFrames;
    uint32_t validBits = useSimple ? chosenSimple.wBitsPerSample : chosenExt.Samples.wValidBitsPerSample;

    // 1 second PCM ring buffer so decoder runs well ahead of hardware callbacks without stalls.
    size_t pcmFrameBytes = static_cast<size_t>(pcmChannels_) * pcmBytesPerSample_;
    ring_.reset(pcmFrameBytes * pcmRate_);

    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.active = true;
      meta_.deviceId = devId;
      meta_.deviceName = devName;
      meta_.durationSec = durationSec;
      meta_.sourceSampleRateHz = srcRate;
      meta_.sourceBitDepth = srcBits > 0 ? srcBits : pcmBits;
      meta_.sourceChannels = srcChannels;
      meta_.outputSampleRateHz = pcmRate;
      meta_.outputBitDepth = validBits;
      meta_.outputContainerBits = fmtPtr->wBitsPerSample;
      meta_.bufferFrames = bufferFrames;
      meta_.latencyMs = (static_cast<double>(bufferFrames) * 1000.0) / static_cast<double>(pcmRate);
    }

    return true;
  }

  void seekReaderAndArmSkip(double targetSec, uint32_t pcmRate) {
    if (!reader_) return;
    const double clampedSec = std::max(0.0, targetSec);
    const uint64_t targetFrames = static_cast<uint64_t>(std::llround(clampedSec * static_cast<double>(pcmRate)));

    // Windows MFFlacSource linearly guesses byte offsets and stamps fake sampleTs when a FLAC stream lacks
    // a SEEKTABLE. Decode sequentially from frame 0 and count exact PCM frames instead of mis-seeking.
    if (isFlacStream_ && !hasFlacSeektable_) {
      if (readerPrimed_ || clampedSec <= 0.02) {
        PROPVARIANT zeroVar;
        PropVariantInit(&zeroVar);
        zeroVar.vt = VT_I8;
        zeroVar.hVal.QuadPart = 0;
        reader_->SetCurrentPosition(GUID_NULL, zeroVar);
        PropVariantClear(&zeroVar);
      }
      ring_.markEof(false);
      seqDecodedFrames_ = 0;
      skipUntilTs100ns_.store(-1, std::memory_order_release);
      seqSkipTargetFrames_.store(clampedSec > 0.02 ? static_cast<int64_t>(targetFrames) : -1, std::memory_order_release);
      framesRendered_.store(targetFrames, std::memory_order_relaxed);
      framesAudible_.store(targetFrames, std::memory_order_release);
      clockFlowing_.store(false, std::memory_order_release);
      needHwAnchor_.store(true, std::memory_order_release);
      firstSampleAligned_ = (clampedSec > 0.02);
      return;
    }

    if (!readerPrimed_ && clampedSec > 0.02) {
      // Windows MFFlacSource ignores SetCurrentPosition before the first ReadSample initializes decoder state.
      for (int i = 0; i < 4; ++i) {
        DWORD primeFlags = 0;
        ComPtr<IMFSample> primeSample;
        HRESULT primeHr = reader_->ReadSample(
            MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, nullptr, &primeFlags, nullptr, primeSample.put());
        readerPrimed_ = true;
        if (FAILED(primeHr) || (primeFlags & MF_SOURCE_READERF_ENDOFSTREAM) || primeSample) break;
      }
    }
    const LONGLONG target100ns = static_cast<LONGLONG>(std::llround(clampedSec * 10000000.0));
    PROPVARIANT posVar;
    PropVariantInit(&posVar);
    posVar.vt = VT_I8;
    posVar.hVal.QuadPart = target100ns;
    reader_->SetCurrentPosition(GUID_NULL, posVar);
    PropVariantClear(&posVar);
    ring_.markEof(false);
    seqSkipTargetFrames_.store(-1, std::memory_order_release);
    skipUntilTs100ns_.store(clampedSec > 0.02 ? target100ns : -1, std::memory_order_release);
    framesRendered_.store(targetFrames, std::memory_order_relaxed);
    framesAudible_.store(targetFrames, std::memory_order_release);
    clockFlowing_.store(false, std::memory_order_release);
    needHwAnchor_.store(true, std::memory_order_release);
    firstSampleAligned_ = (clampedSec > 0.02);
  }

  void runLoop() {
    // Start dedicated decoder worker so WASAPI callbacks never block on file I/O or FLAC decode.
    decoderThread_ = std::thread([this]() {
      ComScope com;
      std::vector<uint8_t> decodeTmp;
      while (!stopRequested_.load(std::memory_order_acquire)) {
        if (seekPending_.load(std::memory_order_acquire)) {
          double target = 0.0;
          {
            std::lock_guard<std::mutex> lk(seekMu_);
            target = seekTargetSec_;
            seekPending_.store(false, std::memory_order_release);
          }
          ring_.clear();
          seekReaderAndArmSkip(target, pcmRate_);
        }

        if (ring_.isDrainedAndEof()) {
          std::this_thread::sleep_for(std::chrono::milliseconds(15));
          continue;
        }

        DWORD flags = 0;
        LONGLONG sampleTs = -1;
        ComPtr<IMFSample> sample;
        HRESULT hr = reader_->ReadSample(
            MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, nullptr, &flags, &sampleTs, sample.put());
        readerPrimed_ = true;
        if (FAILED(hr) || (flags & MF_SOURCE_READERF_ENDOFSTREAM)) {
          skipUntilTs100ns_.store(-1, std::memory_order_release);
          seqSkipTargetFrames_.store(-1, std::memory_order_release);
          ring_.markEof(true);
          std::this_thread::sleep_for(std::chrono::milliseconds(20));
          continue;
        }
        if (flags & (MF_SOURCE_READERF_CURRENTMEDIATYPECHANGED | MF_SOURCE_READERF_STREAMTICK)) {
          if (!sample) continue;
        }
        if (!sample) continue;

        ComPtr<IMFMediaBuffer> mbuf;
        if (FAILED(sample->ConvertToContiguousBuffer(mbuf.put())) || !mbuf) continue;
        BYTE* rawPtr = nullptr;
        DWORD rawLen = 0;
        if (SUCCEEDED(mbuf->Lock(&rawPtr, nullptr, &rawLen)) && rawPtr && rawLen > 0) {
          BYTE* writePtr = rawPtr;
          DWORD writeLen = rawLen;
          const int64_t seqTarget = seqSkipTargetFrames_.load(std::memory_order_acquire);
          const LONGLONG skipUntil = skipUntilTs100ns_.load(std::memory_order_acquire);
          if (seqTarget >= 0) {
            const size_t pcmFrameBytes = static_cast<size_t>(pcmChannels_) * pcmBytesPerSample_;
            const size_t sampleFrames = pcmFrameBytes > 0 ? (static_cast<size_t>(rawLen) / pcmFrameBytes) : 0;
            const uint64_t startFrame = seqDecodedFrames_;
            const uint64_t endFrame = startFrame + sampleFrames;
            seqDecodedFrames_ = endFrame;
            if (endFrame <= static_cast<uint64_t>(seqTarget)) {
              mbuf->Unlock();
              continue;
            }
            if (startFrame < static_cast<uint64_t>(seqTarget) && sampleFrames > 0) {
              const size_t trimFrames = static_cast<size_t>(static_cast<uint64_t>(seqTarget) - startFrame);
              const size_t trimBytes = trimFrames * pcmFrameBytes;
              writePtr += trimBytes;
              writeLen -= static_cast<DWORD>(trimBytes);
            }
            const uint64_t alignedFrames = static_cast<uint64_t>(seqTarget);
            framesRendered_.store(alignedFrames, std::memory_order_relaxed);
            framesAudible_.store(alignedFrames, std::memory_order_release);
            needHwAnchor_.store(true, std::memory_order_release);
            seqSkipTargetFrames_.store(-1, std::memory_order_release);
            firstSampleAligned_ = true;
          } else if (skipUntil >= 0 && sampleTs >= 0) {
            const size_t pcmFrameBytes = static_cast<size_t>(pcmChannels_) * pcmBytesPerSample_;
            const size_t sampleFrames = pcmFrameBytes > 0 ? (static_cast<size_t>(rawLen) / pcmFrameBytes) : 0;
            const LONGLONG sampleDur100ns = pcmRate_ > 0
                ? static_cast<LONGLONG>(std::llround(static_cast<double>(sampleFrames) * 10000000.0 / pcmRate_))
                : 0;
            const LONGLONG sampleEnd100ns = sampleTs + sampleDur100ns;
            if (sampleEnd100ns <= skipUntil) {
              mbuf->Unlock();
              continue;
            }
            if (sampleTs < skipUntil && sampleFrames > 0) {
              const size_t trimFrames = std::min<size_t>(
                  sampleFrames - 1,
                  static_cast<size_t>((static_cast<double>(skipUntil - sampleTs) / 10000000.0) * pcmRate_));
              const size_t trimBytes = trimFrames * pcmFrameBytes;
              writePtr += trimBytes;
              writeLen -= static_cast<DWORD>(trimBytes);
              const LONGLONG actualStart100ns = sampleTs
                  + static_cast<LONGLONG>(std::llround(static_cast<double>(trimFrames) * 10000000.0 / pcmRate_));
              const uint64_t alignedFrames =
                  static_cast<uint64_t>(std::llround((static_cast<double>(actualStart100ns) / 10000000.0) * pcmRate_));
              framesRendered_.store(alignedFrames, std::memory_order_relaxed);
              framesAudible_.store(alignedFrames, std::memory_order_release);
              needHwAnchor_.store(true, std::memory_order_release);
            } else {
              const uint64_t alignedFrames =
                  static_cast<uint64_t>(std::llround((static_cast<double>(sampleTs) / 10000000.0) * pcmRate_));
              framesRendered_.store(alignedFrames, std::memory_order_relaxed);
              framesAudible_.store(alignedFrames, std::memory_order_release);
              needHwAnchor_.store(true, std::memory_order_release);
            }
            skipUntilTs100ns_.store(-1, std::memory_order_release);
            firstSampleAligned_ = true;
          } else if (!firstSampleAligned_ && sampleTs >= 0) {
            firstSampleAligned_ = true;
            if (sampleTs > 0 && sampleTs < 50000000) {
              const uint64_t alignedFrames =
                  static_cast<uint64_t>(std::llround((static_cast<double>(sampleTs) / 10000000.0) * pcmRate_));
              framesRendered_.store(alignedFrames, std::memory_order_relaxed);
              framesAudible_.store(alignedFrames, std::memory_order_release);
              needHwAnchor_.store(true, std::memory_order_release);
            }
          }
          ring_.write(writePtr, writeLen, stopRequested_, seekPending_);
          mbuf->Unlock();
        }
      }
    });

    // Wait briefly so post-seek / initial PCM frames are buffered before hardware clock starts.
    const size_t pcmFrameBytes = static_cast<size_t>(pcmChannels_) * pcmBytesPerSample_;
    const size_t minPrefill = std::min<size_t>(pcmFrameBytes * bufferFrames_ * 2, pcmFrameBytes * pcmRate_ / 4);
    for (int i = 0; i < 400 && !stopRequested_.load(std::memory_order_relaxed); ++i) {
      const bool skipDone = skipUntilTs100ns_.load(std::memory_order_acquire) < 0 &&
          seqSkipTargetFrames_.load(std::memory_order_acquire) < 0;
      if ((skipDone && ring_.availableRead() >= minPrefill) || ring_.isDrainedAndEof()) break;
      std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }

    DWORD taskIdx = 0;
    HANDLE mmTask = AvSetMmThreadCharacteristicsW(L"Pro Audio", &taskIdx);

    BYTE* initData = nullptr;
    if (SUCCEEDED(renderClient_->GetBuffer(bufferFrames_, &initData)) && initData) {
      std::memset(initData, 0, static_cast<size_t>(bufferFrames_) * wireBlockAlign_);
      renderClient_->ReleaseBuffer(bufferFrames_, AUDCLNT_BUFFERFLAGS_SILENT);
    }

    HRESULT startHr = audioClient_->Start();
    if (FAILED(startHr)) {
      {
        std::lock_guard<std::mutex> lk(metaMu_);
        meta_.error = FriendlyError(startHr, "Failed starting WASAPI Exclusive stream");
      }
      stopRequested_.store(true, std::memory_order_release);
      if (decoderThread_.joinable()) decoderThread_.join();
      if (mmTask) AvRevertMmThreadCharacteristics(mmTask);
      return;
    }

    std::vector<uint8_t> pcmScratch(static_cast<size_t>(bufferFrames_) * pcmFrameBytes);
    bool hwAnchorSet = false;
    UINT64 hwAnchorDevPos = 0;
    uint64_t hwAnchorTrackFrames = 0;

    while (!stopRequested_.load(std::memory_order_acquire)) {
      DWORD waitRes = WaitForSingleObject(wakeEvent_, 250);
      if (stopRequested_.load(std::memory_order_acquire)) break;
      if (waitRes != WAIT_OBJECT_0 && waitRes != WAIT_TIMEOUT) break;

      // In exclusive event-driven mode, bufferFrames_ is the period buffer ready on wake.
      BYTE* outData = nullptr;
      HRESULT hr = renderClient_->GetBuffer(bufferFrames_, &outData);
      if (hr == AUDCLNT_E_DEVICE_INVALIDATED) {
        deviceLost_.store(true, std::memory_order_relaxed);
        std::lock_guard<std::mutex> lk(metaMu_);
        meta_.error = "External audio device was disconnected";
        break;
      }
      if (FAILED(hr) || !outData) continue;

      if (paused_.load(std::memory_order_relaxed) || seekPending_.load(std::memory_order_relaxed)) {
        std::memset(outData, 0, static_cast<size_t>(bufferFrames_) * wireBlockAlign_);
        renderClient_->ReleaseBuffer(bufferFrames_, AUDCLNT_BUFFERFLAGS_SILENT);
        clockFlowing_.store(false, std::memory_order_release);
        hwAnchorSet = false;
        continue;
      }

      const size_t wantedBytes = static_cast<size_t>(bufferFrames_) * pcmFrameBytes;
      size_t gotBytes = ring_.read(pcmScratch.data(), wantedBytes);
      uint32_t gotFrames = static_cast<uint32_t>(gotBytes / pcmFrameBytes);

      if (gotFrames == 0 && ring_.isDrainedAndEof()) {
        std::memset(outData, 0, static_cast<size_t>(bufferFrames_) * wireBlockAlign_);
        renderClient_->ReleaseBuffer(bufferFrames_, AUDCLNT_BUFFERFLAGS_SILENT);
        clockFlowing_.store(false, std::memory_order_release);
        ended_.store(true, std::memory_order_relaxed);
        continue;
      }

      if (gotFrames > 0) {
        ConvertPcmToWire(
            pcmScratch.data(),
            outData,
            gotFrames * pcmChannels_,
            pcmBytesPerSample_,
            wireBytesPerSample_);
      }
      if (gotFrames < bufferFrames_) {
        std::memset(
            outData + static_cast<size_t>(gotFrames) * wireBlockAlign_,
            0,
            static_cast<size_t>(bufferFrames_ - gotFrames) * wireBlockAlign_);
      }

      HRESULT relHr = renderClient_->ReleaseBuffer(bufferFrames_, gotFrames == 0 ? AUDCLNT_BUFFERFLAGS_SILENT : 0);
      if (relHr == AUDCLNT_E_DEVICE_INVALIDATED) {
        deviceLost_.store(true, std::memory_order_relaxed);
        break;
      }
      if (gotFrames > 0) {
        const uint64_t submitted = framesRendered_.fetch_add(gotFrames, std::memory_order_relaxed) + gotFrames;
        if (needHwAnchor_.exchange(false, std::memory_order_acquire)) {
          hwAnchorSet = false;
        }
        if (audioClock_ && clockFreq_ > 0 && pcmRate_ > 0) {
          UINT64 devPos = 0;
          if (SUCCEEDED(audioClock_->GetPosition(&devPos, nullptr))) {
            LARGE_INTEGER nowQpc;
            QueryPerformanceCounter(&nowQpc);
            if (!hwAnchorSet) {
              hwAnchorSet = true;
              const UINT64 prerollDev =
                  static_cast<UINT64>((static_cast<double>(bufferFrames_) / static_cast<double>(pcmRate_)) * static_cast<double>(clockFreq_));
              hwAnchorDevPos = devPos + prerollDev;
              hwAnchorTrackFrames = framesAudible_.load(std::memory_order_acquire);
              clockFlowing_.store(false, std::memory_order_release);
            } else if (devPos >= hwAnchorDevPos) {
              const uint64_t playedDelta =
                  static_cast<uint64_t>((static_cast<double>(devPos - hwAnchorDevPos) * static_cast<double>(pcmRate_)) / static_cast<double>(clockFreq_));
              framesAudible_.store(std::min<uint64_t>(submitted, hwAnchorTrackFrames + playedDelta), std::memory_order_release);
              clockSampleQpc_.store(nowQpc.QuadPart, std::memory_order_relaxed);
              clockFlowing_.store(true, std::memory_order_release);
            }
          }
        } else {
          const uint64_t minBase = framesAudible_.load(std::memory_order_acquire);
          const uint64_t fallbackAudible = submitted > bufferFrames_ ? std::max(minBase, submitted - bufferFrames_) : minBase;
          framesAudible_.store(fallbackAudible, std::memory_order_release);
        }
      } else {
        clockFlowing_.store(false, std::memory_order_release);
      }
    }

    audioClient_->Stop();
    stopRequested_.store(true, std::memory_order_release);
    if (decoderThread_.joinable()) decoderThread_.join();
    if (mmTask) AvRevertMmThreadCharacteristics(mmTask);
  }

  void cleanupResources() {
    audioClock_.reset();
    renderClient_.reset();
    audioClient_.reset();
    device_.reset();
    reader_.reset();
    mfByteStream_.reset();
    memStream_.reset();
    memoryBytes_.clear();
    if (wakeEvent_) {
      CloseHandle(wakeEvent_);
      wakeEvent_ = nullptr;
    }
  }

  std::string filePath_;
  std::vector<uint8_t> memoryBytes_;
  std::string requestedDeviceId_;

  ComPtr<IMMDevice> device_;
  ComPtr<IAudioClient> audioClient_;
  ComPtr<IAudioRenderClient> renderClient_;
  ComPtr<IAudioClock> audioClock_;
  UINT64 clockFreq_ = 0;
  LARGE_INTEGER qpcFreq_{};
  ComPtr<IStream> memStream_;
  ComPtr<IMFByteStream> mfByteStream_;
  ComPtr<IMFSourceReader> reader_;
  HANDLE wakeEvent_ = nullptr;

  uint32_t pcmRate_ = 0;
  uint32_t pcmChannels_ = 0;
  uint32_t pcmBytesPerSample_ = 0;
  uint32_t wireBytesPerSample_ = 0;
  uint32_t wireBlockAlign_ = 0;
  UINT32 bufferFrames_ = 0;

  PcmRingBuffer ring_;
  std::thread engineThread_;
  std::thread decoderThread_;

  std::atomic<bool> stopRequested_{false};
  std::atomic<bool> paused_{false};
  std::atomic<bool> ended_{false};
  std::atomic<bool> deviceLost_{false};
  std::atomic<uint64_t> framesRendered_{0};
  std::atomic<uint64_t> framesAudible_{0};
  std::atomic<LONGLONG> clockSampleQpc_{0};
  std::atomic<bool> clockFlowing_{false};
  std::atomic<bool> needHwAnchor_{true};
  bool firstSampleAligned_ = false;
  bool readerPrimed_ = false;
  bool isFlacStream_ = false;
  bool hasFlacSeektable_ = false;
  uint64_t seqDecodedFrames_ = 0;
  std::atomic<int64_t> seqSkipTargetFrames_{-1};
  std::atomic<LONGLONG> skipUntilTs100ns_{-1};

  std::mutex seekMu_;
  double seekTargetSec_ = 0.0;
  std::atomic<bool> seekPending_{false};

  std::mutex metaMu_;
  ExclusiveStateSnapshot meta_;
};

static ExclusiveSession g_session;

static napi_value MakeString(napi_env env, const std::string& s) {
  napi_value v = nullptr;
  napi_create_string_utf8(env, s.data(), s.size(), &v);
  return v;
}

static napi_value MakeBool(napi_env env, bool b) {
  napi_value v = nullptr;
  napi_get_boolean(env, b, &v);
  return v;
}

static napi_value MakeUint32(napi_env env, uint32_t n) {
  napi_value v = nullptr;
  napi_create_uint32(env, n, &v);
  return v;
}

static napi_value MakeDouble(napi_env env, double n) {
  napi_value v = nullptr;
  napi_create_double(env, n, &v);
  return v;
}

static std::string GetStringProp(napi_env env, napi_value obj, const char* key) {
  napi_value val = nullptr;
  if (napi_get_named_property(env, obj, key, &val) != napi_ok || !val) return {};
  napi_valuetype type = napi_undefined;
  if (napi_typeof(env, val, &type) != napi_ok || type != napi_string) return {};
  size_t len = 0;
  napi_get_value_string_utf8(env, val, nullptr, 0, &len);
  std::string out(len, '\0');
  napi_get_value_string_utf8(env, val, out.data(), len + 1, &len);
  return out;
}

static double GetDoubleProp(napi_env env, napi_value obj, const char* key, double fallback) {
  napi_value val = nullptr;
  if (napi_get_named_property(env, obj, key, &val) != napi_ok || !val) return fallback;
  napi_valuetype type = napi_undefined;
  if (napi_typeof(env, val, &type) != napi_ok || type != napi_number) return fallback;
  double out = fallback;
  napi_get_value_double(env, val, &out);
  return out;
}

static bool GetBoolProp(napi_env env, napi_value obj, const char* key, bool fallback) {
  napi_value val = nullptr;
  if (napi_get_named_property(env, obj, key, &val) != napi_ok || !val) return fallback;
  napi_valuetype type = napi_undefined;
  if (napi_typeof(env, val, &type) != napi_ok || type != napi_boolean) return fallback;
  bool out = fallback;
  napi_get_value_bool(env, val, &out);
  return out;
}

static napi_value SnapshotToJs(napi_env env, const ExclusiveStateSnapshot& s) {
  napi_value obj = nullptr;
  napi_create_object(env, &obj);
  napi_set_named_property(env, obj, "active", MakeBool(env, s.active));
  napi_set_named_property(env, obj, "paused", MakeBool(env, s.paused));
  napi_set_named_property(env, obj, "ended", MakeBool(env, s.ended));
  napi_set_named_property(env, obj, "deviceLost", MakeBool(env, s.deviceLost));
  napi_set_named_property(env, obj, "clockFlowing", MakeBool(env, s.clockFlowing));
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

static napi_value ListDevicesJs(napi_env env, napi_callback_info) {
  auto devices = EnumerateOutputDevices();
  napi_value arr = nullptr;
  napi_create_array_with_length(env, devices.size(), &arr);
  for (size_t i = 0; i < devices.size(); ++i) {
    const auto& d = devices[i];
    napi_value item = nullptr;
    napi_create_object(env, &item);
    napi_set_named_property(env, item, "id", MakeString(env, d.id));
    napi_set_named_property(env, item, "name", MakeString(env, d.name));
    napi_set_named_property(env, item, "kind", MakeString(env, d.kind));
    napi_set_named_property(env, item, "enumerator", MakeString(env, d.enumerator));
    napi_set_named_property(env, item, "isDefault", MakeBool(env, d.isDefault));
    napi_set_named_property(env, item, "isExternal", MakeBool(env, d.isExternal));
    napi_set_named_property(env, item, "isBluetooth", MakeBool(env, d.isBluetooth));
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
  if (argc < 1) {
    napi_throw_type_error(env, nullptr, "Expected options object");
    return nullptr;
  }

  std::string path = GetStringProp(env, argv[0], "path");
  std::string deviceId = GetStringProp(env, argv[0], "deviceId");
  double startSec = GetDoubleProp(env, argv[0], "startSec", 0.0);
  bool paused = GetBoolProp(env, argv[0], "paused", false);

  std::vector<uint8_t> memBytes;
  napi_value bytesVal = nullptr;
  if (napi_get_named_property(env, argv[0], "bytes", &bytesVal) == napi_ok && bytesVal) {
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

  std::string err;
  bool ok = g_session.start(path, std::move(memBytes), deviceId, startSec, paused, err);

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

static void ExecuteStartAsync(napi_env, void* data) {
  auto* w = static_cast<StartAsyncWork*>(data);
  w->ok = g_session.start(w->path, std::move(w->bytes), w->deviceId, w->startSec, w->paused, w->error);
  w->state = g_session.state();
}

static void CompleteStartAsync(napi_env env, napi_status, void* data) {
  auto* w = static_cast<StartAsyncWork*>(data);
  napi_value res = nullptr;
  napi_create_object(env, &res);
  napi_set_named_property(env, res, "ok", MakeBool(env, w->ok));
  napi_set_named_property(env, res, "error", MakeString(env, w->error));
  napi_set_named_property(env, res, "state", SnapshotToJs(env, w->state));
  napi_resolve_deferred(env, w->deferred, res);
  napi_delete_async_work(env, w->work);
  delete w;
}

static napi_value StartAsyncJs(napi_env env, napi_callback_info info) {
  size_t argc = 1;
  napi_value argv[1]{};
  napi_get_cb_info(env, info, &argc, argv, nullptr, nullptr);
  if (argc < 1) {
    napi_throw_type_error(env, nullptr, "Expected options object");
    return nullptr;
  }

  auto* w = new StartAsyncWork();
  w->path = GetStringProp(env, argv[0], "path");
  w->deviceId = GetStringProp(env, argv[0], "deviceId");
  w->startSec = GetDoubleProp(env, argv[0], "startSec", 0.0);
  w->paused = GetBoolProp(env, argv[0], "paused", false);

  napi_value bytesVal = nullptr;
  if (napi_get_named_property(env, argv[0], "bytes", &bytesVal) == napi_ok && bytesVal) {
    bool isBuf = false;
    bool isTyped = false;
    napi_is_buffer(env, bytesVal, &isBuf);
    napi_is_typedarray(env, bytesVal, &isTyped);
    if (isBuf) {
      void* data = nullptr;
      size_t len = 0;
      if (napi_get_buffer_info(env, bytesVal, &data, &len) == napi_ok && data && len > 0) {
        const auto* p = static_cast<const uint8_t*>(data);
        w->bytes.assign(p, p + len);
      }
    } else if (isTyped) {
      napi_typedarray_type ttype;
      size_t len = 0;
      void* data = nullptr;
      if (napi_get_typedarray_info(env, bytesVal, &ttype, &len, &data, nullptr, nullptr) == napi_ok &&
          ttype == napi_uint8_array && data && len > 0) {
        const auto* p = static_cast<const uint8_t*>(data);
        w->bytes.assign(p, p + len);
      }
    }
  }

  napi_value promise = nullptr;
  napi_create_promise(env, &w->deferred, &promise);
  napi_value name = MakeString(env, "wasapi_start");
  napi_create_async_work(env, nullptr, name, ExecuteStartAsync, CompleteStartAsync, w, &w->work);
  napi_queue_async_work(env, w->work);
  return promise;
}

struct StopAsyncWork {
  napi_async_work work = nullptr;
  napi_deferred deferred = nullptr;
};

static void ExecuteStopAsync(napi_env, void*) {
  g_session.stop();
}

static void CompleteStopAsync(napi_env env, napi_status, void* data) {
  auto* w = static_cast<StopAsyncWork*>(data);
  napi_value undef = nullptr;
  napi_get_undefined(env, &undef);
  napi_resolve_deferred(env, w->deferred, undef);
  napi_delete_async_work(env, w->work);
  delete w;
}

static napi_value StopAsyncJs(napi_env env, napi_callback_info) {
  auto* w = new StopAsyncWork();
  napi_value promise = nullptr;
  napi_create_promise(env, &w->deferred, &promise);
  napi_value name = MakeString(env, "wasapi_stop");
  napi_create_async_work(env, nullptr, name, ExecuteStopAsync, CompleteStopAsync, w, &w->work);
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

NAPI_MODULE(wasapi_exclusive, Init)
