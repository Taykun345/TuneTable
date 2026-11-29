# TuneTable implementation plan: WiiM output and SMB auto-discovery

Scope: read-only review of `/root/TuneTable`; no files were changed. Both coordinator additions are incorporated: WiiM is autodiscovery-only (no manual IP anywhere), and the original WiiM Mini is a first-class target with per-device capability probing.

**What is and isn't verified.** Everything about the current code is from files I read, with paths and line numbers. Everything about LinkPlay/WiiM device behaviour (ports, mDNS advertisement, command availability, codec support, `project` strings) is from memory, not from a device or current documentation. Phase 0 exists to confirm those before any code depends on them. Each such item is marked "unverified".

---

## 0. Decisions for you

1. **Raw-socket HTTP for LAN devices.** `usesCleartextTraffic="false"` in `app/src/main/AndroidManifest.xml:75` makes OkHttp and `HttpURLConnection` refuse `http://`. UPnP (description XML, SOAP), legacy LinkPlay on port 80 and WS-Discovery metadata are all cleartext HTTP. Network security config cannot whitelist an IP range. I recommend a tiny raw-socket HTTP/1.1 client restricted to private-range addresses, with a unit test in the spirit of `CleartextSourceTest`. This is a deliberate exception to a policy the project tests for, so it needs your sign-off.
2. **`NEARBY_WIFI_DEVICES` is not needed.** `NsdManager`, multicast sockets and unicast LAN sockets do not require it; `WatchInstaller.kt:258-377` already uses `NsdManager` without it. Adding it would cost a runtime prompt for nothing. Only `CHANGE_WIFI_MULTICAST_STATE` and `ACCESS_WIFI_STATE` (both install-time) are needed.
3. **Android 17 local-network permission.** `compileSdk = 37`, `targetSdk = 36` (`app/build.gradle.kts:76,92`). I believe targeting 37 brings a runtime local-network permission (`ACCESS_LOCAL_NETWORK`) that would gate all of this plus the existing Cast, SMB and watch-installer paths. Verify against current docs before any targetSdk bump (unverified).
4. **WiiM Pro/Amp/Ultra already appear as Chromecast targets** through the existing Cast path; the Mini has no Chromecast (from memory). The LinkPlay path is therefore the only route to the Mini, and Pro/Amp/Ultra will show up twice unless de-duplicated by name.

---

# Feature 1: WiiM (LinkPlay) output

## 1.1 Findings in the current code

**There is already a clean remote-output abstraction; WiiM should be a third implementation of it.**

| What | Where |
|---|---|
| `RemoteSpeaker` interface (phone owns the queue and is held paused; receiver owns the clock) | `app/src/main/java/com/darkvoidz/tunetable/playback/cast/RemoteSpeaker.kt:19-55` |
| `Speakers` composite that fans out to all receivers | `RemoteSpeaker.kt:61-87` |
| `CastSink` callbacks (`onRemotePlaybackChanged/RouteChanged/VolumeChanged`) | `playback/cast/CastPlayback.kt:36-45` |
| Chromecast implementation, the reference for load/reconcile/seek-grace/generation logic | `playback/cast/CastPlayback.kt:78-679` |
| Cast discovery and session state (`CastController.State`, `Device`) | `playback/cast/CastController.kt:29-265` |
| Watch implementation, the reference for a status-push receiver with a locally extrapolated clock | `wear/WearBridge.kt:807-1090` |
| Wiring: `castPlayback`, `watchSpeaker`, `Speakers(listOf(castPlayback, watchSpeaker))` | `playback/PlaybackService.kt:828-845` |
| Local player events forwarded to speakers | `PlaybackService.kt:1096, 1155, 1245, 1296` |
| `SessionPlayer` (a `ForwardingPlayer` + `CastSink`) reports the receiver's state/position/duration/volume to MediaSession | `PlaybackService.kt:8895-9300` (play/pause routing 9215-9241, position 9003-9007, device volume 9052-9118, sink callbacks 9130-9190) |
| `StableSessionPlayer` facade the MediaSession actually holds | `playback/StableSessionPlayer.kt:39-290` |
| Listening stats sampled from `speakers.isPlaying` while remote | `PlaybackService.kt:7460-7476` |
| Foreground kept alive for a watch session | `PlaybackService.kt:226, 1479-1488` |

**No DLNA/UPnP/SSDP code exists.** A grep for `MulticastSocket|DatagramSocket|MulticastLock|WifiManager|X509TrustManager` over app/shared/sharedUi/tv/wearos returns nothing. The only `ServerSocket` is `tv/.../TvAuthServer.kt:86`. The only mDNS use is `wear/WatchInstaller.kt:353-378`.

**Stream delivery facts that drive the design:**

- Chromecast is handed the raw resolved URL with no headers: `resolveForCast`, `PlaybackService.kt:2085-2113`. Local files are refused unless a downloaded YouTube id can be re-resolved (2093-2111).
- The app's own fetches need per-client headers (User-Agent, Origin, Referer): `StreamResolver.mediaHeadersFor`, `shared/src/jvmSharedMain/kotlin/com/darkvoidz/tunetable/data/innertube/StreamResolver.kt:599-600`; `PlayerClient.mediaHeaders`, `PlayerClient.kt:38-42`; the factory comment at `PlaybackService.kt:1866-1870`.
- googlevideo throttles unbounded GETs to roughly playback speed; bounded ranges come at line rate: `playback/ChunkedDataSource.kt:16-43`.
- Playback normally picks Opus-in-WebM; an AAC/MP4-only resolve already exists: `StreamResolver.resolveForDownload(videoId, maxKbps, requireM4a)`, `StreamResolver.kt:693-703`, returning a `Stream` with URL and MIME type.
- Sources can return DASH/HLS manifests (Tidal via addons): `playback/StreamContainer.kt:7-44`.
- **The watch already gets audio through a phone-side relay** that opens the service's full data-source chain (resolver, cache, SMB, local files): `WearBridge.attachStreams` at `WearBridge.kt:246-255`, `serveStream` at `377-452`, wired at `PlaybackService.kt:1908`. Cache-key separation for that reader uses `AudioCache.WATCH_READ_PARAM` (`AudioCache.kt:433-437, 1248`). This is the precedent for the WiiM proxy.

**UI and state touchpoints:**

- Output drawer rows: `sharedUi/src/jvmSharedMain/kotlin/com/darkvoidz/tunetable/ui/player/AudioOutputSheet.kt:89-133` (`CastRow` 217-280).
- `PlayerHost.castState` / `CastDialog` / `CastUi`: `sharedUi/.../ui/player/PlayerHost.kt:148-165, 241-248`.
- Android side: `ui/player/AndroidPlayerHost.kt:164-200` (outputs, select), `244-253` (cast state/dialog), `320-352` (`CastAwareVolume`).
- Picker dialog: `ui/components/CastDialog.kt:64-270`, opened from `NowPlayingScreen.kt:1058, 2028, 2047`.
- Scattered "is casting" checks that must also become true for WiiM: `PlaybackService.kt:3534, 8649, 10099`; `MainActivity.kt:1683, 3502`; `ui/components/DacVolumeHud.kt:109`; `AndroidPlayerHost.kt:173, 182, 198`.

