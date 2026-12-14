import CoreAudio
import Foundation

struct AudioStatus: Codable {
  let supported: Bool
  let deviceId: UInt32
  let deviceName: String
  let nominalSampleRateHz: Double
  let supportedSampleRates: [Double]
  let hogPid: Int32
  let isExclusiveByUs: Bool
  let volume: Double?
  let error: String?
}

struct Command: Codable {
  let id: Int?
  let cmd: String
  let hz: Double?
  let enabled: Bool?
  let pid: Int32?
  let volume: Double?
}

struct Response: Codable {
  let id: Int?
  let ok: Bool
  let status: AudioStatus
}

private var originalSampleRates: [AudioDeviceID: Double] = [:]
private var hoggedDeviceId: AudioDeviceID?
private var ourHogPid: pid_t?

private func defaultOutputDevice() -> AudioDeviceID {
  var deviceId = AudioDeviceID(kAudioObjectUnknown)
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioHardwarePropertyDefaultOutputDevice,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  var size = UInt32(MemoryLayout<AudioDeviceID>.size)
  let status = AudioObjectGetPropertyData(
    AudioObjectID(kAudioObjectSystemObject),
    &address,
    0,
    nil,
    &size,
    &deviceId
  )
  return status == noErr ? deviceId : AudioDeviceID(kAudioObjectUnknown)
}

private func getDeviceName(_ deviceId: AudioDeviceID) -> String {
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioObjectPropertyName,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  var name: CFString = "" as CFString
  var size = UInt32(MemoryLayout<CFString>.size)
  let status = withUnsafeMutablePointer(to: &name) { ptr in
    AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, ptr)
  }
  return status == noErr ? (name as String) : "Default Output"
}

private func getNominalSampleRate(_ deviceId: AudioDeviceID) -> Double {
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioDevicePropertyNominalSampleRate,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  var rate: Float64 = 0
  var size = UInt32(MemoryLayout<Float64>.size)
  let status = AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, &rate)
  return status == noErr ? rate : 0
}

private func getAvailableSampleRates(_ deviceId: AudioDeviceID) -> [Double] {
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioDevicePropertyAvailableNominalSampleRates,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  var size: UInt32 = 0
  guard AudioObjectGetPropertyDataSize(deviceId, &address, 0, nil, &size) == noErr, size > 0 else {
    return []
  }
  let count = Int(size) / MemoryLayout<AudioValueRange>.size
  var ranges = [AudioValueRange](repeating: AudioValueRange(), count: count)
  let status = AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, &ranges)
  guard status == noErr else { return [] }

  var rates = Set<Double>()
  let commonRates: [Double] = [44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000]
  for range in ranges {
    if abs(range.mMinimum - range.mMaximum) < 1.0 {
      rates.insert(range.mMinimum)
    } else {
      for r in commonRates where r >= range.mMinimum && r <= range.mMaximum {
        rates.insert(r)
      }
    }
  }
  return rates.sorted()
}

private func getHogMode(_ deviceId: AudioDeviceID) -> Int32 {
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioDevicePropertyHogMode,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  guard AudioObjectHasProperty(deviceId, &address) else { return -1 }
  var pid: pid_t = -1
  var size = UInt32(MemoryLayout<pid_t>.size)
  let status = AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, &pid)
  return status == noErr ? Int32(pid) : -1
}

private func setHogMode(_ deviceId: AudioDeviceID, enabled: Bool, targetPid: Int32? = nil) -> OSStatus {
  if let prevDev = hoggedDeviceId, prevDev != deviceId {
    _ = releaseHogMode(prevDev)
    hoggedDeviceId = nil
    ourHogPid = nil
  }
  if !enabled {
    return releaseHogMode(deviceId)
  }
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioDevicePropertyHogMode,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  guard AudioObjectHasProperty(deviceId, &address) else {
    return OSStatus(kAudioHardwareUnknownPropertyError)
  }
  var isSettable: DarwinBoolean = false
  guard AudioObjectIsPropertySettable(deviceId, &address, &isSettable) == noErr, isSettable.boolValue else {
    return OSStatus(kAudioHardwareUnsupportedOperationError)
  }
  let ownerPid: pid_t = (targetPid != nil && targetPid! > 0) ? pid_t(targetPid!) : getpid()
  var pid: pid_t = ownerPid
  let size = UInt32(MemoryLayout<pid_t>.size)
  let status = AudioObjectSetPropertyData(deviceId, &address, 0, nil, size, &pid)
  if status == noErr {
    hoggedDeviceId = deviceId
    ourHogPid = ownerPid
  }
  return status
}

