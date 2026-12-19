package org.webrtc;

import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaCodecList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Probes the exact hardware implementation selected by the pinned WebRTC factory, without starting it. */
public final class HardwareCodecSupport {
  private HardwareCodecSupport() {}
  /** Before Android 10 the pinned WebRTC factory classifies codecs by implementation name.
   * A match is only a candidate. Surface configuration and the first output still have to succeed. */
  public static boolean directAvcCandidate(MediaCodecInfo info) {
    if (info.isEncoder()) return false;
    boolean avc = false;
    for (String type : info.getSupportedTypes()) avc |= "video/avc".equalsIgnoreCase(type);
    if (!avc) return false;
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
      return info.isHardwareAccelerated() && !info.isSoftwareOnly();
    }
    String name = info.getName().toLowerCase(Locale.ROOT);
    return MediaCodecUtils.isHardwareAccelerated(info) && !MediaCodecUtils.isSoftwareOnly(info)
        && !name.startsWith("omx.ffmpeg.") && !name.startsWith("c2.google.")
        && !name.contains(".sw.") && !name.contains(".software.");
  }

  public static final class Probe {
    public final VideoCodecInfo codec;
    public final String decoder;
    public final String status;
    Probe(VideoCodecInfo codec,String decoder,String status) { this.codec=codec;this.decoder=decoder;this.status=status; }
    public boolean available() { return codec!=null; }
    public String description() { return status+(decoder==null?"":" | "+decoder); }
  }
  private static Probe missing(String status) { return new Probe(null,null,status); }
  public static boolean basicProfile(VideoCodecInfo codec) {
    if(codec.name.equalsIgnoreCase("H265")) return "1".equals(codec.params.getOrDefault("profile-id","1"));
    if(codec.name.equalsIgnoreCase("VP9")) return "0".equals(codec.params.getOrDefault("profile-id","0"));
    if(codec.name.equalsIgnoreCase("AV1")) return "0".equals(codec.params.getOrDefault("profile","0"));
    return false;
  }
  public static Map<String,String> highParameters(int level,boolean constrained) {
    Map<String,String> p=new HashMap<>(H264MainSupport.parameters(level));
    p.put("profile-level-id",String.format(Locale.ROOT,constrained?"640c%02x":"6400%02x",level));
    return p;
  }
  public static Probe high(EglBase.Context context,int width,int height,int fps,boolean constrained) {
    int level=H264MainSupport.requiredLevel(width,height,fps);
    if(level<0) return missing("size/rate exceeds verified AVC levels");
    try {
      HardwareVideoDecoderFactory factory=new HardwareVideoDecoderFactory(context);
      for(VideoCodecInfo candidate:factory.getSupportedCodecs()) if(candidate.name.equalsIgnoreCase("H264")) {
        Probe p=verify(factory,candidate,"video/avc",MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
            H264MainSupport.androidLevel(level),width,height,fps);
        return p.available()?new Probe(new VideoCodecInfo("H264",highParameters(level,constrained),Collections.emptyList()),p.decoder,"AVC High hardware declared"):p;
      }
      return missing("H264 absent from hardware factory");
    } catch(RuntimeException unavailable) { return missing("hardware capability probe unavailable"); }
  }
  // Android reports bit masks, RFC 7798 uses general_level_idc. A High tier decoder
  // can receive Main tier at the same level. Never advertise Main 10 or invent a level.
  static int hevcLevelId(int level) {
    switch (level) {
      case CodecProfileLevel.HEVCMainTierLevel31: return 93;
      case CodecProfileLevel.HEVCMainTierLevel4: case CodecProfileLevel.HEVCHighTierLevel4: return 120;
      case CodecProfileLevel.HEVCMainTierLevel41: case CodecProfileLevel.HEVCHighTierLevel41: return 123;
      case CodecProfileLevel.HEVCMainTierLevel5: case CodecProfileLevel.HEVCHighTierLevel5: return 150;
      case CodecProfileLevel.HEVCMainTierLevel51: case CodecProfileLevel.HEVCHighTierLevel51: return 153;
      case CodecProfileLevel.HEVCMainTierLevel52: case CodecProfileLevel.HEVCHighTierLevel52: return 156;
      case CodecProfileLevel.HEVCMainTierLevel6: case CodecProfileLevel.HEVCHighTierLevel6: return 180;
      case CodecProfileLevel.HEVCMainTierLevel61: case CodecProfileLevel.HEVCHighTierLevel61: return 183;
      case CodecProfileLevel.HEVCMainTierLevel62: case CodecProfileLevel.HEVCHighTierLevel62: return 186;
      default: return 0;
    }
  }

  static VideoCodecInfo hevcMain(VideoCodecInfo candidate, int levelId) {
    if (levelId == 0 || !candidate.name.equalsIgnoreCase("H265") || !basicProfile(candidate)) return null;
    Map<String, String> params = new HashMap<>(candidate.params);
    params.put("profile-id", "1");
    params.put("tier-flag", "0");
    params.put("tx-mode", "SRST");
    // The pinned Android factory returns empty format parameters. Respect a more
    // restrictive receiver level if a future factory explicitly declares one.
    String limit = params.get("level-id");
    if (limit != null) {
      if (!limit.matches("[1-9][0-9]{0,2}")) return null;
      levelId = Math.min(levelId, Integer.parseInt(limit));
    }
    params.put("level-id", Integer.toString(levelId));
    return new VideoCodecInfo("H265", params, Collections.emptyList());
  }

  public static Probe alternative(EglBase.Context context,String name,int width,int height,int fps) {
    if(width<=0 || height<=0 || fps<=0) return missing("invalid dimensions");
    try {
      HardwareVideoDecoderFactory factory=new HardwareVideoDecoderFactory(context);
      for(VideoCodecInfo candidate:factory.getSupportedCodecs()) if(candidate.name.equalsIgnoreCase(name) && basicProfile(candidate)) {
        String mime;int profile;
        switch(name.toUpperCase(Locale.ROOT)) {
          case "H265":mime="video/hevc";profile=MediaCodecInfo.CodecProfileLevel.HEVCProfileMain;break;
          case "VP9":mime="video/x-vnd.on2.vp9";profile=MediaCodecInfo.CodecProfileLevel.VP9Profile0;break;
          case "AV1":mime="video/av01";profile=1;break; // AV1ProfileMain8 (API 29 constant), no API 29 call.
          default:return missing("unsupported experiment");
        }
        return verify(factory,candidate,mime,profile,0,width,height,fps);
      }
      return missing(name+" absent from hardware factory");
    } catch(RuntimeException unavailable) { return missing("hardware capability probe unavailable"); }
  }
  private static Probe verify(HardwareVideoDecoderFactory factory,VideoCodecInfo candidate,String mime,
      int profile,int level,int width,int height,int fps) {
    VideoDecoder decoder=factory.createDecoder(candidate);
    if(decoder==null) return missing("hardware decoder not created");
    String selected;
    try { selected=decoder.getImplementationName(); } finally { decoder.release(); }
    for(MediaCodecInfo info:new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
      if(info.isEncoder() || !info.getName().equals(selected)) continue;
      if(!MediaCodecUtils.isHardwareAccelerated(info) || MediaCodecUtils.isSoftwareOnly(info)) return missing("software decoder excluded");
      MediaCodecInfo.CodecCapabilities caps=info.getCapabilitiesForType(mime);
      boolean declared=false;
      int hevcLevel = 0;
      for (CodecProfileLevel p : caps.profileLevels) {
        if (p.profile != profile || p.level < level) continue;
        declared = true;
        if (mime.equals("video/hevc")) hevcLevel = Math.max(hevcLevel, hevcLevelId(p.level));
      }
      if(!declared) return new Probe(null,selected,"profile/level not declared");
      if(caps.getVideoCapabilities()==null || !caps.getVideoCapabilities().areSizeAndRateSupported(width,height,fps))
        return new Probe(null,selected,"requested size/rate not declared");
      if (mime.equals("video/hevc")) {
        VideoCodecInfo main = hevcMain(candidate, hevcLevel);
        if (main == null) return new Probe(null, selected, "HEVC Main level not declared");
        return new Probe(main, selected, "HEVC Main hardware, level-id=" + main.params.get("level-id"));
      }
      return new Probe(candidate,selected,"hardware profile and size/rate declared");
    }
    return missing("selected hardware implementation not found");
  }
}
