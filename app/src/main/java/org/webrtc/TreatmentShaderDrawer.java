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
  // One bounded pool per spatial pass, owned exclusively by its EGL thread.
  // Recently used decoder and interpolated variants keep distinct uniform locations.
  static final int NORMAL_LIMIT=6, COMPACT_LIMIT=3;
  private final Variant[] variants;
  private volatile int limit, size, misses, reuses, evictions;
  private Parameters values=new Parameters();
  private final String source;
  static final int NATIVE=128, SIMPLE=256, FULL_SHARPNESS=512, TONE_SHIFT=10;
  private static final int ECONOMY = 1 << 12;
  static final int PEAK_PROFILE = 1 << 13;
  static final int GRADE_ONLY = 1 << 14;
  static final int LIGHT_RCAS = 1 << 15;
  static final int AXIS_PEAK = 1 << 20;
  static final int SLIDER_PROFILE = 1 << 21;
  static final int TABLE_READ=1 << 26, LIGHT_PEAK=1 << 27, VOLUME_READ=1 << 28;
  static int lightMask(int mask,float sharp,float manual,float saturation,float brightness,float contrast) {
    int required=NATIVE|LIGHT_RCAS;
    return (mask&required)==required && sharp==1f && manual==1f && saturation==1f &&
        brightness==0f && contrast==0f ? mask|LIGHT_PEAK : mask;
  }
  private static final int LAB_FINISH=1 << 16, LAB_HISTORY=1 << 17;
  private static final int SHARED_CINEMA=1 << 18, NO_AUTO=1 << 19;
  private final Context context;
  private String labSource;
  private final boolean television;
  private boolean economyFinish,uhd;
  private Boolean packedLight;
  // G-series Mali can issue paired half-float arithmetic. A GLES precision
  // declaration alone says nothing about throughput on other renderers.
  static boolean supportsPackedLight(String renderer) {
    return renderer!=null && renderer.startsWith("Mali-G");
  }
  private boolean packedLight() {
    if(packedLight==null) packedLight=supportsPackedLight(GLES20.glGetString(GLES20.GL_RENDERER));
    return packedLight;
  }
  void setUhdSource(boolean enabled) { uhd=enabled; }
  private TvGradeTable table;
  private boolean readTable,tableRejected;
  // Called only for a single pass into the 1080p source of Auto UHD.
  // Rebuild only when the caller owns the saved framebuffer and a new meter sample.
  boolean prepareTable(boolean sampled,long revision,int target) {
    if(tableRejected) return false;
    if(table==null) table=new TvGradeTable();
    readTable=table.bind(source,values.options.tone,sampled,revision,target);
    return readTable && sampled;
  }
  void endTable() {
    if(readTable) {
      readTable=false;
      table.unbind();
      // Stop rebuilding a table the driver could not sample.
      if(variants[0]!=null && variants[0].rejectedTable) {
        if(table.isVolume()) table.rejectVolume();
        else {
          tableRejected=true;
          releaseTable();
        }
      }
    }
  }
  long tableBytes() { return table==null?0:table.bytes(); }
  void releaseTable() {
    if(table!=null) table.release();
    table=null;
  }
  void setEconomyFinish(boolean enabled) { economyFinish=enabled; }

  static int economyMask(int mask, boolean enabled) {
    // Only native-grid single-pass curves with simple sharpening. Never replace
    // a manual operation, a wide detail pass, or the no-sharpness single read.
    return enabled && (mask & (NATIVE|SIMPLE|48)) == (NATIVE|SIMPLE|16) ? mask|ECONOMY : mask;
  }
  // Both cinema grades have the same samples and exposure. Keep a single
  // linked program per input and quality level, with night as a draw uniform.
  static int tvMask(int mask) {
    int required=NATIVE|SIMPLE|16;
    int tone=(mask >> TONE_SHIFT)&3;
    if ((mask & (required|32))!=required ||
        (tone!=TreatmentOptions.TONE_CINEMA_BRIGHT && tone!=TreatmentOptions.TONE_CINEMA_DARK)) return mask;
    return (mask & ~(3<<TONE_SHIFT)) | (TreatmentOptions.TONE_CINEMA_BRIGHT<<TONE_SHIFT) | SHARED_CINEMA;
  }
  // An inactive cleanup must not cost a full second edge calculation.
  // Keep all positive strengths on the same program, including live changes.
  static int cleanupMask(int mask, float amount) {
    if (amount<=0f && (mask & (NATIVE|LIGHT_RCAS))==(NATIVE|LIGHT_RCAS)) return mask|NO_AUTO;
    return amount<=0f && (mask & (NATIVE|SIMPLE|ECONOMY))==(NATIVE|SIMPLE) ? mask|NO_AUTO : mask;
  }
  // The comparison reference only requires its current program.
  public TreatmentShaderDrawer(Context context) { this(context,false,1); }
  TreatmentShaderDrawer(Context context,boolean television) { this(context,television,NORMAL_LIMIT); }
  TreatmentShaderDrawer(Context context,boolean television,int capacity) {
    this.context=context;
    this.television=television;
    limit=capacity;
    variants=new Variant[capacity];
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
    // These are invariant for the Android spatial pass. Wide reconstruction
    // and SDR local contrast are separate controls with their own programs.
    return "\n#define SPATIAL_APP 1\n#define SPATIAL_CLEANUP "+((mask&1)!=0?1:0)+"\n#define SPATIAL_DEBAND "+((mask&2)!=0?1:0)+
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
  // Specialize by operation, never by the slider value. A source pass
  // ahead of Lab/FSR/history does not sharpen a second time.
  private static final int ADV_SOURCE=1<<22, ADV_SIMPLE=2<<22, ADV_RCAS=3<<22, ADV_USM=4<<22;
  private static final int ADV_MASK=7<<22, ADV_BLEND=1<<25;
  static int advancedMask(int mask, boolean finish, int mode, float simple) {
    if ((mask & 15)==0) return mask;
    if (!finish) return mask|ADV_SOURCE;
    if (mode==0) return mask|ADV_SIMPLE;
    return mask|(mode==1?ADV_RCAS:ADV_USM)|(simple>0?ADV_BLEND:0);
  }
  static String advancedShader(String code,int mask) {
    int kind=mask&ADV_MASK;
    if (kind==0) return code;
    int mode=kind==ADV_RCAS?1:kind==ADV_USM?2:0;
    return "\n#define ADV_SHARPEN "+mode+"\n#define ADV_FINISH "+(kind==ADV_SOURCE?"false":"true")+
        ((mask&ADV_BLEND)==0?"\n#define ADV_SINGLE 1":"")+"\n"+code;
  }
  // Only the compact, full-strength preset with neutral manual controls is constant.
  // Auto cleanup and the scene key remain live, including on interpolated RGB frames.
  static int profileMask(int mask, TreatmentOptions options, float saturation, float brightness, float contrast) {
    int required=NATIVE|SIMPLE|FULL_SHARPNESS;
    // Economy removes optional cleanup. Keep the packed profile and vertex
    // exposure at full strength, instead of falling back to per-pixel work.
    if ((mask & required)!=required || options.toneIntensity!=100 ||
        saturation!=1f || brightness!=0f || contrast!=0f) return mask;
    if ((mask & ECONOMY)!=0) mask=(mask & ~ECONOMY)|NO_AUTO;
    return mask|PEAK_PROFILE;
  }
  static int tableMask(int mask,boolean volume) {
    // The stored correction is independent of intensity. Below full
    // sharpness the analytic curve also needs a local detail residual.
    int required=FULL_SHARPNESS|AXIS_PEAK;
    if((mask&required)!=required || (mask&(PEAK_PROFILE|SLIDER_PROFILE))==0) return mask;
    return mask|TABLE_READ|(volume?VOLUME_READ:0);
  }

  // Keep the controls live without neutral adjustments per pixel.
  static int sliderMask(int mask, float saturation, float brightness, float contrast) {
    int required = NATIVE | SIMPLE | 16;
    if ((mask & (required | 32 | PEAK_PROFILE)) != required ||
        saturation != 1f || brightness != 0f || contrast != 0f) return mask;
    if ((mask & ECONOMY) != 0) mask = (mask & ~ECONOMY) | NO_AUTO;
    return mask | SLIDER_PROFILE;
  }
  // The vertex and volume writers must weight the same meter sample identically.
  static String sceneWeights(boolean hdr,boolean peak) {
    String exposure = hdr ? "" :
        "scene_params.rg=vec2(1.-smoothstep(.10,.43,scene.r),smoothstep(.47,.83,scene.r));";
    // Only the aligned peak pair consumes preweighted shadow, highlight
    // and chroma coefficients. The meter and its history stay unchanged.
    if (peak) exposure += hdr ?
        "scene_params=vec3(.60*scene.g,.76*scene.b,1.-.48*scene.b);" :
        "film_params=vec2(-.12,.592)-night*vec2(.478,.14);" +
        "scene_params*=vec3(mix(.25,.24,night),.28,.045);";
    return exposure;
  }

  static String nativeVertex(int mask) {
    if((mask&VOLUME_READ)!=0) return TvGradeVolume.vertex(nativeVertex(mask,false));
    return nativeVertex(mask,false);
  }
  static String nativeVertex(int mask,boolean tableWriter) {
    if ((mask & 16) == 0) {
      // The light profile has no exposure or scene texture. For an aligned
      // external frame the same cross can be prepared at the four vertices.
      if ((mask & (LIGHT_PEAK|AXIS_PEAK)) == (LIGHT_PEAK|AXIS_PEAK))
        return """
            uniform highp vec2 step_x,step_y;
            varying highp vec4 cross_uv;
            varying highp vec2 tc;
            attribute vec4 in_pos,in_tc;
            uniform mat4 tex_mat;
            void main(){
              gl_Position=in_pos;
              tc=(tex_mat*in_tc).xy;
              cross_uv=tc.xyxy+vec4(-step_x.x,-step_y.y,step_x.x,step_y.y);
            }
            """;
      return Fsr1Drawer.copyVertexShader();
    }
    boolean hdr = ((mask >> TONE_SHIFT)&3) == TreatmentOptions.TONE_HDR;
    boolean peak = (mask & AXIS_PEAK)!=0;
    String exposure=sceneWeights(hdr,peak);
    String preset = peak && !hdr ?
        "uniform highp float night;\nvarying mediump vec2 film_params;\n" : "";
    // Axis-aligned TV OES: the four neighbor coordinates are affine over
    // the whole quad. Keep full precision and the original sampling grid.
    // RGB variants do not consume the varying, so it is linked out there.
    if (peak) {
      preset+="uniform highp vec2 step_x,step_y;\nvarying highp vec4 cross_uv;\n";
      exposure+="cross_uv=tc.xyxy+vec4(-step_x.x,-step_y.y,step_x.x,step_y.y);";
    }
    return preset + """
        varying highp vec2 tc;
        varying highp vec3 scene_params;
        attribute vec4 in_pos, in_tc;
        uniform mat4 tex_mat;
        uniform highp sampler2D scene_key;
        uniform bool use_scene;
        void main(){
          gl_Position=in_pos;
        """ + (tableWriter?"tc=.5*in_pos.xy+.5;":"tc=(tex_mat*in_tc).xy;") + """

          vec3 scene=use_scene?texture2D(scene_key,vec2(.5)).rgb:vec3(.45,0.,0.);
          scene_params=scene;
        """ + exposure + "}\n";
  }
  static String nativeFragment(String code, GlGenericDrawer.ShaderType type, int mask) {
    return specializedFragment(code,type,mask,true);
  }
  static String specializedFragment(String code, GlGenericDrawer.ShaderType type, int mask, boolean reuseQuad) {
    String prefix = (mask & SIMPLE) != 0 ? "#define TV_SIMPLE 1\n" : "";
    if ((mask & TABLE_READ) != 0) prefix += "#define TV_TABLE_READ 1\n";
    if ((mask & GRADE_ONLY) != 0) prefix += "#define TV_GRADE_ONLY 1\n";
    // nativeMask already checked finish, positive sharpening and no dither.
    // Keep these guarantees out of the scaled, lab and fallback programs.
    if (reuseQuad && (mask & (NATIVE|SIMPLE)) == (NATIVE|SIMPLE))
      prefix += "#define TV_FIXED_FINISH 1\n";
    // Pack bounded color weights on the native TV grid only. Keep coordinates,
    // neighborhood luma and exposure at high precision. No extra render target.
    if (reuseQuad && (mask & (PEAK_PROFILE|SLIDER_PROFILE)) != 0)
      prefix += "#define TV_PACKED_GRADE 1\n#define SPATIAL_PRECISION mediump\n";
    if ((mask & AXIS_PEAK) != 0) prefix += "#define TV_AXIS_PEAK 1\n";
    if ((mask & SLIDER_PROFILE) != 0) prefix += "#define TV_SLIDER_PROFILE 1\n";
    if ((mask & NO_AUTO) != 0) prefix += "#define TV_NO_AUTO 1\n";
    if ((mask & LIGHT_RCAS) != 0) {
      prefix += "#define LIGHT_RCAS 1\n";
      if ((mask&LIGHT_PEAK)!=0)
        prefix += "#define TV_LIGHT_PEAK 1\n#define SPATIAL_PRECISION mediump\n";
      // No divergent quad fallback or RGB equality checks on the TV grid.
      // A zero manual amount already has zero weight in light_params.
      if (reuseQuad && (mask & NATIVE) != 0) {
        prefix += "#define TV_FIXED_FINISH 1\n";
        if (type == GlGenericDrawer.ShaderType.OES) prefix += "#define TV_EXTERNAL_EDGE 1\n";
      }
    }
    // The simple residual is already zero on flat pixels. Four RGB equality
    // checks here would branch for each fragment in the full-screen pass.
    if (reuseQuad && (mask & (SIMPLE|ECONOMY|48)) == (SIMPLE|16) && type == GlGenericDrawer.ShaderType.OES)
      prefix += "#define TV_EXTERNAL_EDGE 1\n";
    if ((mask & SHARED_CINEMA) != 0) prefix += "#define TV_SHARED_CINEMA 1\n";
    // The economy variant runs only after a sustained local deficit on a
    // native-grid TV. Allow half-float color ALU but never round video coordinates.
    if ((mask & ECONOMY) != 0) prefix += "#define TV_ECONOMY 1\n#define SPATIAL_PRECISION mediump\n";
    if ((mask & PEAK_PROFILE) != 0) prefix += "#define TV_PEAK_PROFILE 1\n";
    if ((mask & FULL_SHARPNESS) != 0) prefix += "#define TV_FULL_SHARPNESS 1\n";
    if ((mask & 16) != 0)
      prefix += "#define TV_VERTEX_SCENE 1\n#define TV_CINEMA " + (((mask >> TONE_SHIFT)&3)-1) + ".0\n";
    String shader = prefix + fragment(code,type,(mask&64)!=0);
    // Keep all five external fetches in one precision through the cross.
    // Round together at the boundary of the packed finish, not between taps.
    if ((mask&LIGHT_PEAK)!=0 && type==GlGenericDrawer.ShaderType.OES)
      shader=shader.replace("uniform samplerExternalOES tex;", "uniform mediump samplerExternalOES tex;");
    else if (reuseQuad && (mask & (PEAK_PROFILE|SLIDER_PROFILE|LIGHT_RCAS))!=0 && type==GlGenericDrawer.ShaderType.OES)
      shader=shader.replace("uniform samplerExternalOES tex;", "uniform highp samplerExternalOES tex;");
    // Keep explicit symmetric taps for the simple finish. This avoids dynamic
    // derivative branches, including the fallback reads on coarse-derivative GPUs.
    if((mask & NATIVE)!=0)
      shader=TvNativeShader.fragment(shader,reuseQuad && (mask&(SIMPLE|LIGHT_RCAS))==0);
    return (mask&VOLUME_READ)!=0 ? TvGradeVolume.reader(shader) : shader;
  }
  private static final class Variant extends GlGenericDrawer {
    final Parameters parameters;
    final int features;
    final ShaderType input;
    final boolean specialized, nativeGrid;
    final String code;
    volatile String route="pending";
    boolean rejectedTable;

    Variant(Parameters parameters, String code, ShaderType input, int features, boolean specialized, boolean nativeGrid) {
      super(Fsr1Drawer.copyVertexShader(),code,parameters);
      this.parameters=parameters;
      this.features=features;
      this.input=input;
      this.specialized=specialized;
      this.nativeGrid=nativeGrid;
      this.code=code;
    }
    @Override GlShader createShader(ShaderType type) {
      if ((features&ADV_MASK)!=0) {
        try {
          String shader=fragment(advancedShader(code,features),type,false);
          GlShader program=ImageShaderPreparation.compile(Fsr1Drawer.copyVertexShader(),shader);
          route=type+((features&ADV_MASK)==ADV_SOURCE?"/source":"/spatial");
          return program;
        } catch (RuntimeException unsupported) {
          // Retain the generic uniform path for this driver and input.
        }
      } else if (specialized) {
        try {
          GlShader program;
          try {
            program=ImageShaderPreparation.compile(nativeVertex(features),specializedFragment(code,type,features,nativeGrid));
          } catch (RuntimeException unavailable) {
            if ((features&TABLE_READ)==0) throw unavailable;
            rejectedTable=true;
            // The ordinary grade is still available with the original exposure.
            program=ImageShaderPreparation.compile(nativeVertex(features & ~VOLUME_READ),nativeFragment(code,type,features & ~(TABLE_READ|VOLUME_READ)));
            route=type+((features&SLIDER_PROFILE)!=0?"/slider":"/peak")+"/axis/analytic";
            return program;
          }
          route=type+"/"+(nativeGrid?"native":"scaled")+
              ((features&SHARED_CINEMA)!=0?"/cinema":(features&16)!=0?"/grade":"")+
              ((features&ECONOMY)!=0?"/economy":(features&SLIDER_PROFILE)!=0?
              ((features&VOLUME_READ)!=0?"/slider/axis/volume":(features&TABLE_READ)!=0?"/slider/axis/table":"/slider"):
              (features&VOLUME_READ)!=0?"/peak/axis/volume":(features&TABLE_READ)!=0?"/peak/axis/table":(features&AXIS_PEAK)!=0?"/peak/axis":
               (features&PEAK_PROFILE)!=0?"/peak":"");
          return program;
        } catch (RuntimeException unsupported) {
          // Keep the working generic program for this key if specialization failed.
        }
      }
      GlShader program=ImageShaderPreparation.compile(Fsr1Drawer.copyVertexShader(),fragment(code,type,(features&64)!=0));
      route=type+(specialized?"/fallback":"/generic");
      return program;
    }
  }

  private GlGenericDrawer drawer(GlGenericDrawer.ShaderType input,boolean nativeGrid,float[] matrix,int labMask) {
    int mask=featureMask(values.options,television,values.finish,values.sharpness);
    // Phones can share the per-vertex scene key and fixed color curve even when
    // the video is scaled. Always sample source neighbors explicitly in that case.
    boolean simpleTone=!television && values.options.tone!=0 && values.sharpeningMode==0;
    int specialized=nativeGrid || simpleTone ? nativeMask(mask,values.options,values.finish,values.dither,
        values.sharpeningMode,values.sharpness) : mask;
    // An external scaler still needs the original color pass before RCAS.
    // Key it by curve so its scene texture is fetched at the four vertices.
    if(nativeGrid && mask==16 && !values.finish && !values.dither)
      specialized|=GRADE_ONLY|(values.options.tone<<TONE_SHIFT);
    int desired=profileMask(economyMask(specialized,nativeGrid && economyFinish),values.options,
        values.saturation,values.brightness,values.contrast);
    if(mask==0 && values.finish && !values.dither && values.sharpeningMode==1) desired|=LIGHT_RCAS;
    if(nativeGrid) {
      if(uhd && (desired&LIGHT_RCAS)!=0 && packedLight())
        desired=lightMask(desired,values.sharpness,values.simpleSharpness,values.saturation,values.brightness,values.contrast);
      desired=sliderMask(desired,values.saturation,values.brightness,values.contrast);
      desired=cleanupMask(tvMask(desired),values.automatic);
      boolean lightOes=(desired&LIGHT_PEAK)!=0 && input==GlGenericDrawer.ShaderType.OES;
      if ((lightOes || (desired & (PEAK_PROFILE|SLIDER_PROFILE))!=0) && TvNativeShader.axisAligned(matrix))
        desired|=AXIS_PEAK;
    }
    if(readTable) desired=tableMask(desired,table.isVolume());
    desired=advancedMask(desired,values.finish,values.sharpeningMode,values.simpleSharpness);
    boolean optimized=desired!=mask;
    desired|=labMask;
    // The hot case touches only the first entry, with no allocation or keyed map.
    Variant first=variants[0];
    if(first!=null && first.input==input && first.features==desired) return first;
    int count=size;
    int pos=1;
    while(pos<count && (variants[pos].input!=input || variants[pos].features!=desired)) pos++;
    Variant selected;
    if(pos<count) {
      selected=variants[pos];
      reuses++;
    } else {
      if(count==limit) {
        removeLast();
        count--;
      }
      pos=count;
      String fragment=specialize(source,desired);
      if(labMask!=0) {
        if(labSource==null) labSource=asset(context,"lab-composite.frag");
        String history=(labMask&LAB_HISTORY)==0 ? "" : "#define LAB_TEMPORAL 1\n";
        fragment="#define LAB_FINISH 1\n"+history+fragment+"\n"+labSource;
      }
      selected=new Variant(new Parameters(),fragment,input,desired,optimized,nativeGrid);
      misses++;
    }
    if(pos>0) System.arraycopy(variants,0,variants,1,pos);
    variants[0]=selected;
    if(pos==count) size=count+1;
    selected.parameters.copySettings(values);
    values=selected.parameters;
    return selected;
  }
  private void removeLast() {
    int last=size-1;
    Variant retired=variants[last];
    variants[last]=null;
    size=last;
    evictions++;
    retired.release();
  }
  void trim() {
    releaseTable();
    limit=1;
    while(size>1) removeLast();
  }
  String diagnostics(String label) {
    Variant current=variants[0];
    return label+"/resident="+size+" limit="+limit+" misses="+misses+
        " reuses="+reuses+" evictions="+evictions+(current==null?"":" last="+current.route);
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
  void setLabResidual(int percent) { values.labResidual=percent/100f; }
  void setAutomaticFilter(int percent) { values.automatic=percent/100f; }
  void setSceneActive(boolean active) { values.sceneActive=active; }
  public void setFinalDither(boolean enabled) { values.dither=enabled; }
  @Override public void drawOes(int texture,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    drawer(GlGenericDrawer.ShaderType.OES,TvNativeShader.eligible(television,fw,fh,x,y,w,h),matrix,0).drawOes(texture,matrix,fw,fh,x,y,w,h);
  }
  @Override public void drawRgb(int texture,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    drawer(GlGenericDrawer.ShaderType.RGB,TvNativeShader.eligible(television,fw,fh,x,y,w,h),matrix,0).drawRgb(texture,matrix,fw,fh,x,y,w,h);
  }
  void drawLabFinish(int texture,float[] matrix,int x,int y,int w,int h,int protection,int comparison,
                     boolean history,boolean aligned) {
    GlGenericDrawer combined=drawer(GlGenericDrawer.ShaderType.RGB,false,matrix,LAB_FINISH|(history?LAB_HISTORY:0));
    values.lab=true;
    values.protection=protection;
    values.comparison=comparison;
    values.aligned=aligned;
    combined.drawRgb(texture,matrix,w,h,x,y,w,h);
  }
  @Override public void drawYuv(int[] textures,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    drawer(GlGenericDrawer.ShaderType.YUV,false,matrix,0).drawYuv(textures,matrix,fw,fh,x,y,w,h);
  }
  @Override public void release() {
    releaseTable();
    while(size>0) removeLast();
  }
  // GLES uniforms belong to a linked program and survive program switches.
  // Keep one snapshot per drawer. Never share it between source and generated textures.
  static final class Parameters implements GlGenericDrawer.ShaderCallbacks {
    TreatmentOptions options=TreatmentOptions.OFF;
    float labResidual,automatic,sharpness,simpleSharpness,saturation=1,brightness,contrast;
    int sharpeningMode;
    boolean finish,dither,sceneActive;
    GlShader shader;
    private final TextureSteps steps=new TextureSteps();
    // A lab variant has a distinct program key. Store its state locally so
    // changing the HUD or priming history does not upload the grade again.
    private boolean lab,aligned,sentAligned;
    private int protection,comparison,sentProtection,sentComparison,sentW,sentH;
    private TreatmentOptions sentOptions;
    private float sentLabResidual,sentAutomatic,sentSharpness,sentSimple,sentSaturation,sentBrightness,sentContrast;
    private int sentMode;
    private boolean sentFinish,sentDither,sentScene;
    // Only requested values move between variants. Each program owns its sent
    // snapshot, locations and source axes, including after a decoder transform.
    void copySettings(Parameters from) {
      options=from.options;labResidual=from.labResidual;automatic=from.automatic;sharpness=from.sharpness;
      simpleSharpness=from.simpleSharpness;saturation=from.saturation;
      brightness=from.brightness;contrast=from.contrast;sharpeningMode=from.sharpeningMode;
      finish=from.finish;dither=from.dither;sceneActive=from.sceneActive;
    }
    boolean needsUpload() {
      return options!=sentOptions || labResidual!=sentLabResidual || automatic!=sentAutomatic || sharpness!=sentSharpness ||
          simpleSharpness!=sentSimple || saturation!=sentSaturation || brightness!=sentBrightness ||
          contrast!=sentContrast || sharpeningMode!=sentMode || finish!=sentFinish ||
          dither!=sentDither || sceneActive!=sentScene;
    }
    void uploaded() {
      sentOptions=options;sentLabResidual=labResidual;sentAutomatic=automatic;sentSharpness=sharpness;sentSimple=simpleSharpness;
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
    @Override public void onNewShader(GlShader shader) {
      this.shader=shader;uniforms.clear();sentOptions=null;
      steps.linked(u("step_x"),u("step_y"));
    }
    @Override public void onPrepareShader(GlShader shader,float[] m,int fw,int fh,int vw,int vh) {
      if(this.shader!=shader) onNewShader(shader);
      // Crop, orientation and input dimensions can change independently of the preset.
      steps.upload(m,fw,fh);
      if(lab) {
        if(sentOptions==null) {
          i("source",1);
          i("history_tex",2);
          i("flow_tex",4); // Unit 3 remains the scene meter.
        }
        if(sentOptions==null || sentW!=fw || sentH!=fh) {
          GLES20.glUniform2f(u("frame_size"),fw,fh);
          sentW=fw;sentH=fh;
        }
        if(sentOptions==null || sentProtection!=protection) i("protection",protection);
        if(sentOptions==null || sentComparison!=comparison) i("comparison",comparison);
        if(sentOptions==null || sentAligned!=aligned) i("history_ready",aligned?1:0);
        sentProtection=protection;sentComparison=comparison;sentAligned=aligned;
      }
      if(!needsUpload()) return;
      // Constants for the whole image. Keep the generic uniform path intact
      // if the driver rejected specialization or another filter is enabled.
      if(sharpeningMode==1 && (sentOptions==null || sentMode!=1 ||
          sharpness!=sentSharpness || simpleSharpness!=sentSimple)) {
        int loc=u("light_params");
        if(loc>=0) GLES20.glUniform2f(loc,(float)Math.pow(2.,-2f*(1f-sharpness)),
            simpleSharpness/(sharpness+simpleSharpness));
      }
      f("auto_filter",automatic);
      f("lab_residual",labResidual);
      f("sharpness",sharpness);f("simple_sharpness",simpleSharpness);
      f("saturation",saturation);f("brightness",brightness);f("contrast_adjust",contrast);
      if(options.tone!=0) {
        f("tone_amount",options.toneIntensity/100f);
        f("cinema",options.tone==TreatmentOptions.TONE_CINEMA_DARK ? 2f :
            options.tone==TreatmentOptions.TONE_CINEMA_BRIGHT ? 1f : 0f);
        f("night",options.tone==TreatmentOptions.TONE_CINEMA_DARK ? 1f : 0f);
        i("scene_key",3);
        i("grade_table",4);
        i("use_scene",sceneActive?1:0);
      }
      f("deband",options.deband/100f);
      f("cleanup",options.cleanup/100f);f("chroma",options.chroma/100f);
      f("antialias",options.antialias/100f);f("debandTaps",options.deband<50?2:4);
      i("finish_image",finish?1:0);i("finish_dither",dither?1:0);i("sharpen_mode",sharpeningMode);
      uploaded();
    }
  }
}
