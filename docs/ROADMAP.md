# StormVR roadmap

## Milestone 0 — Repository foundation
- [x] Repository structure and architecture notes.
- [x] Versioned control protocol draft.
- [x] Android Gradle project and launcher / pairing screen.
- [x] Windows .NET desktop host shell.
- [x] CI workflows for Android and Windows builds.
- [x] Android debug APK build validated in GitHub Actions.
- [x] Windows desktop build validated in GitHub Actions.

## Milestone 1 — Pairing and tracking
- [x] Android WebSocket client and six-digit pairing request.
- [x] Windows LAN WebSocket host (direct TCP listener; no HTTP URL ACL).
- [x] Fake Gyroscope touch input.
- [x] Gyroscope input and timestamped quaternion messages (alpha implementation).
- [x] Basic host-side quaternion validation.
- [ ] Validate pairing and live tracking on a physical Android phone and Windows PC.
- [x] Prefer Android Rotation Vector orientation sensor when available; gyroscope integration remains fallback.
- [x] Add manual yaw/pitch recenter calibration.
- [x] Add Android bounded-backoff WebSocket reconnect with explicit pairing replay after unexpected disconnects.
- [x] Add app-level ping/pong heartbeat and stale-connection detection.
- [x] Stop reconnect attempts after explicit disconnect or rejected pairing.
- [ ] Add stronger session authentication and encrypted transport before public release.

## Milestone 2 — Desktop streaming
- [x] Primary-display capture on Windows.
- [x] JPEG binary-frame transport over the paired WebSocket.
- [x] Android JPEG decoding and live preview surface.
- [x] Add SVF1 binary frame header with codec ID and capture timestamp.
- [x] Negotiate/announce preview codec and target cadence with `stream_info`.
- [x] Display measured receive FPS in the Android preview.
- [ ] Validate real-time preview on the target phone and measure throughput / latency.
- [x] Add optional Windows Media Foundation H.264 encoder pipeline via FFmpeg `h264_mf` (FFmpeg runtime is not bundled).
- [x] Add Android MediaCodec H.264 decoder rendering to SurfaceView.
- [ ] Validate end-to-end H.264 playback on the target Windows PC and Android phone.
- [x] Add bounded reconnect recovery and connection heartbeat (alpha; device validation pending).
- [x] Add Android monotonic heartbeat RTT and jitter measurements and report them with stream feedback.
- [x] Adapt JPEG resolution, quality, and cadence using client FPS, RTT, and jitter.
- [x] Adapt H.264 capture cadence using the same feedback-driven quality tier (encoder resolution/bitrate remain fixed).
- [x] Report observed incoming video throughput from Android to Windows (delivered bitrate telemetry; not unused link capacity).
- [x] Reconfigure H.264 encoder bitrate, resolution, and capture cadence between frames using feedback-driven quality tiers; announce dimensions and recreate Android decoder on resolution changes.
- [ ] Measure available link capacity separately and tune H.264 profile thresholds on real Wi-Fi/USB links.