private func releaseHogMode(_ deviceId: AudioDeviceID) -> OSStatus {
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioDevicePropertyHogMode,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  guard AudioObjectHasProperty(deviceId, &address) else {
    return noErr
  }
  var isSettable: DarwinBoolean = false
  guard AudioObjectIsPropertySettable(deviceId, &address, &isSettable) == noErr, isSettable.boolValue else {
    return OSStatus(kAudioHardwareUnsupportedOperationError)
  }
  var pid: pid_t = -1
  let size = UInt32(MemoryLayout<pid_t>.size)
  let status = AudioObjectSetPropertyData(deviceId, &address, 0, nil, size, &pid)
  if hoggedDeviceId == deviceId {
    hoggedDeviceId = nil
    ourHogPid = nil
  }
  return status
}

private func getVolume(_ deviceId: AudioDeviceID) -> Double? {
  let channels: [UInt32] = [0, 1, 2]
  for ch in channels {
    var address = AudioObjectPropertyAddress(
      mSelector: kAudioDevicePropertyVolumeScalar,
      mScope: kAudioDevicePropertyScopeOutput,
      mElement: ch
    )
    if AudioObjectHasProperty(deviceId, &address) {
      var vol: Float32 = 0
      var size = UInt32(MemoryLayout<Float32>.size)
      if AudioObjectGetPropertyData(deviceId, &address, 0, nil, &size, &vol) == noErr {
        return Double(vol)
      }
    }
  }
  return nil
}

private func setVolume(_ deviceId: AudioDeviceID, volume: Double) -> OSStatus {
  let clamped = Float32(max(0.0, min(1.0, volume)))
  var anySet = false
  var lastErr: OSStatus = OSStatus(kAudioHardwareUnsupportedOperationError)
  for ch in [UInt32(0), UInt32(1), UInt32(2)] {
    var address = AudioObjectPropertyAddress(
      mSelector: kAudioDevicePropertyVolumeScalar,
      mScope: kAudioDevicePropertyScopeOutput,
      mElement: ch
    )
    if AudioObjectHasProperty(deviceId, &address) {
      var isSettable: DarwinBoolean = false
      if AudioObjectIsPropertySettable(deviceId, &address, &isSettable) == noErr, isSettable.boolValue {
        var val = clamped
        let status = AudioObjectSetPropertyData(deviceId, &address, 0, nil, UInt32(MemoryLayout<Float32>.size), &val)
        if status == noErr {
          anySet = true
        } else {
          lastErr = status
        }
      }
    }
  }
  return anySet ? noErr : lastErr
}

private func pickTargetSampleRate(requestedHz: Double, supported: [Double]) -> Double {
  if supported.isEmpty { return requestedHz }
  if let exact = supported.first(where: { abs($0 - requestedHz) < 1.0 }) {
    return exact
  }
  // Prefer integer multiples (e.g. 44.1k -> 88.2k/176.4k, 48k -> 96k/192k) to avoid fractional SRC.
  let multiples = supported.filter { $0 > requestedHz && abs(($0 / requestedHz).rounded() - ($0 / requestedHz)) < 0.001 }
  if let bestMultiple = multiples.min() {
    return bestMultiple
  }
  return supported.min(by: { abs($0 - requestedHz) < abs($1 - requestedHz) }) ?? requestedHz
}

private func setNominalSampleRate(_ deviceId: AudioDeviceID, hz: Double) -> OSStatus {
  var address = AudioObjectPropertyAddress(
    mSelector: kAudioDevicePropertyNominalSampleRate,
    mScope: kAudioObjectPropertyScopeGlobal,
    mElement: kAudioObjectPropertyElementMain
  )
  var isSettable: DarwinBoolean = false
  guard AudioObjectIsPropertySettable(deviceId, &address, &isSettable) == noErr, isSettable.boolValue else {
    return OSStatus(kAudioHardwareUnsupportedOperationError)
  }
  if originalSampleRates[deviceId] == nil {
    let currentRate = getNominalSampleRate(deviceId)
    if currentRate > 0 {
      originalSampleRates[deviceId] = currentRate
    }
  }
  var rate = Float64(hz)
  let status = AudioObjectSetPropertyData(deviceId, &address, 0, nil, UInt32(MemoryLayout<Float64>.size), &rate)
  if status == noErr {
    // Allow CoreAudio HAL a brief moment to settle the clock.
    Thread.sleep(forTimeInterval: 0.04)
  }
  return status
}

