#include <AudioToolbox/AudioToolbox.h>
#include <AudioUnit/AudioUnit.h>
#include <CoreAudio/CoreAudio.h>
#include <CoreFoundation/CoreFoundation.h>
#include <node_api.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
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

namespace {

struct ExclusiveDeviceInfo {
  std::string id;
  std::string name;
  std::string kind;
  std::string enumerator;
  bool isDefault = false;
  bool isExternal = false;
  uint32_t defaultSampleRateHz = 44100;
  uint32_t defaultChannels = 2;
  uint32_t defaultBitDepth = 24;
  AudioDeviceID audioDeviceId = kAudioObjectUnknown;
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

  void wakeAll() {
    spaceCv_.notify_all();
  }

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

static std::string CfStringToUtf8(CFStringRef str) {
  if (!str) return "";
  CFIndex len = CFStringGetLength(str);
  CFIndex maxSize = CFStringGetMaximumSizeForEncoding(len, kCFStringEncodingUTF8) + 1;
  std::string out(static_cast<size_t>(maxSize), '\0');
  if (CFStringGetCString(str, out.data(), maxSize, kCFStringEncodingUTF8)) {
    out.resize(std::strlen(out.c_str()));
    return out;
  }
  return "";
}

static std::string GetDeviceStringProp(AudioObjectID dev, AudioObjectPropertySelector selector, AudioObjectPropertyScope scope) {
  AudioObjectPropertyAddress addr{selector, scope, kAudioObjectPropertyElementMain};
  CFStringRef str = nullptr;
  UInt32 size = sizeof(str);
  if (AudioObjectGetPropertyData(dev, &addr, 0, nullptr, &size, &str) != noErr || !str) return "";
  std::string res = CfStringToUtf8(str);
  CFRelease(str);
  return res;
}

static uint32_t CountOutputChannels(AudioObjectID dev) {
  AudioObjectPropertyAddress addr{kAudioDevicePropertyStreamConfiguration, kAudioDevicePropertyScopeOutput, kAudioObjectPropertyElementMain};
  UInt32 size = 0;
  if (AudioObjectGetPropertyDataSize(dev, &addr, 0, nullptr, &size) != noErr || size == 0) return 0;
  std::vector<uint8_t> buf(size);
  auto* abl = reinterpret_cast<AudioBufferList*>(buf.data());
  if (AudioObjectGetPropertyData(dev, &addr, 0, nullptr, &size, abl) != noErr) return 0;
  uint32_t ch = 0;
  for (UInt32 i = 0; i < abl->mNumberBuffers; ++i) ch += abl->mBuffers[i].mNumberChannels;
  return ch;
}

static void DescribeTransport(UInt32 transport, std::string& enumerator, std::string& kind, bool& isExternal) {
  switch (transport) {
    case kAudioDeviceTransportTypeUSB:
      enumerator = "USB";
      kind = "dac";
      isExternal = true;
      break;
    case kAudioDeviceTransportTypeFireWire:
    case kAudioDeviceTransportTypeThunderbolt:
      enumerator = "Thunderbolt";
      kind = "dac";
      isExternal = true;
      break;
    case kAudioDeviceTransportTypeHDMI:
    case kAudioDeviceTransportTypeDisplayPort:
      enumerator = "DisplayPort";
      kind = "hdmi";
      isExternal = true;
      break;
    case kAudioDeviceTransportTypeBluetooth:
    case kAudioDeviceTransportTypeBluetoothLE:
    case kAudioDeviceTransportTypeAirPlay:
      enumerator = "Bluetooth";
      kind = "headphones";
      isExternal = false;
      break;
    case kAudioDeviceTransportTypeBuiltIn:
      enumerator = "BuiltIn";
      kind = "speakers";
      isExternal = false;
      break;
    default:
      enumerator = "CoreAudio";
      kind = "speakers";
      isExternal = false;
      break;
  }
}

static std::vector<ExclusiveDeviceInfo> EnumerateOutputDevices() {
  std::vector<ExclusiveDeviceInfo> result;

  AudioDeviceID defaultOut = kAudioObjectUnknown;
  {
    AudioObjectPropertyAddress addr{kAudioHardwarePropertyDefaultOutputDevice, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    UInt32 size = sizeof(defaultOut);
    AudioObjectGetPropertyData(kAudioObjectSystemObject, &addr, 0, nullptr, &size, &defaultOut);
  }

  AudioObjectPropertyAddress devsAddr{kAudioHardwarePropertyDevices, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
  UInt32 size = 0;
  if (AudioObjectGetPropertyDataSize(kAudioObjectSystemObject, &devsAddr, 0, nullptr, &size) != noErr || size == 0) return result;
  std::vector<AudioDeviceID> ids(size / sizeof(AudioDeviceID));
  if (AudioObjectGetPropertyData(kAudioObjectSystemObject, &devsAddr, 0, nullptr, &size, ids.data()) != noErr) return result;

  for (AudioDeviceID dev : ids) {
    uint32_t outCh = CountOutputChannels(dev);
    if (outCh == 0) continue;

    std::string uid = GetDeviceStringProp(dev, kAudioDevicePropertyDeviceUID, kAudioObjectPropertyScopeGlobal);
    std::string name = GetDeviceStringProp(dev, kAudioObjectPropertyName, kAudioObjectPropertyScopeGlobal);
    if (uid.empty() || name.empty()) continue;

    UInt32 transport = 0;
    UInt32 tSize = sizeof(transport);
    AudioObjectPropertyAddress tAddr{kAudioDevicePropertyTransportType, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    AudioObjectGetPropertyData(dev, &tAddr, 0, nullptr, &tSize, &transport);

    ExclusiveDeviceInfo info;
    info.audioDeviceId = dev;
    info.id = uid;
    info.name = name;
    info.isDefault = (dev == defaultOut);
    info.defaultChannels = outCh;
    DescribeTransport(transport, info.enumerator, info.kind, info.isExternal);

    // Check analog headphone jack on Built-In output devices.
    if (!info.isExternal && transport == kAudioDeviceTransportTypeBuiltIn) {
      UInt32 dataSource = 0;
      UInt32 dsSize = sizeof(dataSource);
      AudioObjectPropertyAddress dsAddr{kAudioDevicePropertyDataSource, kAudioDevicePropertyScopeOutput, kAudioObjectPropertyElementMain};
      if (AudioObjectGetPropertyData(dev, &dsAddr, 0, nullptr, &dsSize, &dataSource) == noErr && dataSource == 'hdpn') {
        info.kind = "headphones";
        info.isExternal = true;
      }
    }

    Float64 rate = 44100.0;
    UInt32 rSize = sizeof(rate);
    AudioObjectPropertyAddress rAddr{kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    if (AudioObjectGetPropertyData(dev, &rAddr, 0, nullptr, &rSize, &rate) == noErr && rate > 0) {
      info.defaultSampleRateHz = static_cast<uint32_t>(std::llround(rate));
    }

    AudioStreamBasicDescription fmt{};
    UInt32 fSize = sizeof(fmt);
    AudioObjectPropertyAddress fAddr{kAudioDevicePropertyStreamFormat, kAudioDevicePropertyScopeOutput, kAudioObjectPropertyElementMain};
    if (AudioObjectGetPropertyData(dev, &fAddr, 0, nullptr, &fSize, &fmt) == noErr && fmt.mBitsPerChannel > 0) {
      info.defaultBitDepth = static_cast<uint32_t>(fmt.mBitsPerChannel);
    }

    result.push_back(std::move(info));
  }
  return result;
}

struct MemoryReaderState {
  std::vector<uint8_t> data;
};

static OSStatus MemReadProc(void* clientData, SInt64 inPosition, UInt32 requestCount, void* buffer, UInt32* actualCount) {
  auto* st = static_cast<MemoryReaderState*>(clientData);
  if (!st || inPosition < 0) return kAudioFilePositionError;
  const size_t pos = static_cast<size_t>(inPosition);
  if (pos >= st->data.size()) {
    *actualCount = 0;
    return kAudioFileEndOfFileError;
  }
  const size_t avail = std::min<size_t>(requestCount, st->data.size() - pos);
  std::memcpy(buffer, st->data.data() + pos, avail);
  *actualCount = static_cast<UInt32>(avail);
  return avail < requestCount ? kAudioFileEndOfFileError : noErr;
}

static SInt64 MemGetSizeProc(void* clientData) {
  auto* st = static_cast<MemoryReaderState*>(clientData);
  return st ? static_cast<SInt64>(st->data.size()) : 0;
}

class CoreAudioExclusiveSession {
 public:
  CoreAudioExclusiveSession() : ring_(4 * 1024 * 1024) {}
  ~CoreAudioExclusiveSession() { stop(); }

  bool start(const std::string& path,
             std::vector<uint8_t> memBytes,
             const std::string& requestedDeviceId,
             double startSec,
             bool startPaused,
             std::string& outError) {
    stop();
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMu_);

    stopRequested_.store(false, std::memory_order_release);
    paused_.store(startPaused, std::memory_order_release);
    ended_.store(false, std::memory_order_release);
    deviceLost_.store(false, std::memory_order_release);
    framesRendered_.store(0, std::memory_order_release);
    seekPending_.store(false, std::memory_order_release);
    seekTargetSec_ = 0.0;
    ring_.clear();

    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_ = ExclusiveStateSnapshot{};
      meta_.paused = startPaused;
    }

    if (!openDecoderAndAudio(path, std::move(memBytes), requestedDeviceId, startSec, outError)) {
      cleanupResources();
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.error = outError;
      meta_.active = false;
      return false;
    }

    active_.store(true, std::memory_order_release);
    decoderThread_ = std::thread(&CoreAudioExclusiveSession::decoderLoop, this);

    // Wait briefly so initial PCM frames are buffered before hardware render begins.
    const size_t pcmFrameBytes = static_cast<size_t>(channels_) * containerBytes_;
    const size_t minPrefill = std::min<size_t>(pcmFrameBytes * bufferFrames_ * 2, pcmFrameBytes * sampleRateHz_ / 4);
    for (int i = 0; i < 80 && !stopRequested_.load(std::memory_order_relaxed); ++i) {
      if (ring_.availableRead() >= minPrefill || ring_.isDrainedAndEof()) break;
      std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }

    OSStatus startSt = AudioOutputUnitStart(outputUnit_);
    if (startSt != noErr) {
      outError = "Failed starting Core Audio HAL output unit (" + std::to_string(static_cast<int>(startSt)) + ")";
      cleanupResources();
      active_.store(false, std::memory_order_release);
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.active = false;
      meta_.error = outError;
      return false;
    }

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
    ended_.store(false, std::memory_order_release);
  }

  void stop() {
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMu_);
    stopRequested_.store(true, std::memory_order_release);
    ring_.wakeAll();
    if (outputUnit_) {
      AudioOutputUnitStop(outputUnit_);
    }
    if (decoderThread_.joinable()) {
      decoderThread_.join();
    }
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
      const uint64_t delay = static_cast<uint64_t>(bufferFrames_ + devLatencyFrames_);
      const uint64_t audible = (!s.paused && rendered > delay) ? (rendered - delay) : rendered;
      double sec = static_cast<double>(audible) / static_cast<double>(s.outputSampleRateHz);
      if (s.durationSec > 0.0) sec = std::min(sec, s.durationSec);
      s.currentTimeSec = sec;
    }
    return s;
  }

 private:
  static OSStatus DeviceAliveCallback(AudioObjectID, UInt32, const AudioObjectPropertyAddress*, void* clientData) {
    auto* self = static_cast<CoreAudioExclusiveSession*>(clientData);
    if (self) self->deviceLost_.store(true, std::memory_order_relaxed);
    return noErr;
  }

  static OSStatus RenderCallback(void* inRefCon,
                                 AudioUnitRenderActionFlags* ioActionFlags,
                                 const AudioTimeStamp*,
                                 UInt32,
                                 UInt32 inNumberFrames,
                                 AudioBufferList* ioData) {
    auto* self = static_cast<CoreAudioExclusiveSession*>(inRefCon);
    if (!self || !ioData || ioData->mNumberBuffers == 0) return noErr;
    uint8_t* dst = static_cast<uint8_t*>(ioData->mBuffers[0].mData);
    const size_t bytesNeeded = static_cast<size_t>(inNumberFrames) * self->channels_ * self->containerBytes_;
    if (!dst || bytesNeeded == 0) return noErr;

    if (self->stopRequested_.load(std::memory_order_acquire) ||
        self->paused_.load(std::memory_order_relaxed) ||
        self->seekPending_.load(std::memory_order_relaxed)) {
      std::memset(dst, 0, bytesNeeded);
      *ioActionFlags |= kAudioUnitRenderAction_OutputIsSilence;
      return noErr;
    }

    const size_t got = self->ring_.read(dst, bytesNeeded);
    const size_t frameBytes = static_cast<size_t>(self->channels_) * self->containerBytes_;
    const uint32_t gotFrames = frameBytes > 0 ? static_cast<uint32_t>(got / frameBytes) : 0;
    if (got < bytesNeeded) {
      std::memset(dst + got, 0, bytesNeeded - got);
    }
    if (gotFrames == 0) {
      if (self->ring_.isDrainedAndEof()) {
        self->ended_.store(true, std::memory_order_relaxed);
      }
      *ioActionFlags |= kAudioUnitRenderAction_OutputIsSilence;
    } else {
      self->framesRendered_.fetch_add(gotFrames, std::memory_order_relaxed);
    }
    return noErr;
  }

  bool openDecoderAndAudio(const std::string& path,
                           std::vector<uint8_t> memBytes,
                           const std::string& requestedDeviceId,
                           double startSec,
                           std::string& outError) {
    if (memBytes.empty() && path.empty()) {
      outError = "No audio file or buffer provided";
      return false;
    }

    // 1. Open source audio via Apple AudioToolbox ExtAudioFile (decodes FLAC, ALAC, AAC, WAV, AIFF).
    if (!memBytes.empty()) {
      memReader_ = std::make_unique<MemoryReaderState>();
      memReader_->data = std::move(memBytes);
      OSStatus afSt = AudioFileOpenWithCallbacks(memReader_.get(), MemReadProc, nullptr, MemGetSizeProc, nullptr, 0, &memAudioFile_);
      if (afSt != noErr || !memAudioFile_) {
        outError = "Core Audio could not parse audio stream (" + std::to_string(static_cast<int>(afSt)) + ")";
        return false;
      }
      OSStatus extSt = ExtAudioFileWrapAudioFileID(memAudioFile_, false, &extFile_);
      if (extSt != noErr || !extFile_) {
        outError = "ExtAudioFile wrap failed (" + std::to_string(static_cast<int>(extSt)) + ")";
        return false;
      }
    } else {
      CFURLRef url = CFURLCreateFromFileSystemRepresentation(
          kCFAllocatorDefault, reinterpret_cast<const UInt8*>(path.c_str()), static_cast<CFIndex>(path.size()), false);
      if (!url) {
        outError = "Invalid file path";
        return false;
      }
      OSStatus extSt = ExtAudioFileOpenURL(url, &extFile_);
      CFRelease(url);
      if (extSt != noErr || !extFile_) {
        outError = "Core Audio could not open media (" + std::to_string(static_cast<int>(extSt)) + ")";
        return false;
      }
    }

    AudioStreamBasicDescription fileFmt{};
    UInt32 propSize = sizeof(fileFmt);
    if (ExtAudioFileGetProperty(extFile_, kExtAudioFileProperty_FileDataFormat, &propSize, &fileFmt) != noErr) {
      outError = "Failed reading source audio format";
      return false;
    }

    const uint32_t srcRate = fileFmt.mSampleRate > 0 ? static_cast<uint32_t>(std::llround(fileFmt.mSampleRate)) : 44100;
    const uint32_t srcChannels = std::max<uint32_t>(1, fileFmt.mChannelsPerFrame);
    const uint32_t srcBits = fileFmt.mBitsPerChannel > 0 ? fileFmt.mBitsPerChannel : 16;

    // Preserve native 16-bit integer directly; deliver 24/32-bit in 32-bit packed signed integer container.
    const uint32_t outBits = srcBits <= 16 ? 16 : 32;
    const uint32_t validBits = srcBits <= 16 ? 16 : std::min<uint32_t>(32, std::max<uint32_t>(24, srcBits));

    // 2. Locate target macOS AudioDeviceID.
    auto devices = EnumerateOutputDevices();
    if (devices.empty()) {
      outError = "No active macOS Core Audio output devices found";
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
        outError = "Selected external audio device is not connected";
        return false;
      }
    } else {
      for (const auto& d : devices) {
        if (d.isDefault) {
          chosen = &d;
          break;
        }
      }
      if (!chosen) chosen = &devices[0];
    }

    deviceId_ = chosen->audioDeviceId;

    // 3. Engage Core Audio Hog Mode (exclusive ownership) and switch DAC nominal clock to track sample rate.
    pid_t hogPid = getpid();
    AudioObjectPropertyAddress hogAddr{kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    Boolean settable = false;
    if (AudioObjectIsPropertySettable(deviceId_, &hogAddr, &settable) == noErr && settable) {
      if (AudioObjectSetPropertyData(deviceId_, &hogAddr, 0, nullptr, sizeof(hogPid), &hogPid) == noErr) {
        hogAcquired_ = true;
      }
    }

    Float64 chosenRate = static_cast<Float64>(srcRate);
    AudioObjectPropertyAddress availAddr{kAudioDevicePropertyAvailableNominalSampleRates, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    UInt32 rangesSize = 0;
    if (AudioObjectGetPropertyDataSize(deviceId_, &availAddr, 0, nullptr, &rangesSize) == noErr && rangesSize >= sizeof(AudioValueRange)) {
      std::vector<AudioValueRange> ranges(rangesSize / sizeof(AudioValueRange));
      if (AudioObjectGetPropertyData(deviceId_, &availAddr, 0, nullptr, &rangesSize, ranges.data()) == noErr) {
        Float64 bestRate = chosenRate;
        double bestDiff = 1e12;
        bool exactMatch = false;
        for (const auto& r : ranges) {
          if (chosenRate >= r.mMinimum - 1.0 && chosenRate <= r.mMaximum + 1.0) {
            exactMatch = true;
            bestRate = chosenRate;
            break;
          }
          double dMin = std::abs(r.mMinimum - chosenRate);
          double dMax = std::abs(r.mMaximum - chosenRate);
          if (dMin < bestDiff) { bestDiff = dMin; bestRate = r.mMinimum; }
          if (dMax < bestDiff) { bestDiff = dMax; bestRate = r.mMaximum; }
        }
        if (!exactMatch) chosenRate = bestRate;
      }
    }

    AudioObjectPropertyAddress rateAddr{kAudioDevicePropertyNominalSampleRate, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    AudioObjectSetPropertyData(deviceId_, &rateAddr, 0, nullptr, sizeof(chosenRate), &chosenRate);

    Float64 actualRate = chosenRate;
    UInt32 rSize = sizeof(actualRate);
    AudioObjectGetPropertyData(deviceId_, &rateAddr, 0, nullptr, &rSize, &actualRate);

    sampleRateHz_ = static_cast<uint32_t>(std::llround(actualRate));
    channels_ = srcChannels;
    containerBytes_ = outBits / 8;

    // 4. Configure ExtAudioFile client format (Integer PCM at locked hardware sample rate).
    AudioStreamBasicDescription clientFmt{};
    clientFmt.mSampleRate = actualRate;
    clientFmt.mFormatID = kAudioFormatLinearPCM;
    clientFmt.mFormatFlags = kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked;
    clientFmt.mFramesPerPacket = 1;
    clientFmt.mChannelsPerFrame = channels_;
    clientFmt.mBitsPerChannel = outBits;
    clientFmt.mBytesPerFrame = channels_ * containerBytes_;
    clientFmt.mBytesPerPacket = clientFmt.mBytesPerFrame;

    if (ExtAudioFileSetProperty(extFile_, kExtAudioFileProperty_ClientDataFormat, sizeof(clientFmt), &clientFmt) != noErr) {
      outError = "Failed configuring Core Audio integer decoder format";
      return false;
    }

    SInt64 totalFrames = 0;
    UInt32 lenSize = sizeof(totalFrames);
    double durationSec = 0.0;
    if (ExtAudioFileGetProperty(extFile_, kExtAudioFileProperty_FileLengthFrames, &lenSize, &totalFrames) == noErr && totalFrames > 0) {
      durationSec = static_cast<double>(totalFrames) / static_cast<double>(srcRate);
    }

    if (startSec > 0.02) {
      SInt64 seekFrame = static_cast<SInt64>(std::llround(startSec * static_cast<double>(srcRate)));
      ExtAudioFileSeek(extFile_, seekFrame);
      framesRendered_.store(static_cast<uint64_t>(std::llround(startSec * static_cast<double>(sampleRateHz_))), std::memory_order_relaxed);
    }

    // 5. Open Core Audio HAL Output AudioUnit pointing directly to hardware DAC.
    AudioComponentDescription desc{};
    desc.componentType = kAudioUnitType_Output;
    desc.componentSubType = kAudioUnitSubType_HALOutput;
    desc.componentManufacturer = kAudioUnitManufacturer_Apple;
    AudioComponent comp = AudioComponentFindNext(nullptr, &desc);
    if (!comp || AudioComponentInstanceNew(comp, &outputUnit_) != noErr || !outputUnit_) {
      outError = "Failed creating Core Audio HAL Output component";
      return false;
    }

    UInt32 enableOut = 1;
    UInt32 disableIn = 0;
    AudioUnitSetProperty(outputUnit_, kAudioOutputUnitProperty_EnableIO, kAudioUnitScope_Output, 0, &enableOut, sizeof(enableOut));
    AudioUnitSetProperty(outputUnit_, kAudioOutputUnitProperty_EnableIO, kAudioUnitScope_Input, 1, &disableIn, sizeof(disableIn));
    if (AudioUnitSetProperty(outputUnit_, kAudioOutputUnitProperty_CurrentDevice, kAudioUnitScope_Global, 0, &deviceId_, sizeof(deviceId_)) != noErr) {
      outError = "Failed binding Core Audio device to HAL output";
      return false;
    }

    if (AudioUnitSetProperty(outputUnit_, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, 0, &clientFmt, sizeof(clientFmt)) != noErr) {
      outError = "Failed setting hardware integer PCM format on DAC";
      return false;
    }

    AURenderCallbackStruct cb{RenderCallback, this};
    if (AudioUnitSetProperty(outputUnit_, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, 0, &cb, sizeof(cb)) != noErr) {
      outError = "Failed setting Core Audio render callback";
      return false;
    }

    if (AudioUnitInitialize(outputUnit_) != noErr) {
      outError = "Failed initializing Core Audio HAL unit";
      return false;
    }

    UInt32 bufFrames = 512;
    UInt32 bfSize = sizeof(bufFrames);
    AudioObjectPropertyAddress bfAddr{kAudioDevicePropertyBufferFrameSize, kAudioDevicePropertyScopeOutput, kAudioObjectPropertyElementMain};
    AudioObjectGetPropertyData(deviceId_, &bfAddr, 0, nullptr, &bfSize, &bufFrames);
    bufferFrames_ = bufFrames;

    UInt32 devLat = 0;
    UInt32 dlSize = sizeof(devLat);
    AudioObjectPropertyAddress dlAddr{kAudioDevicePropertyLatency, kAudioDevicePropertyScopeOutput, kAudioObjectPropertyElementMain};
    AudioObjectGetPropertyData(deviceId_, &dlAddr, 0, nullptr, &dlSize, &devLat);
    devLatencyFrames_ = devLat;
    double latencyMs = (static_cast<double>(bufFrames + devLat) / static_cast<double>(sampleRateHz_)) * 1000.0;

    AudioObjectPropertyAddress aliveAddr{kAudioDevicePropertyDeviceIsAlive, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
    if (AudioObjectAddPropertyListener(deviceId_, &aliveAddr, DeviceAliveCallback, this) == noErr) {
      aliveListenerAttached_ = true;
    }

    {
      std::lock_guard<std::mutex> lk(metaMu_);
      meta_.active = true;
      meta_.deviceId = chosen->id;
      meta_.deviceName = chosen->name;
      meta_.durationSec = durationSec;
      meta_.sourceSampleRateHz = srcRate;
      meta_.sourceBitDepth = validBits;
      meta_.sourceChannels = channels_;
      meta_.outputSampleRateHz = sampleRateHz_;
      meta_.outputBitDepth = validBits;
      meta_.outputContainerBits = outBits;
      meta_.bufferFrames = bufferFrames_;
      meta_.latencyMs = latencyMs;
    }
    return true;
  }

  void decoderLoop() {
    const UInt32 chunkFrames = 4096;
    const size_t frameBytes = static_cast<size_t>(channels_) * containerBytes_;
    std::vector<uint8_t> pcm(chunkFrames * frameBytes);

    while (!stopRequested_.load(std::memory_order_acquire)) {
      if (seekPending_.load(std::memory_order_acquire)) {
        double target = 0.0;
        {
          std::lock_guard<std::mutex> lk(seekMu_);
          target = seekTargetSec_;
          seekPending_.store(false, std::memory_order_release);
        }
        ring_.clear();
        AudioStreamBasicDescription fileFmt{};
        UInt32 fs = sizeof(fileFmt);
        double srcRate = static_cast<double>(sampleRateHz_);
        if (ExtAudioFileGetProperty(extFile_, kExtAudioFileProperty_FileDataFormat, &fs, &fileFmt) == noErr && fileFmt.mSampleRate > 0) {
          srcRate = fileFmt.mSampleRate;
        }
        SInt64 frame = static_cast<SInt64>(std::llround(target * srcRate));
        ExtAudioFileSeek(extFile_, frame);
        framesRendered_.store(static_cast<uint64_t>(std::llround(target * static_cast<double>(sampleRateHz_))), std::memory_order_relaxed);
      }

      if (ring_.isDrainedAndEof()) {
        std::this_thread::sleep_for(std::chrono::milliseconds(15));
        continue;
      }

      AudioBufferList abl{};
      abl.mNumberBuffers = 1;
      abl.mBuffers[0].mNumberChannels = channels_;
      abl.mBuffers[0].mDataByteSize = static_cast<UInt32>(pcm.size());
      abl.mBuffers[0].mData = pcm.data();

      UInt32 framesRead = chunkFrames;
      OSStatus st = ExtAudioFileRead(extFile_, &framesRead, &abl);
      if (st != noErr || framesRead == 0) {
        ring_.markEof(true);
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        continue;
      }

      ring_.write(pcm.data(), static_cast<size_t>(framesRead) * frameBytes, stopRequested_, seekPending_);
    }
  }

  void cleanupResources() {
    if (aliveListenerAttached_ && deviceId_ != kAudioObjectUnknown) {
      AudioObjectPropertyAddress aliveAddr{kAudioDevicePropertyDeviceIsAlive, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
      AudioObjectRemovePropertyListener(deviceId_, &aliveAddr, DeviceAliveCallback, this);
      aliveListenerAttached_ = false;
    }
    if (outputUnit_) {
      AudioOutputUnitStop(outputUnit_);
      AudioUnitUninitialize(outputUnit_);
      AudioComponentInstanceDispose(outputUnit_);
      outputUnit_ = nullptr;
    }
    if (hogAcquired_ && deviceId_ != kAudioObjectUnknown) {
      pid_t releasePid = -1;
      AudioObjectPropertyAddress hogAddr{kAudioDevicePropertyHogMode, kAudioObjectPropertyScopeGlobal, kAudioObjectPropertyElementMain};
      AudioObjectSetPropertyData(deviceId_, &hogAddr, 0, nullptr, sizeof(releasePid), &releasePid);
      hogAcquired_ = false;
    }
    deviceId_ = kAudioObjectUnknown;
    if (extFile_) {
      ExtAudioFileDispose(extFile_);
      extFile_ = nullptr;
    }
    if (memAudioFile_) {
      AudioFileClose(memAudioFile_);
      memAudioFile_ = nullptr;
    }
    memReader_.reset();
  }

  mutable std::mutex metaMu_;
  std::mutex lifecycleMu_;
  std::mutex seekMu_;
  ExclusiveStateSnapshot meta_;
  PcmRingBuffer ring_;

  ExtAudioFileRef extFile_ = nullptr;
  AudioFileID memAudioFile_ = nullptr;
  std::unique_ptr<MemoryReaderState> memReader_;
  AudioDeviceID deviceId_ = kAudioObjectUnknown;
  AudioUnit outputUnit_ = nullptr;
  bool hogAcquired_ = false;
  bool aliveListenerAttached_ = false;

  uint32_t sampleRateHz_ = 44100;
  uint32_t channels_ = 2;
  uint32_t containerBytes_ = 4;
  uint32_t bufferFrames_ = 512;
  uint32_t devLatencyFrames_ = 0;

  std::thread decoderThread_;
  std::atomic<bool> active_{false};
  std::atomic<bool> stopRequested_{false};
  std::atomic<bool> paused_{false};
  std::atomic<bool> ended_{false};
  std::atomic<bool> deviceLost_{false};
  std::atomic<uint64_t> framesRendered_{0};
  double seekTargetSec_ = 0.0;
  std::atomic<bool> seekPending_{false};
};

CoreAudioExclusiveSession g_session;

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
  napi_value name = MakeString(env, "coreaudio_start");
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
  napi_value name = MakeString(env, "coreaudio_stop");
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

NAPI_MODULE(coreaudio_exclusive, Init)