## Milestone 3 — VR experience
- [x] Basic side-by-side duplicate preview (alpha; not true stereoscopic depth).
- [x] IPD adjustment control (visual alignment only; requires optical calibration).
- [x] Immersive fullscreen VR viewer (Android system bars hidden; CI validation pending).
- [x] Selectable immersive backdrop presets (Space, Cinema, Mountains, Aurora; static environment alpha).
- [x] Head orientation drives the 360° procedural panorama renderer (CI build passed; device validation pending).
- [x] Recenter head direction to a user-defined forward view.
- [x] Remap orientation and gyro axes for the current display rotation.
- [ ] Add horizon stabilization and validate axis direction / recenter behavior on the Shinecon phone.
- [ ] Support user-provided equirectangular 360° panorama assets.
- [x] Add Android JPEG side-by-side (SBS) frame parsing and separate left/right eye crops when `stream_info.layout` declares `side_by_side`.
- [x] Add Windows SBS passthrough mode for an already side-by-side source displayed on the desktop (JPEG path; no synthetic depth).
- [x] Add a Windows procedural 3D stereo test source with separate left/right camera projections driven by phone orientation (JPEG SBS alpha; not an OpenXR runtime or general desktop-to-stereo converter).
- [x] Add an experimental native OpenVR SteamVR virtual-HMD driver skeleton and phone-pose UDP bridge (Windows CI compilation pending).
- [x] Add experimental SteamVR VR View window capture as a separate JPEG stream source (fallback).
- [x] Add native OpenVR client bridge using IVRCompositor::GetMirrorTextureD3D11 for independent left/right mirror textures (Windows CI compile validated).
- [x] Forward compositor mirror frames to Android as JPEG SBS through the existing SVF1 stream (Windows app CI compile validated).
- [ ] Validate direct compositor mirror-texture capture on a physical SteamVR PC/GPU and measure end-to-end latency.
- [ ] Validate OpenXR applications through SteamVR runtime on a physical PC and phone.
- [ ] Add H.264 SBS eye cropping.
- [x] Add adjustable Android barrel pre-distortion mesh per eye for phone-headset optics (JPEG/bitmap path).
- [ ] Calibrate optical distortion coefficients against the actual Shinecon lens geometry and validate visually on-device.
- [x] Add Windows WASAPI loopback capture and Android PCM16 playback over the SVA1 audio stream (alpha, CI validation pending).
- [x] Add Windows playback endpoint selection for WASAPI loopback capture.
- [x] Add Android playback volume and mute controls.
- [x] Move PCM writes to a bounded Android audio worker queue to avoid blocking video callbacks.
- [x] Add four-timestamp PC ↔ Android clock-offset estimation with periodic refresh and smoothed offset correction.
- [x] Add bounded Android PCM playback-speed correction (±0.3%) to absorb small queue/clock drift without growing latency.
- [ ] Add high-quality asynchronous resampling and measure A/V synchronization on the target PC and phone.
- [x] Add head-tracked binaural spatial-audio prototype with interaural delay, level difference, and far-ear filtering.
- [ ] Integrate an individualized measured SOFA/HRTF dataset and validate direction, comfort, and latency on target headphones.

## Milestone 4 — Connectivity and release
- [x] Windows host listens on all interfaces and identifies active USB/RNDIS IPv4 addresses for Android USB tethering (same WebSocket protocol; device validation pending).
- [x] Windows installer definition and CI packaging workflow (Windows Setup artifact generated successfully).
- [x] Bundle pinned LGPL FFmpeg runtime in the Windows package (encoder and required H.264 filters verified in CI).
- [ ] Android APK release packaging.
- [ ] Testing on the actual phone and Shinecon headset.

The Android head-tracking path remaps Rotation Vector orientation to the active display rotation, offers manual recentering, and falls back to remapped gyroscope integration. Device-specific axis direction, horizon stability, and drift still require physical validation.

Only mark runtime features complete after implementation and validation on target hardware. A successful CI build proves compilation, not device-to-device behavior.


The Windows stereo test source renders a procedural 3D scene twice per frame with a fixed 64 mm eye separation, packs the independent views as JPEG SBS, and uses the latest validated phone orientation quaternion for camera rotation. It is a test/calibration scene, not an OpenXR HMD driver, 6DoF tracker, or stereo conversion for arbitrary desktop applications.


The OpenVR bridge registers a virtual HMD with SteamVR and forwards the phone's orientation quaternion over loopback UDP. OpenXR applications can potentially use it through SteamVR's OpenXR runtime once the driver is installed and selected. The current prototype does not yet capture compositor eye textures for delivery to the phone; this is the next required rendering integration.


## Compositor streaming optimization
- [x] Pack left/right D3D11 readbacks directly into the final SBS buffer, removing two intermediate eye buffers and an extra full-frame packing pass.
- [x] Report compositor stream FPS, capture/conversion time, and WebSocket send time in the Windows host UI.
- [ ] Profile GPU readback stalls and end-to-end latency on the target SteamVR PC; asynchronous staging/query pipeline remains a future optimization if measurements justify it.


## Audio streaming foundation
- [x] Capture the Windows default playback endpoint with WASAPI loopback.
- [x] Transport PCM16 audio in timestamped SVA1 binary packets alongside video.
- [x] Play incoming PCM through Android AudioTrack.
- [x] Serialize audio and video WebSocket sends through a shared gate.
- [x] Add NTP-style clock synchronization probes and timestamp offset mapping on Android.
- [x] Add adaptive AudioTrack time-stretch correction based on bounded queue depth.
- [ ] Measure audio continuity, buffering, clock drift, and A/V synchronization on the target PC and phone.


