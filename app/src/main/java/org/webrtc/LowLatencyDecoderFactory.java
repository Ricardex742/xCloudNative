package org.webrtc;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Bridge for the pinned WebRTC M137 codec wrapper. No vendor flags or reflection. */
public final class LowLatencyDecoderFactory implements VideoDecoderFactory {
  private final EglBase.Context context;
  private final boolean enabled;
  private final Consumer<String> status;
  private final VideoDecoderFactory hardware;
  private final VideoDecoderFactory software;
  private final VideoDecoderFactory platformSoftware;
  private final DecoderRecoveryController recovery;
  private final AvcDecoderTrial avcTrial;
  private final int width;
  private final int height;
  private final DirectVideoTarget direct;
  private final DecoderMeasurements measurements;

  public LowLatencyDecoderFactory(EglBase.Context context, boolean enabled, DecoderRecoveryController recovery, Consumer<String> status) {
    this(context, enabled, recovery, status, null, 0, 0, null, null);
  }

  LowLatencyDecoderFactory(EglBase.Context context, boolean enabled, DecoderRecoveryController recovery,
      Consumer<String> status, AvcDecoderTrial avcTrial, int width, int height,
      DirectVideoTarget direct, DecoderMeasurements measurements) {
    this(context, enabled, recovery, status, new HardwareVideoDecoderFactory(context),
        new SoftwareVideoDecoderFactory(), new PlatformSoftwareVideoDecoderFactory(context), avcTrial, width, height, direct, measurements);
  }

  LowLatencyDecoderFactory(EglBase.Context context, boolean enabled, DecoderRecoveryController recovery,
      Consumer<String> status, VideoDecoderFactory hardware, VideoDecoderFactory software,
      VideoDecoderFactory platformSoftware) {
    this(context, enabled, recovery, status, hardware, software, platformSoftware, null, 0, 0, null, null);
  }

  LowLatencyDecoderFactory(EglBase.Context context, boolean enabled, DecoderRecoveryController recovery,
      Consumer<String> status, VideoDecoderFactory hardware, VideoDecoderFactory software,
      VideoDecoderFactory platformSoftware, AvcDecoderTrial avcTrial, int width, int height,
      DirectVideoTarget direct, DecoderMeasurements measurements) {
    this.context = context;
    this.enabled = enabled;
    this.status = status;
    this.recovery = recovery;
    this.hardware = hardware;
    this.software = software;
    this.platformSoftware = platformSoftware;
    this.avcTrial = avcTrial; this.width = width; this.height = height;
    this.direct = direct; this.measurements = measurements;
  }

  @Override public VideoCodecInfo[] getSupportedCodecs() {
    if (direct != null) {
      return java.util.Arrays.stream(hardware.getSupportedCodecs())
          .filter(codec -> codec.getName().equalsIgnoreCase("H264"))
          .toArray(VideoCodecInfo[]::new);
    }
    // Keep the pinned default factory's order and deduplication.
    Set<VideoCodecInfo> supported = new LinkedHashSet<>();
    Collections.addAll(supported, software.getSupportedCodecs());
    Collections.addAll(supported, hardware.getSupportedCodecs());
    Collections.addAll(supported, platformSoftware.getSupportedCodecs());
    return supported.toArray(new VideoCodecInfo[0]);
  }