**Build facts:** Media3 1.11.0, OkHttp via Ktor 3.5.2, kotlinx-serialization 1.11.0, conscrypt 2.5.3, BouncyCastle 1.85, MockWebServer 5.3.2 for tests (`app/build.gradle.kts:330-347, 396-400, 477-486`). minSdk 26. The `tv` module compiles the phone's sources (`tv/build.gradle.kts:135-142, 520-533`), so new app code also compiles into the TV build.

## 1.2 Approach: direct URL vs phone proxy vs UPnP

| Concern | Direct URL to device | Phone HTTP proxy (recommended) |
|---|---|---|
| Local files, downloads, SMB, WebDAV, cached tracks | Impossible | Works: same chain the watch uses |
| Required headers (UA/Origin/Referer) | Device cannot send them | Phone sends them |
| IP-bound URLs (phone resolved over IPv6, device is IPv4) | Can 403 | Not an issue |
| Long signed URL inside `httpapi.asp?command=setPlayerCmd:play:<url>` | Escaping is fragile | Short clean URL, e.g. `http://<phone>:<port>/s/<token>.m4a` |
| Container/codec control (Mini) | Only by choosing a different upstream | Passthrough, remux or transcode per device |
| googlevideo throttling | Device does unbounded GET | Proxy fetches bounded ranges at line rate |
| Phone asleep or leaving Wi-Fi | Current track finishes | Audio stops when the device buffer drains |
| Battery | Minimal | Phone relays every byte |

**Recommendation: proxy as the only data path in v1.** It is the only option that covers every track type and gives the format control the Mini needs. The cost is that the phone must stay awake and on Wi-Fi; the watch-session foreground precedent already handles the service side.

**Control plane: LinkPlay HTTP API primary, UPnP AVTransport as fallback and later for gapless.** The HTTP API is simpler, gives volume and multiroom, and needs no SOAP. UPnP is used in v1 only as a discovery signal and device-description source. It becomes a control fallback (Phase 6) for devices whose httpapi is unreachable, and the route to gapless via `SetNextAVTransportURI`.

## 1.3 Architecture

```
AudioOutputSheet / CastDialog  -->  WiimController (object: discovery + device state, like CastController)
                                       |  attach()
PlaybackService.speakers = Speakers([castPlayback, watchSpeaker, wiimPlayback])
                                       |
                         WiimPlayback : RemoteSpeaker
                           |-- LinkPlayClient   (httpapi over HTTPS-pinned or raw HTTP)
                           |-- WiimStatusPoller (getPlayerStatus[Ex] -> sink callbacks)
                           `-- WiimStreamProxy  (phone HTTP server -> AudioCache.playbackFactory(...))
net/lan/  shared with SMB discovery: LanNetwork, MulticastLockHolder, NsdBrowser, SsdpClient, SubnetSweeper, LanHttp
```

### New files (all under `app/src/main/java/com/darkvoidz/tunetable/`)

**Shared LAN infrastructure, `net/lan/` (also used by Feature 2):**

| File | Responsibility |
|---|---|
| `LanNetwork.kt` | Finds the active Wi-Fi/Ethernet `Network` via `ConnectivityManager`. Exposes local address, prefix length, broadcast address, gateway, and whether a VPN is the default network. Binds every discovery and control socket to that `Network`, so discovery works with a VPN up. Emits a `networkKey` (gateway + prefix hash) so cached devices are scoped per network without needing SSID or location permission. |
| `MulticastLockHolder.kt` | Ref-counted `WifiManager.MulticastLock`, held only while a scan is running. |
| `NsdBrowser.kt` | `Flow<NsdHit>` wrapper over `NsdManager`. Uses `registerServiceInfoCallback` on API 34+; on older APIs serialises `resolveService` through a queue (concurrent resolves fail there). Returns TXT records. |
| `SsdpClient.kt` | M-SEARCH sender and response/NOTIFY parser on a `MulticastSocket`. Pure parser functions for unit tests. |
| `SubnetSweeper.kt` | Bounded-concurrency TCP connect sweep of the local prefix for given ports. Caps at 1024 hosts: a prefix shorter than /22 is narrowed to the phone's /24 plus the /24s of cached devices. |
| `LanHttp.kt` | Minimal raw-socket HTTP/1.1 GET/POST client. Refuses any address that is not RFC 1918, link-local or ULA. Used for UPnP XML/SOAP, legacy port-80 httpapi and WSD metadata. |
| `PrivateAddress.kt` | The address-range predicate, unit-tested. |

**WiiM, `playback/wiim/`:**

| File | Responsibility |
|---|---|
| `WiimModels.kt` | Data models (below). |
| `WiimDiscovery.kt` | Runs mDNS, SSDP, cached-IP probes and the sweep fallback; merges by device UUID; emits `StateFlow<DiscoveryState>`. |
| `WiimDeviceStore.kt` | Persists known devices (JSON in plain prefs; no secrets). Re-validates on use. |
| `WiimProbe.kt` | Capability detection for one candidate IP (transport ladder + command probes). |
| `LinkPlayClient.kt` | Typed httpapi calls over the transport the probe chose. Hex-decodes metadata fields. |
| `LinkPlayTls.kt` | Per-device OkHttp client: trust-on-first-use certificate pin (SHA-256 of leaf SPKI stored in `WiimDevice`), permissive hostname verifier, private-range addresses only. |
| `WiimController.kt` | `object`, the `CastController` equivalent: `state: StateFlow<State>`, `volume`, `discover(active)`, `connect(uuid)`, `disconnect(resumeHere)`, `attach/detach(WiimPlayback)`. |
| `WiimPlayback.kt` | `RemoteSpeaker` implementation. |
| `WiimStatusPoller.kt` | Polling loop with adaptive interval and local clock extrapolation. |
| `WiimStreamProxy.kt` | Phone-side HTTP server: token → `MediaItem`, Range support, format ladder. |
| `WiimFormats.kt` | Decides passthrough / AAC resolve / remux / transcode for a (track, device capability) pair. |
| `AdtsRemuxer.kt` (Phase 3b) | fMP4 AAC → ADTS, no re-encode, via Media3 extractors. |
| `PcmTranscoder.kt` (Phase 3c) | Decode with `MediaCodec` → WAV (and optionally FLAC) stream, for Opus-only and manifest sources. |
| `UpnpAvTransport.kt` (Phase 6) | SOAP `SetAVTransportURI/Play/Pause/Seek/GetPositionInfo`, `RenderingControl` volume, optional GENA subscribe. |

### Changed files

| File | Change |
|---|---|
| `playback/PlaybackService.kt` | Construct `wiimPlayback` next to `castPlayback` (828-833); add to `Speakers` (845); `WiimController.attach/detach` beside Cast (2027-2028, 8668-8669); extend the foreground hold (1479-1488) to WiiM sessions and add Wi-Fi/wake locks; replace `CastController.state.value.casting \|\| castPlayback.active` with `speakers.active` at 3534 and 10099; disconnect WiiM in `onTaskRemoved` (8649); hand the proxy the same factory as `WearBridge.attachStreams` (1908). |
| `playback/cast/RemoteSpeaker.kt` | No interface change needed. Optionally move `RemoteSpeaker`, `CastSink`, `Speakers` to `playback/remote/` later; not required. |
| `ui/player/AndroidPlayerHost.kt` | Merge WiiM into `castState` (244-249); extend `CastAwareVolume` (320-352), `rememberAudioOutputs` (167-174), `selectAudioOutput` (179-185), `selectWatchOutput` (195-200) for mutual exclusion. |
| `ui/components/CastDialog.kt` | Add a "WiiM and LinkPlay" section, the scanning state, and the troubleshooting panel; make `CastDeviceRow` (153-239) reusable for both kinds. |
| `ui/components/DacVolumeHud.kt:109`, `MainActivity.kt:1683, 3502` | Use a single `RemoteOutputs.active` check (new tiny object combining Cast, watch, WiiM) instead of Cast-only checks. |
| `app/src/main/AndroidManifest.xml` | Permissions (1.7). |
| `app/src/main/res/values*/strings.xml` | New strings in all locales: `LocaleStringsTest` fails on any missing key. |
| `sharedUi/src/commonMain/composeResources/values*/strings.xml` | `cast_row_subtitle` wording ("Chromecast, WiiM and network speakers") in every `values-*` folder there. |
| `app/proguard-rules.pro` | Nothing expected (no new reflection-based library). |

**UI recommendation: one picker, two sections, no sharedUi API change.** `CastUi` (`PlayerHost.kt:242-248`) is already generic enough. `AndroidPlayerHost.castState` maps a merged state: `supported = cast.supported || true`, `connectedName = cast.connectedName ?: wiim.connectedName`, `connecting = either`. This also makes the row appear on phones without Play Services, where `CastController.ensureStarted` currently leaves it hidden (`CastController.kt:116-123`).

## 1.4 Data models

```kotlin
data class WiimDevice(                // persisted
  val uuid: String,                 // getStatusEx "uuid": the identity
  val mac: String?,                 // "MAC"/"STA_MAC": secondary identity
  val upnpUdn: String?,             // "upnp_uuid" / SSDP USN
  val name: String,                 // "DeviceName"
  val project: String?, val hardware: String?, val firmware: String?,
  val lastAddress: String, val networkKey: String, val lastSeenAt: Long,
  val caps: WiimCaps,
  val certPin: String?,             // TOFU pin, HTTPS transports only
)
data class WiimCaps(
  val transport: Transport,         // HTTPS_443, HTTPS_4443_MTLS (unsupported in v1), HTTP_80, UPNP_ONLY
  val statusCommand: StatusCmd,     // PLAYER_STATUS_EX or PLAYER_STATUS
  val hasMetaInfo: Boolean,
  val upnpControlUrl: String?,      // AVTransport control URL from description.xml
  val formats: FormatSupport,       // per-container: YES / NO / UNKNOWN, learned at runtime
  val probedFirmware: String,       // caps are re-probed when firmware changes
)
data class DiscoveryState(
  val phase: Phase,                 // IDLE, SCANNING, SWEEPING, DONE
  val devices: List<DeviceRow>,     // row: uuid, name, model, reachable, connecting, connected, groupRole
  val diagnosis: Diagnosis?,        // set only when DONE and devices is empty
)
enum class Diagnosis { NO_WIFI, VPN_ACTIVE, MULTICAST_BLOCKED_SWEEP_EMPTY, ISOLATION_SUSPECTED, SUBNET_TOO_LARGE, NOTHING_FOUND }
data class PlayerStatus(val status: PlayState, val positionMs: Long, val durationMs: Long,
                      val volume: Int, val muted: Boolean, val mode: Int, val title: String?, val at: Long)