## Audio controls and playback resilience
- [x] Enumerate Windows active playback endpoints and select the loopback capture source.
- [x] Add Android playback volume and mute controls.
- [x] Use a bounded PCM queue and dedicated playback worker to prevent WebSocket callback stalls.
- [ ] Measure audio continuity, buffering, and A/V synchronization on the target PC and phone.


## USB tethering milestone (alpha)
- [x] Keep one WebSocket/protocol implementation for Wi-Fi and USB network interfaces.
- [x] Display active Windows Wi-Fi and USB/RNDIS IPv4 addresses with periodic refresh.
- [x] Document Android USB tethering setup and manual IP fallback.
- [ ] Validate USB tethering, pairing, tracking, video, and audio on the target Android phone and Windows PC.


## Automatic host discovery milestone (alpha)
- [x] Windows UDP discovery responder on port 8764 with same-subnet IPv4 selection.
- [x] Android broadcast discovery over active IPv4 interface broadcast addresses and global broadcast.
- [x] Display discovered PC address and let the user populate the manual IP field.
- [x] Keep six-digit pairing as a separate explicit security step; discovery does not disclose credentials.
- [ ] Validate discovery over Wi-Fi and Android USB tethering on physical devices and test Windows Firewall behavior.


## Connection recovery milestone (alpha)
- [x] Android automatically retries an unexpected WebSocket disconnect using bounded exponential backoff and jitter.
- [x] Reconnection repeats the six-digit pairing handshake; the host does not bypass authentication.
- [x] Android sends periodic application-level heartbeat pings; Windows returns pongs.
- [x] Android detects stale connections and enters the reconnect path.
- [x] Explicit disconnect and rejected pairing disable automatic retries.
- [ ] Validate Wi-Fi and USB drop/recovery behavior on the actual Android phone and Windows PC, including host restart and temporary signal loss.
- [ ] Measure reconnection time and verify that old video/audio streams stop cleanly under repeated network changes.


## Connection quality and adaptive streaming milestone (alpha)
- [x] Echo Android monotonic heartbeat timestamps in Windows pong responses.
- [x] Calculate smoothed round-trip time and jitter on Android without comparing clocks across devices.
- [x] Include RTT and jitter in periodic stream feedback alongside received FPS.
- [x] Degrade JPEG resolution/quality/frame cadence when FPS, RTT, or jitter indicate congestion.
- [x] Apply feedback-driven frame pacing to H.264 capture; encoder resolution and bitrate are still fixed for the session.
- [ ] Validate metrics against real Wi-Fi and USB tethering conditions and tune thresholds on target hardware.
- [ ] Implement available-bandwidth estimation and safe dynamic H.264 bitrate/resolution changes.
- [ ] Measure true glass-to-glass latency with an external measurement method; heartbeat RTT is not video latency.


## H.264 decoder recovery milestone (alpha)
- [x] Cache SPS/PPS parameter sets across access units.
- [x] Wait for an IDR keyframe before initializing or resuming decoder input.
- [x] Reset MediaCodec after runtime errors or repeated input starvation and recover on a later IDR.
- [ ] Validate resolution/bitrate transitions and keyframe recovery on the target Android phone.

## Adaptive H.264 reconfiguration milestone (alpha)
- [x] Add hysteresis-based quality-tier control (two degraded samples to step down; five healthy samples to step up).
- [x] Include receive FPS, RTT, jitter, and observed delivered throughput in quality-tier decisions.
- [x] Measure rolling SVF1 video receive throughput on Android and report it to Windows.
- [x] Add Low / Medium / High H.264 profiles (resolution, bitrate, and capture interval).
- [x] Restart FFmpeg with the selected profile during an active session and announce updated dimensions/bitrate.
- [x] Recreate the Android MediaCodec decoder when H.264 dimensions change.
- [ ] Validate seamless keyframe recovery and quality transitions on the target phone/PC over Wi-Fi and USB.
- [ ] Implement a real link-capacity estimator; delivered throughput alone is not available-bandwidth measurement.