  @Override public VideoDecoder createDecoder(VideoCodecInfo codec) {
    if (direct != null) return createDirectDecoder(codec);
    VideoDecoder original = hardware.createDecoder(codec);
    VideoDecoder fallback = software.createDecoder(codec);
    if (fallback == null) fallback = platformSoftware.createDecoder(codec);
    if (original == null) return fallback;
    if (!enabled && avcTrial != null && codec.getName().equalsIgnoreCase("H264")) {
      VideoDecoder routed = null;
      try {
        routed = avcTrial.route(context, codec, width, height, original, hardware, recovery);
      } catch (RuntimeException unavailable) {
        recovery.record("ALTERNATE_CAPABILITIES_UNAVAILABLE");
      }
      if (routed != null) return fallback == null ? routed : new VideoDecoderFallback(fallback, routed);
    }
    VideoDecoder initial = original;
    Supplier<VideoDecoder> normal = () -> hardware.createDecoder(codec);
    Supplier<VideoDecoder> preferred = normal;
    if (codec.getName().equalsIgnoreCase("H264") && (enabled || measurements != null)) {
      try {
        String name = original.getImplementationName();
        MediaCodecInfo chosen = codecInfo(name);
        if (chosen != null) {
          MediaCodecInfo.CodecCapabilities caps = chosen.getCapabilitiesForType("video/avc");
          Integer color = MediaCodecUtils.selectColorFormat(MediaCodecUtils.DECODER_COLOR_FORMATS, caps);
          boolean lowLatency = enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
              caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency);
          if (color != null) {
            normal = () -> createMeasuredDecoder(name, color, false, false);
            preferred = enabled ? () -> createMeasuredDecoder(name, color, true, lowLatency) : normal;
            if (!enabled) initial = normal.get();
          }
        }
      } catch (RuntimeException error) {
        status.accept("Codec: capacidades indisponíveis; decoder padrão");
      }
    }
    VideoDecoder recoverable = preferred == normal
        ? new RecoverableVideoDecoder(normal, null, recovery, initial)
        : new RecoverableVideoDecoder(preferred, normal, recovery);
    // The JNI fallback must contain only a software decoder for this exact format.
    return fallback == null ? recoverable : new VideoDecoderFallback(fallback, recoverable);
  }

  private VideoDecoder createDirectDecoder(VideoCodecInfo codec) {
    if (!direct.available()) return null;
    if (!codec.getName().equalsIgnoreCase("H264")) {
      direct.fail("CODEC_UNSUPPORTED");
      return null;
    }
    try {
      VideoDecoder candidate = hardware.createDecoder(codec);
      if (candidate != null) {
        String name;
        try { name = candidate.getImplementationName(); }
        finally { candidate.release(); }
        MediaCodecInfo chosen = codecInfo(name);
        if (chosen != null && HardwareCodecSupport.directAvcCandidate(chosen)) {
          // Declarations for 60 fps are often incomplete on older TVs. Let the
          // actual stream and Surface decide instead of rejecting slower sources.
          String declared = "unknown";
          try {
            MediaCodecInfo.VideoCapabilities video = chosen.getCapabilitiesForType("video/avc").getVideoCapabilities();
            if (video != null && width > 0 && height > 0) {
              declared = Boolean.toString(video.areSizeAndRateSupported(width, height, 60.0));
            }
          } catch (RuntimeException unavailable) { /* best-effort diagnostic */ }
          status.accept("DIRECT_CODEC/" + name + " identification=" +
              (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ? "ANDROID" : "LEGACY") +
              " declared_" + width + "x" + height + "_60=" + declared);
          return new RecoverableVideoDecoder(
              () -> new DirectSurfaceVideoDecoder(name, direct, measurements), null, recovery);
        }
      }
      direct.fail("NO_HARDWARE_AVC");
    } catch (RuntimeException error) {
      direct.fail("CAPABILITIES");
    }
    return null;
  }

  private static MediaCodecInfo codecInfo(String name) {
    for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
      if (!info.isEncoder() && info.getName().equals(name)) return info;
    }
    return null;
  }

  private VideoDecoder createMeasuredDecoder(String name, int color, boolean realtime, boolean lowLatency) {
    MediaCodecWrapperFactory wrappers = new MediaCodecWrapperFactoryImpl();
    java.util.concurrent.atomic.AtomicReference<RealtimeDecoderCodec> configured = new java.util.concurrent.atomic.AtomicReference<>();
    return new AndroidVideoDecoder(codecName -> {
      RealtimeDecoderCodec wrapper = new RealtimeDecoderCodec(
          wrappers.createByCodecName(codecName), realtime, lowLatency, status, measurements);
      configured.set(wrapper);
      return wrapper;
    }, name, VideoCodecMimeType.H264, color, context) {
      @Override public VideoCodecStatus initDecode(Settings settings, Callback callback) {
        return super.initDecode(settings, (frame, elapsed, qp) -> {
          RealtimeDecoderCodec wrapper = configured.get();
          Integer time = measurements != null && wrapper != null ? wrapper.frameDecodeMs(frame.getTimestampNs()) : elapsed;
          callback.onDecodedFrame(frame, time, qp);
        });
      }
    };
  }
}
