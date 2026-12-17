package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Specializes disabled filters out of the shader; sample positions always use high precision. */
public final class TreatmentShaderDrawer implements RendererCommon.GlDrawer {
  public static String asset(Context context,String name) {
    try(java.io.InputStream stream=context.getAssets().open("enhancement/"+name)) {
      java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
      byte[] buffer=new byte[4096];int n;
      while((n=stream.read(buffer))!=-1) out.write(buffer,0,n);
      return new String(out.toByteArray(),StandardCharsets.UTF_8);
    } catch(IOException error) { throw new IllegalStateException("Image shader unavailable: "+name,error); }
  }
  private final Parameters values;
  private final String source;
  private GlGenericDrawer drawer;
  private int features=-1;
  static final int NATIVE=128, SIMPLE=256, FULL_SHARPNESS=512, TONE_SHIFT=10;
  private static final int ECONOMY = 1 << 12;
  static final int PEAK_PROFILE = 1 << 13;
  private final boolean television;
  private boolean economyFinish;
  void setEconomyFinish(boolean enabled) { economyFinish=enabled; }

  static int economyMask(int mask, boolean enabled) {
    // Only native-grid single-pass curves with simple sharpening. Never replace
    // a manual operation, a wide detail pass, or the no-sharpness single read.
    return enabled && (mask & (NATIVE|SIMPLE|48)) == (NATIVE|SIMPLE|16) ? mask|ECONOMY : mask;
  }
  public TreatmentShaderDrawer(Context context) { this(context,false); }
  TreatmentShaderDrawer(Context context,boolean television) {
    this.television=television;
    values=new Parameters();
    source=LabDetailShader.expand(asset(context,"spatial.glsl").replace("/* ADAPTIVE_SHARPEN */",asset(context,"adaptive.glsl")));
  }
  static int featureMask(TreatmentOptions options) {
    return (options.cleanup>0?1:0)|(options.deband>0?2:0)|(options.chroma>0?4:0)|(options.antialias>0?8:0)
        |(options.tone!=0?16:0)|(options.toneDetail?32:0);
  }
  static int featureMask(TreatmentOptions options,boolean television,boolean finish,float sharpness) {
    int mask=featureMask(options);
    // Never skip a requested neighborhood operation to qualify for the single-sample grade.
    return television && finish && mask==16 && sharpness==0 ? mask|64 : mask;
  }
  static String fragment(String source,GlGenericDrawer.ShaderType type,boolean singleSample) {
    String code=GlGenericDrawer.createFragmentShaderString(source,type)
        .replace("precision mediump float;","precision highp float;")
        .replace("varying vec2 tc;","varying highp vec2 tc;");
    // Extension directives must precede the precision declaration emitted by WebRTC.
    if(!singleSample) return code;
    return "#ifdef GL_OES_standard_derivatives\n#extension GL_OES_standard_derivatives : enable\n"+
        "#define TV_SINGLE_SAMPLE 1\n#endif\n"+code;
  }
  static String specialize(String source,int mask) {
    return "\n#define SPATIAL_CLEANUP "+((mask&1)!=0?1:0)+"\n#define SPATIAL_DEBAND "+((mask&2)!=0?1:0)+
      "\n#define SPATIAL_CHROMA "+((mask&4)!=0?1:0)+"\n#define SPATIAL_ANTIALIAS "+((mask&8)!=0?1:0)+
      "\n#define SDR_TONE "+((mask&16)!=0?1:0)+"\n#define SDR_DETAIL "+((mask&32)!=0?1:0)+"\n"+source;
  }
  static int nativeMask(int mask, TreatmentOptions options, boolean finish, boolean dither,
                        int sharpeningMode, float sharpness) {
    if (!finish || dither) return mask;
    if (mask == 80) return mask | (options.tone << TONE_SHIFT);
    if (sharpness <= 0 || (mask & ~48) != 0) return mask;
    // The fine-detail term is exactly zero at 100% without wide detail taps.
    int full = sharpness == 1f && mask == 16 ? FULL_SHARPNESS : 0;
    return mask | NATIVE | full | (sharpeningMode == 0 ? SIMPLE : 0) | (options.tone << TONE_SHIFT);
  }
  // Only the compact, full-strength preset with neutral manual controls is constant.
  // Auto cleanup and the scene key remain live, including on interpolated RGB frames.
  static int profileMask(int mask, TreatmentOptions options, float saturation, float brightness, float contrast) {
    int required=NATIVE|SIMPLE|FULL_SHARPNESS;
    return (mask & (required|ECONOMY))==required && options.toneIntensity==100 &&
        saturation==1f && brightness==0f && contrast==0f ? mask|PEAK_PROFILE : mask;
  }
  // The 1x1 meter and its exposure terms are uniform across the entire frame.
  // Fetch them at the four vertices instead of at every Full HD fragment.
  static String nativeVertex(int mask) {
    if ((mask & 16) == 0) return Fsr1Drawer.copyVertexShader();
    String exposure = ((mask >> TONE_SHIFT)&3) == TreatmentOptions.TONE_HDR ? "" :
        "scene_params.rg=vec2(1.-smoothstep(.10,.43,scene.r),smoothstep(.47,.83,scene.r));";
    return """
        varying highp vec2 tc;
        varying highp vec3 scene_params;
        attribute vec4 in_pos, in_tc;
        uniform mat4 tex_mat;
        uniform highp sampler2D scene_key;
        uniform bool use_scene;
        void main(){
          gl_Position=in_pos;
          tc=(tex_mat*in_tc).xy;
          vec3 scene=use_scene?texture2D(scene_key,vec2(.5)).rgb:vec3(.45,0.,0.);
          scene_params=scene;
        """ + exposure + "}\n";
  }
  static String nativeFragment(String code, GlGenericDrawer.ShaderType type, int mask) {
    return specializedFragment(code,type,mask,true);
  }
  static String specializedFragment(String code, GlGenericDrawer.ShaderType type, int mask, boolean reuseQuad) {
    String prefix = (mask & SIMPLE) != 0 ? "#define TV_SIMPLE 1\n" : "";
    // The economy variant runs only after a sustained local deficit on a
    // native-grid TV. Allow half-float color ALU but never round video coordinates.
    if ((mask & ECONOMY) != 0) prefix += "#define TV_ECONOMY 1\n#define SPATIAL_PRECISION mediump\n";
    if ((mask & PEAK_PROFILE) != 0) prefix += "#define TV_PEAK_PROFILE 1\n";
    if ((mask & FULL_SHARPNESS) != 0) prefix += "#define TV_FULL_SHARPNESS 1\n";
    if ((mask & 16) != 0)
      prefix += "#define TV_VERTEX_SCENE 1\n#define TV_CINEMA " + (((mask >> TONE_SHIFT)&3)-1) + ".0\n";
    String shader = prefix + fragment(code,type,(mask&64)!=0);
    // Keep explicit symmetric taps for the simple finish. This avoids dynamic
    // derivative branches, including the fallback reads on coarse-derivative GPUs.
    return (mask & NATIVE) != 0 ? TvNativeShader.fragment(shader,reuseQuad && (mask&SIMPLE)==0) : shader;
  }
  private GlGenericDrawer drawer(boolean nativeGrid) {
    int mask=featureMask(values.options,television,values.finish,values.sharpness);
    // Phones can share the per-vertex scene key and fixed color curve even when
    // the video is scaled. Always sample source neighbors explicitly in that case.
    boolean simpleTone=!television && values.options.tone!=0 && values.sharpeningMode==0;
    int specialized=nativeGrid || simpleTone ? nativeMask(mask,values.options,values.finish,values.dither,
        values.sharpeningMode,values.sharpness) : mask;
    int desired=profileMask(economyMask(specialized,nativeGrid && economyFinish),values.options,
        values.saturation,values.brightness,values.contrast);
    if(drawer==null || desired!=features) {
      if(drawer!=null) drawer.release();
      features=desired;final String code=specialize(source,desired);
      drawer=new GlGenericDrawer(Fsr1Drawer.copyVertexShader(),code,values) {
        @Override GlShader createShader(ShaderType type) {
          if (desired != mask) {
            try {
              return ImageShaderPreparation.compile(nativeVertex(desired),specializedFragment(code,type,desired,nativeGrid));
            } catch (RuntimeException unsupported) {
              // Cache the standard program for this variant if the driver rejects specialization.
            }
          }
          String fragment=TreatmentShaderDrawer.fragment(code,type,(desired&64)!=0);
          return ImageShaderPreparation.compile(Fsr1Drawer.copyVertexShader(),fragment);
        }
      };
    }
    return drawer;
  }
  public void configure(TreatmentOptions options,int sharpness,int saturation,int brightness,int contrast,boolean finish) {
    configure(options,sharpness,saturation,brightness,contrast,finish,0);
  }
  public void configure(TreatmentOptions options,int sharpness,int saturation,int brightness,int contrast,boolean finish,int simpleSharpness) {
    values.options=options;
    boolean adaptive = options.sharpening != 0 && sharpness > 0;
    values.sharpness=(!adaptive && simpleSharpness>0?simpleSharpness:sharpness)/100f;
    values.sharpeningMode=adaptive ? options.sharpening : 0;
    values.simpleSharpness=adaptive ? simpleSharpness/100f : 0f;
    values.saturation=saturation/100f;
    values.brightness=brightness/100f;values.contrast=contrast/100f-1f;values.finish=finish;values.dither=options.deband>0;
  }
  void setAutomaticFilter(int percent) { values.automatic=percent/100f; }
  void setSceneActive(boolean active) { values.sceneActive=active; }
  public void setFinalDither(boolean enabled) { values.dither=enabled; }
  @Override public void drawOes(int texture,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    drawer(TvNativeShader.eligible(television,fw,fh,x,y,w,h)).drawOes(texture,matrix,fw,fh,x,y,w,h);
  }
  @Override public void drawRgb(int texture,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    drawer(TvNativeShader.eligible(television,fw,fh,x,y,w,h)).drawRgb(texture,matrix,fw,fh,x,y,w,h);
  }
  @Override public void drawYuv(int[] textures,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    drawer(false).drawYuv(textures,matrix,fw,fh,x,y,w,h);
  }
  @Override public void release() { if(drawer!=null) drawer.release();drawer=null;features=-1; }
  // GLES uniforms belong to a linked program and survive program switches.
  // Keep one snapshot per drawer. Never share it between source and generated textures.
  static final class Parameters implements GlGenericDrawer.ShaderCallbacks {
    TreatmentOptions options=TreatmentOptions.OFF;
    float automatic,sharpness,simpleSharpness,saturation=1,brightness,contrast;
    int sharpeningMode;
    boolean finish,dither,sceneActive;
    GlShader shader;
    private TreatmentOptions sentOptions;
    private float sentAutomatic,sentSharpness,sentSimple,sentSaturation,sentBrightness,sentContrast;
    private int sentMode;
    private boolean sentFinish,sentDither,sentScene;
    boolean needsUpload() {
      return options!=sentOptions || automatic!=sentAutomatic || sharpness!=sentSharpness ||
          simpleSharpness!=sentSimple || saturation!=sentSaturation || brightness!=sentBrightness ||
          contrast!=sentContrast || sharpeningMode!=sentMode || finish!=sentFinish ||
          dither!=sentDither || sceneActive!=sentScene;
    }
    void uploaded() {
      sentOptions=options;sentAutomatic=automatic;sentSharpness=sharpness;sentSimple=simpleSharpness;
      sentSaturation=saturation;sentBrightness=brightness;sentContrast=contrast;sentMode=sharpeningMode;
      sentFinish=finish;sentDither=dither;sentScene=sceneActive;
    }
    final java.util.Map<String,Integer> uniforms=new java.util.HashMap<>();
    private int u(String name) {
      Integer old=uniforms.get(name);if(old!=null)return old;
      int value;try { value=shader.getUniformLocation(name); } catch(RuntimeException optimizedOut) { value=-1; } uniforms.put(name,value);return value;
    }
    private void f(String name,float v) { int loc=u(name);if(loc>=0) GLES20.glUniform1f(loc,v); }
    private void i(String name,int v) { int loc=u(name);if(loc>=0) GLES20.glUniform1i(loc,v); }
    @Override public void onNewShader(GlShader shader) { this.shader=shader;uniforms.clear();sentOptions=null; }
    @Override public void onPrepareShader(GlShader shader,float[] m,int fw,int fh,int vw,int vh) {
      if(this.shader!=shader) onNewShader(shader);
      // Crop, orientation and input dimensions can change independently of the preset.
      GLES20.glUniform2f(u("step_x"),m[0]/fw,m[1]/fw);
      GLES20.glUniform2f(u("step_y"),m[4]/fh,m[5]/fh);
      if(!needsUpload()) return;
      f("auto_filter",automatic);
      f("sharpness",sharpness);f("simple_sharpness",simpleSharpness);
      f("saturation",saturation);f("brightness",brightness);f("contrast_adjust",contrast);
      if(options.tone!=0) {
        f("tone_amount",options.toneIntensity/100f);
        f("cinema",options.tone==TreatmentOptions.TONE_CINEMA_DARK ? 2f :
            options.tone==TreatmentOptions.TONE_CINEMA_BRIGHT ? 1f : 0f);
        i("scene_key",3);
        i("use_scene",sceneActive?1:0);
      }
      f("deband",options.deband/100f);
      f("cleanup",options.cleanup/100f);f("chroma",options.chroma/100f);f("detail",0);
      f("antialias",options.antialias/100f);f("debandTaps",options.deband<50?2:4);
      i("selective",1);i("quantize",1);i("finish_image",finish?1:0);i("finish_dither",dither?1:0);i("sharpen_mode",sharpeningMode);
      uploaded();
    }
  }
}