## Stereo H.264 rendering milestone (alpha)
- [x] Decode H.264 once to an Android SurfaceTexture-backed OpenGL external texture.
- [x] Render independent left/right eye viewports from Side-by-Side input.
- [x] Duplicate mono H.264 frames to both eyes without claiming synthesized depth.
- [x] Apply adjustable radial pre-warp independently in both eye viewports.
- [x] Apply adjustable IPD-related viewport inset and SurfaceTexture transform.
- [x] Update SurfaceTexture buffer dimensions when adaptive H.264 profiles change.
- [ ] Validate SBS crop orientation, lens warp direction/strength, IPD comfort, and frame pacing on the target Shinecon phone.
- [ ] Measure glass-to-glass latency and thermal/performance impact during sustained H.264 playback.

- [x] Allow Windows to encode an already-SBS desktop input as H.264 and preserve `layout: side_by_side` through adaptive encoder restarts and JPEG fallback.


## Per-eye optical calibration milestone (alpha)
- [x] Add separate horizontal and vertical optical-center offsets for each eye.
- [x] Apply each eye's radial pre-warp around its own optical center.
- [x] Expose per-eye controls in the immersive calibration panel.
- [x] Add a reset action for lens centers, radial strength, and IPD.
- [ ] Validate optical center values, distortion direction, eye alignment, and comfort on the physical Shinecon headset.
- [ ] Persist calibration values per device after physical validation.
- [x] Persist the Shinecon optical calibration profile locally across app launches (single-device profile; no cloud sync or automatic headset detection).
- [x] Add a shader-generated optical grid/ring/cross test pattern that passes through the same warp as each eye's video.


## Calibração geométrica e perfis de headset (implementado em código)
- O visor H.264 aplica um modelo geométrico radial e tangencial por olho, baseado em coeficientes K1/K2 e P1/P2, além do ajuste radial legado e dos centros ópticos independentes.
- A tela imersiva permite ajustar os coeficientes e salvar vários perfis locais nomeados, incluindo o perfil inicial “Shinecon padrão”.
- Os perfis guardam IPD, intensidade radial, K1/K2, P1/P2 e centros X/Y de cada olho. A seleção restaura os parâmetros; o reset retorna ao perfil padrão.
- Os valores padrão são pontos de partida genéricos, não medições ópticas certificadas do Shinecon. A calibração visual e o conforto precisam ser validados no headset físico.
- A correção geométrica radial/tangencial está disponível nos caminhos H.264/OpenGL e JPEG; o JPEG usa uma malha de 40×40 com inversão iterativa para corresponder à direção do shader.


## Paridade de calibração entre codecs (implementado em código)
- O caminho JPEG usa malha de 40×40 para aplicar o mesmo modelo radial/tangencial K1/K2/P1/P2 e os centros ópticos independentes dos olhos esquerdo e direito.
- A correção H.264/OpenGL e a correção JPEG usam os mesmos coeficientes e limites de ajuste, reduzindo diferenças de geometria ao alternar codecs.
- A malha JPEG aumenta o custo de desenho por quadro; desempenho e qualidade de borda precisam ser medidos em aparelhos reais. Não é uma calibração física automática.

- A grade óptica JPEG usa padrão local com grade, círculos e cruz central, processado pela mesma malha de cada olho.


## Otimização da correção óptica JPEG (implementada em código)
- A malha de distorção JPEG de 40×40 agora é calculada com `drawWithCache` e reutilizada entre quadros.
- O cálculo iterativo inverso (cinco iterações por vértice) só é refeito quando o tamanho da área de desenho ou os parâmetros ópticos mudam; o desenho de cada quadro reutiliza os vértices e o objeto Paint.
- Isso reduz trabalho repetido e alocações na thread de desenho, mas não representa uma medição de FPS nem garante desempenho específico em aparelhos de baixo custo. Validar no Shinecon físico continua pendente.


## Redução de memória do vídeo JPEG Android (implementada em código)
- O decodificador JPEG Android agora solicita `Bitmap.Config.RGB_565` com dithering, pois os quadros JPEG são opacos e não precisam de canal alfa.
- RGB_565 usa aproximadamente 2 bytes por pixel, contra 4 bytes por pixel em ARGB_8888, reduzindo aproximadamente pela metade a memória do bitmap decodificado.
- As opções de decodificação são mantidas e reutilizadas em vez de alocar um objeto de configuração por quadro.
- O caminho SBS ainda cria recortes por olho para o renderizador de malha; a redução de alocações desses recortes e a medição de pressão de memória/FPS em aparelho real permanecem como trabalho futuro.