private func buildStatus(error: String? = nil) -> AudioStatus {
  let deviceId = defaultOutputDevice()
  guard deviceId != AudioDeviceID(kAudioObjectUnknown) else {
    return AudioStatus(
      supported: false,
      deviceId: 0,
      deviceName: "No Output Device",
      nominalSampleRateHz: 0,
      supportedSampleRates: [],
      hogPid: -1,
      isExclusiveByUs: false,
      volume: nil,
      error: error ?? "No default output device found"
    )
  }
  let hogPid = getHogMode(deviceId)
  let isOurs = hogPid > 0 && (hogPid == Int32(getpid()) || (ourHogPid != nil && hogPid == Int32(ourHogPid!)))
  return AudioStatus(
    supported: true,
    deviceId: deviceId,
    deviceName: getDeviceName(deviceId),
    nominalSampleRateHz: getNominalSampleRate(deviceId),
    supportedSampleRates: getAvailableSampleRates(deviceId),
    hogPid: hogPid,
    isExclusiveByUs: isOurs,
    volume: getVolume(deviceId),
    error: error
  )
}

private func handleCommand(_ cmd: Command) -> Response {
  let deviceId = defaultOutputDevice()
  guard deviceId != AudioDeviceID(kAudioObjectUnknown) else {
    return Response(id: cmd.id, ok: false, status: buildStatus(error: "No default output device"))
  }

  switch cmd.cmd {
  case "status":
    return Response(id: cmd.id, ok: true, status: buildStatus())

  case "setRate":
    guard let requested = cmd.hz, requested > 0 else {
      return Response(id: cmd.id, ok: false, status: buildStatus(error: "Invalid sample rate"))
    }
    let supported = getAvailableSampleRates(deviceId)
    let target = pickTargetSampleRate(requestedHz: requested, supported: supported)
    let current = getNominalSampleRate(deviceId)
    if abs(current - target) < 1.0 {
      return Response(id: cmd.id, ok: true, status: buildStatus())
    }
    let err = setNominalSampleRate(deviceId, hz: target)
    return Response(
      id: cmd.id,
      ok: err == noErr,
      status: buildStatus(error: err == noErr ? nil : "CoreAudio error \(err) setting \(Int(target)) Hz")
    )

  case "setHog":
    let enable = cmd.enabled ?? false
    let err = setHogMode(deviceId, enabled: enable, targetPid: cmd.pid)
    return Response(
      id: cmd.id,
      ok: err == noErr,
      status: buildStatus(error: err == noErr ? nil : "CoreAudio error \(err) toggling exclusive mode")
    )

  case "setVolume":
    guard let vol = cmd.volume else {
      return Response(id: cmd.id, ok: false, status: buildStatus(error: "Missing volume"))
    }
    let err = setVolume(deviceId, volume: vol)
    return Response(
      id: cmd.id,
      ok: err == noErr,
      status: buildStatus(error: err == noErr ? nil : "CoreAudio error \(err) setting volume")
    )

  case "restore":
    if let hogDev = hoggedDeviceId {
      _ = releaseHogMode(hogDev)
    }
    _ = releaseHogMode(deviceId)
    for (origDev, origRate) in originalSampleRates where origRate > 0 {
      _ = setNominalSampleRate(origDev, hz: origRate)
    }
    originalSampleRates.removeAll()
    return Response(id: cmd.id, ok: true, status: buildStatus())

  default:
    return Response(id: cmd.id, ok: false, status: buildStatus(error: "Unknown command: \(cmd.cmd)"))
  }
}

private let encoder: JSONEncoder = {
  let e = JSONEncoder()
  e.outputFormatting = [.withoutEscapingSlashes]
  return e
}()

private func printJSON<T: Encodable>(_ value: T) {
  if let data = try? encoder.encode(value), let str = String(data: data, encoding: .utf8) {
    print(str)
    fflush(stdout)
  }
}

if CommandLine.arguments.contains("--status") {
  printJSON(buildStatus())
  exit(0)
}

if CommandLine.arguments.contains("--daemon") {
  let decoder = JSONDecoder()
  while let line = readLine(strippingNewline: true) {
    let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
    if trimmed.isEmpty { continue }
    guard let data = trimmed.data(using: .utf8),
          let cmd = try? decoder.decode(Command.self, from: data) else {
      printJSON(Response(id: nil, ok: false, status: buildStatus(error: "Malformed JSON command")))
      continue
    }
    let resp = handleCommand(cmd)
    printJSON(resp)
  }
  // Clean up on EOF
  _ = handleCommand(Command(id: nil, cmd: "restore", hz: nil, enabled: nil, pid: nil, volume: nil))
  exit(0)
}

printJSON(buildStatus())