```

## 1.5 Discovery (autodiscovery only)

There is no IP field anywhere. Robustness comes from four independent paths running together, with identity always confirmed by `getStatusEx`.

**Paths, started in parallel when the picker opens:**

1. **Cached devices first.** For every stored device on the current `networkKey`, unicast-probe `lastAddress` immediately (800 ms budget). A known speaker appears within a second even when multicast is completely blocked. The probe must return the same `uuid`; if a different device answers at that IP it is treated as a new candidate and the cached one is marked unreachable.
2. **mDNS** `_linkplay._tcp` through `NsdBrowser`. Also browse `_raop._tcp` and `_airplay._tcp` as hints only (their TXT often names the model). Every hit is just a candidate IP for the probe.
3. **SSDP** M-SEARCH to `239.255.255.250:1900`, sent at 0 / 300 / 1000 ms with `MX: 2`, for `urn:schemas-upnp-org:device:MediaRenderer:1` and `ssdp:all`. Candidates are responders whose description XML lists the LinkPlay `PlayQueue` service (`urn:schemas-wiimu-com:service:PlayQueue:1`, unverified) or whose httpapi answers. Unicast replies are receivable without the multicast lock; the lock is still held so NOTIFY `ssdp:alive` is heard.
4. **Subnet sweep fallback.** If nothing is confirmed after about 4 s, or immediately when the user taps "Scan again", `SubnetSweeper` tries TCP 443, 80 and 49152 across the local prefix (350 ms connect timeout, 64 concurrent; a /24 takes about 2 s). Each open host goes to `WiimProbe`. This is what defeats routers that drop multicast between bands or with IGMP snooping misconfigured.

**Re-scan:** while the picker is open, repeat M-SEARCH every 5 s (backing off to 15 s), keep mDNS browsing, and re-probe unreachable cached devices every 10 s. Stop everything and release the multicast lock when the picker closes, matching `CastController.discover`'s "only while somebody is looking" rule (`CastController.kt:160-166`).

**DHCP changes:** identity is `uuid` (MAC and UPnP UDN as secondary keys). Any path that confirms a known uuid at a new IP updates `lastAddress` silently. During an active session, three consecutive control failures trigger a targeted rediscovery for that uuid (SSDP + mDNS + sweep) for up to 20 s while the UI shows buffering; on success the session continues at the new address (the proxy URL is unaffected because it names the phone, not the device). If the phone's own IP changes, the current track is reloaded at the current position with a new proxy URL.

**When nothing is found (no manual field):** the dialog replaces the spinner with a diagnosis-driven panel built from checks the app runs itself:

| Diagnosis | Detected by | Shown |
|---|---|---|
| `NO_WIFI` | No Wi-Fi/Ethernet `Network` | "Connect this phone to the same Wi-Fi as your WiiM" + "Open Wi-Fi settings" |
| `VPN_ACTIVE` | Default network has `TRANSPORT_VPN` and bound-socket probes fail | "A VPN may be blocking local devices" (sockets are already bound to Wi-Fi, so this shows only if that was not enough) |
| `ISOLATION_SUSPECTED` | Gateway reachable, zero other hosts answer the sweep, zero multicast replies | "This network seems to isolate devices (guest network or AP isolation). Use your main Wi-Fi or turn isolation off on the router." |
| `MULTICAST_BLOCKED_SWEEP_EMPTY` | Other hosts answer the sweep, none is LinkPlay | "No WiiM found on this network. Check it is powered on and set up in the WiiM Home app, and on the same network (not a separate IoT/guest network)." |
| `SUBNET_TOO_LARGE` | Prefix shorter than /22 and nothing found in the narrowed sweep | Same text, plus a note that the network is large and the speaker may be on another segment |

Every panel has "Scan again" and "Copy diagnostics" (network prefix, which paths ran, counts of replies; no personal data). Previously known devices on this network stay listed as "Not reachable" rows rather than disappearing, so the user can see the app knows the speaker and is still looking.

## 1.6 Capability detection and WiiM Mini support

`WiimProbe` runs once per (device, firmware) and its result is cached in `WiimCaps`.

**Transport ladder, in order, first success wins:**

1. `https://<ip>:443/httpapi.asp?command=getStatusEx` with the TOFU client.
2. `https://<ip>:4443/...`. Some LinkPlay firmwares require a client certificate here (unverified). v1 records `HTTPS_4443_MTLS` and falls through.
3. `http://<ip>:80/httpapi.asp?command=getStatusEx` through `LanHttp`.
4. If `getStatusEx` returns an unknown-command body, retry the same transport with `getStatus`.
5. UPnP description at `http://<ip>:49152/description.xml` → `UPNP_ONLY` (controllable only once Phase 6 lands; listed as "Limited support" before then).