## Reutilização dos buffers de vídeo JPEG SBS (implementada em código)
- O caminho JPEG Side-by-Side deixou de criar dois novos bitmaps recortados a cada quadro.
- Dois buffers RGB_565 persistentes são criados apenas quando a resolução muda e recebem os recortes esquerdo/direito por desenho Canvas no thread principal.
- A atualização dos buffers ocorre no mesmo thread usado pelo desenho Compose, evitando escrita concorrente enquanto a UI renderiza o quadro anterior.
- O token do quadro invalida o desenho mesmo quando os objetos Bitmap são reutilizados; a malha óptica continua em cache e não é recalculada por quadro.
- Isso reduz alocações e pressão de coleta de lixo no fluxo SBS JPEG. O bitmap completo decodificado ainda é mantido para o preview 2D; medições reais de memória, FPS, temperatura e estabilidade no Shinecon permanecem pendentes.


## Controle de backlog JPEG (implementado em código)
- O callback WebSocket não decodifica mais JPEG diretamente: ele substitui uma referência atômica com o pacote mais recente e retorna ao recebimento.
- Um único worker dedicado consome essa referência; não existe fila ilimitada de quadros JPEG.
- Se um quadro novo chegar durante a decodificação, o resultado antigo é descartado antes de ser publicado na interface e sua memória é liberada.
- A atualização visual continua limitada a um callback pendente no thread principal e preserva a sincronização de timestamp existente.
- O caminho H.264 permanece no decoder MediaCodec e não é afetado por esta política. Latência real, FPS e estabilidade térmica precisam de medição em aparelho físico.


## Proteção contra quadros JPEG inválidos ou excessivos (implementada em código)
- Antes de alocar pixels, o cliente inspeciona as dimensões JPEG em modo bounds-only e rejeita imagens com dimensões inválidas, lado acima de 4096 px ou mais de 12 megapixels.
- Pacotes comprimidos acima de 16 MiB são descartados antes da decodificação.
- Falhas de alocação por falta de memória e erros de decodificação são tratados como descarte do quadro, sem derrubar o worker de vídeo.
- A proteção reduz risco de picos de memória causados por quadros malformados ou inesperadamente grandes; os limites precisam ser reavaliados se o projeto passar a suportar resoluções maiores.
- CI confirma compilação, mas estabilidade e consumo real de memória ainda exigem teste prolongado no telefone alvo.


## Recuperação resiliente do decoder H.264 Android (implementada em código)
- O cliente limita cada access unit H.264 a 8 MiB antes de analisar NALs ou copiar dados para o MediaCodec.
- Falhas de estado do codec, runtime e buffers de entrada incompatíveis reinicializam o decoder e voltam a aguardar um IDR com SPS/PPS.
- A criação/recriação do MediaCodec usa backoff exponencial (250 ms até 8 s), evitando tentativas contínuas a cada quadro quando o dispositivo não consegue iniciar o decoder.
- Após sequência de 12 buffers de entrada indisponíveis, o decoder é reinicializado com backoff; parâmetros SPS/PPS em cache são preservados para a próxima recuperação.
- A renegociação de resolução continua vinculada ao evento stream_info e recriação da superfície/decoder com as dimensões anunciadas pelo host.
- A compilação automatizada ainda precisa confirmar esta alteração; recuperação real depende de teste com diferentes aparelhos, codecs e mudanças de resolução.

## Connection resilience — implementation update

- Android WebSocket connection attempts now have an 8-second TCP/WebSocket connect timeout and a 12-second pairing deadline; timed-out attempts are cancelled and enter the existing bounded exponential reconnect flow.
- OkHttp WebSocket protocol pings run every 15 seconds in addition to the application heartbeat. A failed application ping cancels the stale socket immediately.
- A media watchdog checks every 3 seconds and reconnects when no video frame arrives for 12 seconds, even if the control channel still answers heartbeats.
- Reconnect and disconnect paths cancel both watchdogs and clear frame-rate / throughput measurement state, preventing stale metrics from contaminating the next session.
- Wi-Fi and USB/RNDIS continue to use the same LAN WebSocket endpoint; the app reconnects to the selected host address. Automatic switching between different IPs is not yet implemented.
- CI compilation and physical Wi-Fi/USB interruption tests are still required before considering this validated on hardware.