A response counts as LinkPlay only if it is JSON with `uuid` plus at least one of `project`, `firmware`, `hardware`. Model strings are never used for identification, because I am not certain what the Mini reports in `project` (unverified).

**Command probes after transport is chosen:**

- `getPlayerStatusEx` → else `getPlayerStatus`.
- `getMetaInfo` → else metadata from the hex-encoded `Title/Artist/Album` fields of the status reply. Metadata from the device is only used when the device moved on its own; the app's own queue is the normal source.
- Multiroom probe (`multiroom:getSlaveList`) deferred to Phase 7.

**Mini-specific differences the plan covers (all unverified until Phase 0):**

| Area | Expected difference | Handling |
|---|---|---|
| httpapi transport | Older firmware may answer only on HTTP 80; newer on HTTPS 443 | Transport ladder above; re-probe when `firmware` changes |
| mDNS | May not advertise `_linkplay._tcp` on older firmware | SSDP, cached probe and sweep do not depend on it |
| Commands | `getPlayerStatusEx` / `getMetaInfo` may be missing | Probed, with fallbacks |
| Chromecast | Not present on the Mini | LinkPlay path is the only route; no duplicate row |
| Opus-in-WebM | Almost certainly unsupported (not in WiiM's published format list, as I remember it) | Never send WebM; see ladder below |
| Fragmented MP4 (what YouTube's AAC streams are) | Unknown on LinkPlay's progressive HTTP player | Learned at runtime; ADTS remux fallback |

**Format ladder in the proxy (`WiimFormats`), tried in order and remembered per device model + firmware:**

- **A. Passthrough** when the source is already device-friendly: MP3, FLAC, WAV, non-fragmented M4A/ALAC from local files, SMB, WebDAV, downloads and lossless addon streams. `Content-Length` and Range are supported, so the device seeks natively.
- **B. AAC resolve for YouTube tracks.** Resolve with `StreamResolver.resolveForDownload(videoId, maxKbps, requireM4a = true)` (`StreamResolver.kt:693`), fetch with `StreamResolver.mediaHeadersFor(url)` in bounded ranges, serve as `audio/mp4`. `clen` gives the length, so Range works.
- **C. ADTS remux** if a device rejects fMP4: same AAC frames, ADTS headers, `audio/aac`, no re-encode. No length, so seeking becomes "restart the proxy stream at time T" (the app issues a new `play` with a `?t=` offset and reports position as offset + device `curpos`).
- **D. PCM transcode** for Opus-only tracks, DASH/HLS manifest sources and anything else: decode with `MediaCodec`, stream WAV (16-bit/44.1 or 48 kHz). Seek is the same restart-at-T. Higher CPU and about 1.4 Mbit/s on the LAN.
- **Refuse** with the existing `cast_track_unsupported` toast when none applies (live streams in v1).

**Runtime learning:** a load is judged failed if, within 6 s of `setPlayerCmd:play`, the device reports `stop` at position 0 and the proxy saw it fetch only the head of the file (or nothing). The proxy then steps B → C → D for that track, and stores the verdict (`formats.fmp4 = NO`) so later tracks start at the working rung.

For v1, YouTube tracks bypass `AudioCache` when served to WiiM (the cache entry for `tunetable://watch?v=…` holds WebM). A later optimisation can add a `wiim_read` key marker modelled on `WATCH_READ_PARAM` (`AudioCache.kt:433-437`).

## 1.7 Control, sync, queue, volume, errors

**LinkPlay commands used** (names from memory; confirm in Phase 0):
`getStatusEx`, `getPlayerStatus`/`getPlayerStatusEx`, `setPlayerCmd:play:<url>`, `setPlayerCmd:pause`, `setPlayerCmd:resume`, `setPlayerCmd:stop`, `setPlayerCmd:seek:<seconds>`, `setPlayerCmd:vol:<0-100>`, `setPlayerCmd:mute:<0|1>`, `setPlayerCmd:loopmode:<n>`.

**`WiimPlayback : RemoteSpeaker`**, mirroring `CastPlayback` structure:

- `connect`: pause the local player first (as `CastPlayback.beginSession` does at 245-252), record position and play intent, load the current item at that position.
- `load(item, positionMs, play)`: generation counter as in `CastPlayback.load` (450-474); register a proxy token; `setPlayerCmd:play:<proxyUrl>`; then `seek` if `positionMs > 0`; then `pause` if `!play`.
- `play/pause/seekTo/setVolume`: direct commands, with the same seek-grace window as `CastPlayback.positionMs` (147-159) so the bar does not spring back.
- `positionMs`: last polled `curpos` extrapolated by elapsed time while playing, as `WatchSpeaker.positionMs` does (`WearBridge.kt:853-860`).
- `onLocalTransition`: if the new media id differs from what is loaded, `load(item, 0, play = true)`.
- `onLocalRepeatChanged`: repeat-one handled on the phone (reload the same item on finish); repeat-all is already the phone's job (`CastPlayback.receiverRepeat`, 630-637).
- `onLocalStartedPlaying`: pause local, `play()` remote (same as 361-365).
- `disconnect(resumeHere)`: `setPlayerCmd:stop`, carry position back to the local player and optionally resume, as `onSessionEnded` (286-301).

**State sync (`WiimStatusPoller`):** poll every 1 s while playing and the app is visible, 2 s in the background, 5 s while paused. Each change calls `sink.onRemotePlaybackChanged()`; volume changes call `onRemoteVolumeChanged()`. `SessionPlayer` already turns those into `Player.Listener` events for MediaSession, notification, widgets and the watch (`PlaybackService.kt:9130-9190`), and `StableSessionPlayer` already tolerates remote state over an empty timeline (`StableSessionPlayer.kt:80-89`). No MediaSession changes are needed.

**External takeover:** if the status `mode` changes to a non-network source (someone started Spotify Connect, AirPlay, or line-in on the device) or the playing URL is no longer ours, end the session without resuming on the phone, as Cast does when a receiver goes away. The exact `mode` values need a device (unverified).

**Queue / next track.** The httpapi has no reliable "enqueue next URL". v1 is single-track with the phone driving advancement:

- When the poll shows `stop` after having played, with position within 2 s of duration (or the proxy saw the final byte served and the device went idle), run the equivalent of `CastPlayback.onReceiverFinished` (431-440): `player.seekToNextMediaItem()`, which triggers `onLocalTransition` and a load.
- To keep the gap short, pre-resolve the next item and pre-register its proxy token 20 s before the end.
- Expected gap: roughly 1 to 2 s. Gapless is Phase 6 (UPnP `SetNextAVTransportURI`, if the device supports it; unverified).

**Volume:** `deviceVolume` from the poll; `setVolume` debounced to one command per 100 ms. Hardware keys already route to the remote speaker through `SessionPlayer` (`PlaybackService.kt:9052-9118`). `CastAwareVolume` needs a WiiM branch (`AndroidPlayerHost.kt:330-348`). `WiimController.volume` follows the device so changes from the WiiM remote or app show up.

**Keeping the phone alive:** generalise the watch-session foreground hold (`PlaybackService.kt:1479-1488`) to WiiM sessions, and hold a `WifiManager.WifiLock` plus a partial `WakeLock` for the session. `WAKE_LOCK` is already declared (manifest line 8).

**Proxy security:** bind to the Wi-Fi address only, random port, unguessable per-track tokens, accept connections only from the connected device's IP (and group members later), tokens expire when the track is unloaded. Inbound cleartext is unaffected by the manifest flag.

**Errors:** connect failure → `cast_connect_failed`; unsupported track → `cast_track_unsupported` and skip to next after one failure, stopping after three consecutive failures to avoid skipping through a whole queue; device unreachable mid-session → buffering state, targeted rediscovery, then session end without local resume; certificate pin mismatch → re-probe, and if `uuid` and MAC still match accept the new pin silently (firmware updates may rotate it), otherwise refuse.

**Multiroom (Phase 7, optional):** read group role from `getStatusEx` (`group`) and `multiroom:getSlaveList`; show "Group: Living room + 2" on the row; allow playing to a group master only. Creating and editing groups (`ConnectMasterAp:JoinGroupMaster…`, `multiroom:SlaveKickout`, `multiroom:Ungroup`; unverified) comes after, with per-speaker volume.

## 1.8 Dependencies, permissions, manifest

- **No new libraries.** OkHttp, kotlinx-serialization, Media3 extractors and `MediaCodec` cover everything. The proxy is a small hand-written `ServerSocket` server (precedent: `tv/.../TvAuthServer.kt`), which avoids adding NanoHTTPD or ktor-server to an R8 configuration that already keeps several libraries whole (`app/build.gradle.kts:186-192`).
- **Manifest additions** (`app/src/main/AndroidManifest.xml`), both install-time:
- `android.permission.CHANGE_WIFI_MULTICAST_STATE`
- `android.permission.ACCESS_WIFI_STATE`
- Not added: `NEARBY_WIFI_DEVICES`, location.
- `tv/src/main/AndroidManifest.xml` is separate; leave WiiM off on TV in v1 (the code compiles there but is never started).

## 1.9 Phased tasks

| Phase | Tasks | Estimate |
|---|---|---|
| **0. Device spike** | With a Mini and one of Pro/Amp/Ultra: capture `getStatusEx`/`getPlayerStatus` JSON, confirm ports and TLS behaviour, mDNS and SSDP advertisement, `setPlayerCmd:play` with a long URL vs a short one, and play test files (fMP4 AAC from YouTube, ADTS, Opus/WebM, FLAC, WAV) from a laptop HTTP server. Save the captures as test fixtures. Decide whether rung C is needed. | 2-3 days |
| **1. LAN infrastructure** | `net/lan/*`, permissions, unit tests. | 4-5 days |
| **2. Discovery + probe** | `WiimDiscovery`, `WiimProbe`, `WiimDeviceStore`, `LinkPlayTls`, `LinkPlayClient`; diagnosis logic; a debug-only screen listing results. | 5-6 days |
| **3a. Proxy passthrough + AAC resolve** | `WiimStreamProxy` with Range, tokens, rungs A and B, using the factory from `PlaybackService.kt:1908`. | 4-5 days |
| **4. Playback** | `WiimPlayback`, `WiimStatusPoller`, `WiimController`; wire into `PlaybackService`; foreground and locks; single-track advancement; replace Cast-only checks. | 6-8 days |
| **5. UI** | Merged `castState`, dialog section, troubleshooting panel, volume, strings in all locales (app and sharedUi). | 4-5 days |
| **3b/3c. Remux and transcode** | `AdtsRemuxer`, `PcmTranscoder`, runtime format learning, restart-at-T seeking. Only as far as Phase 0 shows is needed. | 5-8 days |
| **6. UPnP control** | `UpnpAvTransport` fallback for `UPNP_ONLY` devices; `SetNextAVTransportURI` gapless if supported; optional GENA events to replace polling. | 5-7 days |
| **7. Multiroom** | Group display, then group editing. | 4-6 days |

Rough totals: Phases 0-5 (usable on Pro/Amp/Ultra and on a Mini that accepts fMP4) about 5-6 weeks for one developer; 3b/3c add 1-1.5 weeks; 6 and 7 add 2-2.5 weeks.

## 1.10 Testing

**Unit (JVM, `app/src/test`):**
- SSDP response/NOTIFY parsing; `PrivateAddress`; `SubnetSweeper` range computation for /24, /22, /16.
- `LinkPlayClient` against MockWebServer with Phase 0 fixtures, including hex-encoded titles and unknown-command replies.
- `WiimProbe` ladder: 443 ok; 443 refused → 80 ok; `getStatusEx` unknown → `getStatus`; non-LinkPlay JSON rejected.
- `WiimDiscovery` merge: same uuid from mDNS + SSDP + cache yields one row; uuid at a new IP updates the record; different uuid at a cached IP does not inherit the name.
- Diagnosis selection for each `Diagnosis` value from synthetic inputs.
- `WiimPlayback` with a fake client and fake player, following the style of the existing cast-adjacent tests (`VersionSwapGuardTest`, `QueueCoordinatorTest`): load generation races, seek grace, finish → next, repeat-one, external takeover, three-failure stop.
- Proxy: Range arithmetic, token expiry, source-IP filter, format decision table; ADTS header writer against known frames.
- `LocaleStringsTest` already enforces translations.

**Instrumented (`app/src/androidTest`, alongside `StableSessionControllerTest`):**
- A fake LinkPlay server on the device/emulator loopback; drive a `MediaController` and assert play/pause/seek/position/volume reach the session correctly while "remote".
- Proxy serves a bundled file with Range to an OkHttp client.

**Manual device matrix:**

| Device | Firmware | Checks |
|---|---|---|
| WiiM Mini | Current | Discovery by each path alone (disable others via debug toggles), transport chosen, each format rung, seek, next-track gap, volume both directions, phone sleep for 30 min, Wi-Fi drop |
| WiiM Mini | Oldest obtainable (un-updated unit if one can be found) | Port 80 path, missing-command fallbacks, mDNS absence |
| WiiM Pro or Pro Plus | Current | Same, plus duplicate row vs Chromecast |
| WiiM Amp | Current | Same |
| WiiM Ultra | Current | Same |
| One non-WiiM LinkPlay device (optional) | Any | Probe correctness, 4443 behaviour |

Network scenarios for each of at least Mini and one other: normal home router; router with multicast filtered between 2.4 and 5 GHz; guest network with client isolation (expect the isolation message); VPN active on the phone; DHCP lease change mid-session (reserve a new IP and reboot the speaker); phone roams between mesh nodes; /16 corporate-style subnet.

Content scenarios: YouTube track, downloaded track, local file (MP3, FLAC, 24/96), SMB track, addon lossless track, a manifest-backed addon track, a track with no AAC rendition, a live stream (expect refusal).

Regression: Chromecast and watch speaker still work, and switching between phone / Cast / watch / WiiM never leaves two outputs audible.

## 1.11 Risks and open questions

1. **All LinkPlay specifics are unverified** (ports, TLS, mDNS type, command set, `project` values, `mode` codes). Phase 0 retires this.
2. **fMP4 AAC playback on LinkPlay** is the largest technical unknown; if it fails, rung C is mandatory for all YouTube tracks and seeking becomes restart-based.
3. **Gap between tracks** in v1 (about 1-2 s). Gapless depends on UPnP next-URI support.
4. **Battery and background limits**: the phone relays audio and polls. OEM battery managers may still kill the service; the watch-speaker feature has the same exposure.
5. **TOFU pinning** is weaker than real PKI; mitigated by private-range-only and no secrets sent to the device.
6. **Raw-socket cleartext exception** needs your approval (Decision 1).
7. **Sweep on large subnets** is capped, so a speaker on another /24 of a big flat network is found only via multicast or cache.
8. **Quality ceiling**: I did not find an existing "AAC only" playback ceiling; rung B uses the download resolver with the playback bitrate ceiling. Confirm that is acceptable (256 kbps AAC needs Premium; otherwise 128 kbps).
9. **Crossfade, AutoMix, EQ, loudness** do not apply on a remote speaker, same as Cast today (`shouldDeferVersionSwap`, `PlaybackService.kt:2481, 10961`).
10. **Listen Together party sync** with a remote speaker: I did not trace `PartySync` behaviour during Cast; assume WiiM inherits whatever Cast does.

---

# Feature 2: SMB network discovery

## 2.1 Findings in the current code

| What | Where |
|---|---|
| Library: `com.hierynomus:smbj:0.15.0` | `app/build.gradle.kts:437`; kept whole by R8, `app/proguard-rules.pro:44-45` |
| Single-server model: `SmbAuth` global (host, port, share, basePath, username, password) | `data/smb/SmbConfig.kt:111-131` |
| Host parsing, ids and URLs (`smb:host/share/path`, `smb://host/share/path`) | `SmbConfig.kt:27-100` |
| One pooled session, reconnect-once on `IOException`, 20/30 s timeouts | `data/smb/SmbConnection.kt:23-76` |
| Guest instead of anonymous (smbj#872), empty domain | `SmbConnection.kt:79-90` |
| Listing, recursive library walk (10,000-file cap), `openFile`, `readFully` | `data/smb/SmbClient.kt:30-136` |
| `testConnection` | `SmbClient.kt:30-44`, via `SmbRepository.kt:34-40` |
| Library mapping | `data/smb/SmbRepository.kt:18-64` |
| Player data source and scheme routing | `playback/SmbDataSource.kt:25-114`, wired at `PlaybackService.kt:1896-1898` |
| Covers | `data/smb/SmbCoverFetcher.kt`, registered at `TuneTableApplication.kt:313-315` |
| Settings flows and setters | `data/settings/AppSettings.kt:784-798, 1225-1236, 2212-2264`; keys at `2536-2539` |
| Password storage: encrypted prefs (`EncryptedPrefs`, file `bitchord_auth`), excluded from backups | `auth/AuthStore.kt:21-24, 147-153, 287`; `res/xml/backup_rules.xml`, `data_extraction_rules.xml` |
| UI: Sources row | `ui/screens/SourcesScreen.kt:326-355` |
| UI: editor with five free-text fields (server, share, folder, username, password) | `MainActivity.kt:765, 3305, 6215-6266`, using `ServerEditorHost` / `FieldConfig` at `ui/components/AccountAlerts.kt:433-510` |
| Library reloads on settings change | `ui/MainViewModel.kt:1640-1648, 2896-2899`; `MainActivity.kt:1180-1183` |
| Tests | `app/src/test/java/com/darkvoidz/tunetable/SmbTest.kt` |

**No discovery, share enumeration or folder browsing exists.** Three things in the current code matter for the design:

1. **`SmbClient.testConnection` overwrites the live global `SmbAuth`** (`SmbClient.kt:39`) and drops the pooled connection, before the user has pressed Save. Testing a wrong server in the editor breaks the working library until settings are re-published. Discovery and browsing must not go through `SmbAuth`/`SmbConnection`; they need their own short-lived sessions. This is worth fixing as part of this work.
2. **The host string is part of every track id** (`SmbConfig.idFor`, `SmbConfig.kt:66-67`). If discovery saves an IP and DHCP later changes it, or the user re-adds the same server by another name, every SMB track gets a new id (affecting playlists, likes, stats). Discovery should save a stable name and resolve the address separately.
3. **smbj speaks SMB2/3 only.** Old router USB shares that only do SMB1 will be discovered but cannot connect; the UI should say so.

## 2.2 Architecture

```
SmbSetupSheet (wizard)  -->  SmbDiscovery (merge)  <--  NsdBrowser(_smb._tcp), NetbiosScanner, WsDiscoveryClient, SubnetSweeper(445)
      |                        
      |-- SmbBrowser (own SMBClient per wizard): authenticate, enumerate shares, list folders
      `-- on confirm: AppSettings.setSmb*(...)  -> existing SmbAuth / SmbConnection / SmbRepository unchanged
SmbHostResolver: name -> address at connect time (DNS, mDNS, NBNS, cached last address)
```

### New files

| File | Responsibility |
|---|---|
| `net/lan/*` | Shared with Feature 1 (section 1.3). |
| `data/smb/discovery/SmbDiscovery.kt` | Runs all sources concurrently, merges, emits `StateFlow<SmbDiscoveryState>`. |
| `data/smb/discovery/NetbiosScanner.kt` | NBSTAT wildcard query to the subnet broadcast address and unicast to specific IPs (UDP 137, from an ephemeral port); parses the name table (file-server `<20>` name, workgroup). Pure encode/decode functions. |
| `data/smb/discovery/WsDiscoveryClient.kt` | SOAP Probe to `239.255.255.250:3702`, parses ProbeMatch (`XAddrs`, endpoint UUID); optional metadata GET on port 5357 through `LanHttp` for the computer name. |
| `data/smb/discovery/SmbHostMerger.kt` | Dedupe/merge rules; pure and unit-tested. |
| `data/smb/discovery/SmbHostResolver.kt` | Resolves the saved host name to an address at connect time; caches last good address. |
| `data/smb/SmbBrowser.kt` | Independent session: `connect(host, auth)`, `listShares()`, `listFolders(share, path)`, `close()`. Short timeouts (5 s connect, 10 s transact). |
| `data/smb/SmbShareEnum.kt` | SRVSVC `NetShareEnum` wrapper; filters to disk shares, hides `IPC$`, `print$` and admin shares (`C$`, `ADMIN$`) by default. |
| `ui/screens/SmbSetupSheet.kt` | The wizard UI. |
| `ui/screens/SmbSetupViewModel.kt` (or state holder in the composable, matching `ServerEditorHost`'s style) | Wizard state machine. |

### Changed files

| File | Change |
|---|---|
| `data/smb/SmbConnection.kt` | `open()` connects to `SmbHostResolver.resolve(SmbAuth.host)` instead of the raw host (line 64); accept `DOMAIN\user` and `user@domain` in `authFor` (line 84-90); surface "SMB1 only" negotiation failure as a clear message. |
| `data/smb/SmbClient.kt` | `testConnection` uses `SmbBrowser` instead of mutating `SmbAuth` (30-44); make `listDir` (129-136) reusable by `SmbBrowser`. |
| `data/settings/AppSettings.kt` | Add `smbDisplayName` and `smbLastAddress` (plain prefs, next to 2536-2539); `clearSmb()` clears them. |
| `MainActivity.kt` | `showSmbEditor` block (6215-6266): open `SmbSetupSheet` when unconfigured; keep `ServerEditorHost` as "Enter manually" and as the edit screen for an existing configuration. |
| `ui/screens/SourcesScreen.kt` | Subtitle shows `smbDisplayName` when set (333-339). |
| `app/build.gradle.kts`, `app/proguard-rules.pro`, `tv/build.gradle.kts` | Dependency and keep rule (2.5). |
| `res/values*/strings.xml` | New strings in all locales. |
| `SmbTest.kt` | New cases for domain parsing and resolver. |

## 2.3 Data models

```kotlin
enum class SmbSource { MDNS, NETBIOS, WSD, PORT_SCAN }
data class DiscoveredSmbHost(
  val key: String,                  // merge key
  val displayName: String,          // best human name
  val addresses: Set<String>,
  val port: Int = 445,
  val mdnsHost: String?,            // "nas.local"
  val netbiosName: String?, val workgroup: String?,
  val model: String?,               // _device-info TXT, for the icon
  val sources: Set<SmbSource>,
  val lastSeenAt: Long,
)
data class SmbDiscoveryState(val scanning: Boolean, val hosts: List<DiscoveredSmbHost>, val diagnosis: Diagnosis?)
data class SmbShareInfo(val name: String, val comment: String?, val type: ShareType)
sealed interface SmbSetupStep { Finding; SigningIn(host, error?); PickingShare(host, shares); PickingFolder(host, share, path, entries); Confirm(...) }
```

## 2.4 Discovery design

**Sources, all started together, results streamed as they arrive:**

| Source | Finds | Notes |
|---|---|---|
| mDNS `_smb._tcp` (`NsdBrowser`) | macOS, Synology, QNAP, TrueNAS, Samba with Avahi | Gives name, `.local` host, IP, port. For each instance also resolve `_device-info._tcp` with the same instance name to read the `model` TXT (icon only; it is not a browsable type). |
| NetBIOS NBSTAT broadcast (UDP 137) | Windows with NetBIOS on, Samba `nmbd`, many NAS and routers | Wildcard `*` node-status query to the subnet broadcast address, 2 sends 1 s apart. Replies are unicast to our port. Hosts with a `<20>` name are file servers. |
| WS-Discovery (UDP 3702) | Windows 10/11, Samba hosts running `wsdd` | Probe sent twice. ProbeMatch gives an IP; name comes from the port-5357 metadata GET, else NBSTAT unicast, else reverse DNS. |
| Port-445 sweep (`SubnetSweeper`) | Anything with SMB open, when the three above find nothing or multicast is blocked | Starts automatically after 4 s with no results, or on "Scan again". Names filled by NBSTAT unicast, then reverse DNS, then the IP is shown. |

**Merge and dedupe (`SmbHostMerger`):**
1. Two records sharing any IP address are the same host.
2. Otherwise, same normalised name is the same host: lowercase, strip `.local` and trailing dot, compare the first 15 characters (NetBIOS truncation).
3. Display name priority: mDNS instance name → NetBIOS name → WSD computer name → reverse DNS → IP.
4. Saved host string priority (stable, because it becomes part of track ids): mDNS host (`name.local`) → NetBIOS name → IP only as a last resort, with a one-line note in the confirm step that the address may change.
5. Sort: hosts seen by more sources first, then alphabetically. The currently configured server is pinned and marked.

**Address resolution at connect time (`SmbHostResolver`):** IP literal → as is. Otherwise try, in order with a 2 s overall budget: cached `smbLastAddress` verified by a quick TCP connect to 445; system DNS (`InetAddress.getByName`, which also handles `.local` on Android 12+); own mDNS A/AAAA query for `.local` names on older Android; NBNS name query (broadcast). The winning address is cached. This fixes DHCP address changes for discovered and manually entered names alike.

**Timeouts:** discovery window 6 s with progressive results and a "Scan again" action; NBNS 2 × 1 s; WSD 2 × 1.5 s; sweep 350 ms connect × 64 concurrent; `SmbBrowser` connect 5 s, transact 10 s. The multicast lock is held only during the window.

## 2.5 Share enumeration, credentials, folder picker

**Share enumeration.** smbj core has no SRVSVC client. Options:

| Option | Pros | Cons |
|---|---|---|
| **A. `com.rapid7.client:dcerpc` (smbj-rpc), 0.12.x** (recommended) | Purpose-built on smbj; `ServerService.getShares1()` over `IPC$` | Built against an older smbj and BouncyCastle `jdk15on`: exclude both and verify against smbj 0.15.0 and BC 1.85 `jdk18on`. Exact latest version to be checked on Maven Central (unverified). |
| B. Hand-rolled `NetrShareEnum` over `PipeShare` (`srvsvc` pipe, DCERPC bind + NDR) | No dependency | About 300 lines of wire code to maintain |
| C. jcifs-ng for enumeration only | Mature | A second SMB stack in the APK |

Recommend A, with B as the fallback if A does not link cleanly against smbj 0.15.0. Add to both `app/build.gradle.kts` and `tv/build.gradle.kts` (tv compiles the same sources), with `exclude(group = "org.bouncycastle")` and `exclude(group = "com.hierynomus", module = "smbj")`, and a `-keep class com.rapid7.** { *; }` rule beside `proguard-rules.pro:44`.

**Sign-in flow after a host is tapped:**
1. Try guest with `AuthenticationContext.guest()` (never `anonymous()`, per the note at `SmbConnection.kt:79-83`) and enumerate shares.
2. If logon fails or enumeration is denied (common on Windows with password-protected sharing), show the credential step: username, password, with `DOMAIN\user` / `user@domain` accepted.
3. One attempt per submit; never auto-retry an authentication failure, in keeping with the lockout rule at `SmbConnection.kt:14-21`.
4. If the session reports guest after real credentials were sent (Windows maps bad users to guest), say "Signed in as guest" rather than implying the account worked.
5. If enumeration still fails but the session is up, offer "Type the share name" inside the wizard.

**Storage:** unchanged. Username in plain prefs, password in `AuthStore.smbPassword` (encrypted, excluded from backups). The wizard keeps credentials in memory only until Confirm. Because the store holds one password, this remains a single-server feature; multi-server is out of scope.

**Folder picker:** after choosing a share, `SmbBrowser.listFolders` shows directories only, one level at a time, with a breadcrumb, "Use this folder" and "Use whole share". Each level shows a count of audio files directly inside as a hint (no recursive walk). The result fills `smbBasePath`.

**Confirm:** shows server name, share, folder, and account; runs one real `testConnection`; then `AppSettings.setSmbHost/Share/BasePath/Username/Password` plus `smbDisplayName` and `smbLastAddress`. Existing reload observers (`MainViewModel.kt:1640-1648`) pick it up.

## 2.6 UX

- Sources → SMB when unconfigured opens the wizard on "Find a server": a live list (icon by model/source, name, IP in small type, "Windows" / "Mac" / "NAS" hint where known), a quiet "Looking…" indicator, "Scan again", and **"Enter manually"** (the existing `ServerEditorHost`).
- When configured, the row opens the existing editor, with a "Find another server" action leading to the wizard.
- Nothing found: the same diagnosis panel as WiiM (no Wi-Fi, VPN, isolation suspected, nothing answering on 445), plus "Enter manually". SMB keeps a manual path; the no-manual-entry requirement was given for WiiM only.
- SMB1-only server: "This server only supports SMB1, which TuneTable can't use. Enable SMB2 or newer on it."
- Visual style: reuse the frosted card and row components already used by `CastDialog` and `ServerEditorAlert`.

## 2.7 Permissions and manifest

Same two install-time permissions as Feature 1 (`CHANGE_WIFI_MULTICAST_STATE`, `ACCESS_WIFI_STATE`), needed for the multicast lock used by mDNS/WSD listening. `NEARBY_WIFI_DEVICES` is not required (Decision 2). The Android 17 local-network permission note (Decision 3) applies here as well, and to the existing SMB connection itself.

## 2.8 Phased tasks

| Phase | Tasks | Estimate |
|---|---|---|
| **1. LAN infrastructure** | Shared with Feature 1; count once. | (4-5 days, shared) |
| **2. Safety fix + resolver** | `SmbBrowser`; `testConnection` no longer mutates `SmbAuth`; `SmbHostResolver` in `SmbConnection.open`; domain parsing; tests. | 2-3 days |
| **3. Discovery sources** | mDNS, `NetbiosScanner`, `WsDiscoveryClient`, 445 sweep, `SmbHostMerger`, `SmbDiscovery`; unit tests with captured packets. | 4-5 days |
| **4. Share enumeration** | Add smbj-rpc (or hand-rolled fallback), `SmbShareEnum`, R8 rules, release-build check on phone and TV. | 2-4 days |
| **5. Wizard UI** | `SmbSetupSheet`: find → sign in → share → folder → confirm; diagnosis panel; strings in all locales. | 5-6 days |
| **6. Polish** | SMB1 message, guest indication, pin current server, `_device-info` icons. | 2 days |

Rough total: about 3-4 weeks alone; about 2.5-3 weeks if the LAN infrastructure is already built for WiiM.

## 2.9 Testing

**Unit:**
- NBSTAT request bytes and response parsing from captured packets (Windows 11, Samba, Synology), including malformed and truncated replies.
- WSD Probe XML and ProbeMatch parsing (Windows, `wsdd`).
- `SmbHostMerger`: same IP from three sources → one row; `NAS` vs `nas.local` vs 15-character truncation; multi-homed host; display and saved-name priority.
- `SmbHostResolver` with injected lookups: cached address valid, cached address stale → NBNS, IP literal passthrough.
- `SmbConnection.authFor` with `DOMAIN\user` and `user@domain` (extend `SmbTest.kt:66-82`).
- A test asserting `testConnection` leaves `SmbAuth` untouched.
- Loopback fake responders (`DatagramSocket` on 127.0.0.1) for the scanner send/receive loops.

**Instrumented:** optional; a Samba container reachable from an emulator for `SmbBrowser` share and folder listing.

**Manual matrix:**

| Server | Expect found by | Checks |
|---|---|---|
| Windows 11, password-protected sharing on | WSD, NetBIOS | Guest denied → credential step; local account and Microsoft account; share list hides admin shares |
| Windows 11, sharing without password | WSD, NetBIOS | Guest works; "guest" indication |
| macOS file sharing | mDNS | Name, shares, folder picker |
| Synology DSM | mDNS, NetBIOS, WSD | Merged to one row |
| TrueNAS / Samba + Avahi | mDNS | |
| Samba without Avahi or wsdd | NetBIOS or sweep | Name via NBSTAT |
| Router USB share (SMB1 only) | NetBIOS | Clear "SMB1 not supported" message |

Network scenarios: multicast-filtering router (sweep finds servers), guest/isolated network (diagnosis), VPN on, server IP changed by DHCP after setup (library still loads through the resolver), /16 subnet (sweep cap).

Regression: existing manual configuration still loads and plays; SMB playback, covers and cache unaffected; R8 release build of app and tv starts and enumerates shares.

## 2.10 Risks and open questions

1. **smbj-rpc compatibility** with smbj 0.15.0 and BouncyCastle 1.85, and its current version, are unverified; fallback is hand-rolled enumeration.
2. **Windows frequently denies guest share enumeration**, so many users will see the credential step; that is expected, not a failure.
3. **NetBIOS is disabled on some networks** and WSD on others; no single source is sufficient, which is why all four run.
4. **Track id stability**: saving an IP as host remains possible as a last resort and carries the id-change risk described in 2.1. Migrating ids for users who already configured an IP is not planned.
5. **`.local` resolution below Android 12** depends on the app's own mDNS query; needs a test on an API 26-30 device.
6. **Single-server limitation** remains.
7. **I did not read** `SourcesScreen.kt`'s `RemoteLibrarySection` body beyond the call site, nor `EncryptedPrefs`; the plan assumes they behave as their call sites and comments indicate.

---

## Combined effort

| Work | Estimate (one developer) |
|---|---|
| Shared LAN infrastructure | 1 week |
| WiiM v1 (discovery, probe, proxy rungs A/B, playback, UI) | 4-5 weeks |
| WiiM remux/transcode for Mini as needed | 1-1.5 weeks |
| WiiM UPnP gapless + multiroom (optional) | 2-2.5 weeks |
| SMB discovery, enumeration, wizard | 2.5-3 weeks |

Suggested order: LAN infrastructure → WiiM Phase 0 spike (it can change the WiiM plan most) → SMB phases 2-5 in parallel with WiiM phases 2-5 if two people are available, otherwise SMB first since it has fewer unknowns.

### Critical Files for Implementation
- /root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/playback/cast/CastPlayback.kt
- /root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/playback/cast/RemoteSpeaker.kt
- /root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/playback/PlaybackService.kt
- /root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/wear/WearBridge.kt
- /root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/data/smb/SmbConnection.kt

Other files referenced heavily: `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/playback/cast/CastController.kt`, `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/ui/components/CastDialog.kt`, `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/ui/player/AndroidPlayerHost.kt`, `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/data/smb/SmbClient.kt`, `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/data/smb/SmbConfig.kt`, `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/data/settings/AppSettings.kt`, `/root/TuneTable/app/src/main/java/com/darkvoidz/tunetable/MainActivity.kt`, `/root/TuneTable/app/src/main/AndroidManifest.xml`, `/root/TuneTable/app/build.gradle.kts`, `/root/TuneTable/shared/src/jvmSharedMain/kotlin/com/darkvoidz/tunetable/data/innertube/StreamResolver.kt`, `/root/TuneTable/sharedUi/src/jvmSharedMain/kotlin/com/darkvoidz/tunetable/ui/player/AudioOutputSheet.kt`.