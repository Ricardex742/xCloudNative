package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.Locale;

/** Spatial EASU + RCAS. All GL work stays on EglRenderer's thread, without readback/history. */
public final class Fsr1Drawer implements FsrUpscaler {
  enum Input { OES, RGB, YUV }
  interface Backend {
    void begin();
    default void beginTreatment(int framebuffer,boolean scissor) { begin(); }
    int[] capabilities(); // max texture, max renderbuffer, highp mantissa bits
    void prepare(Fsr1Plan plan);
    void copy(Input kind,int texture,int[] textures,float[] matrix,int fw,int fh,Fsr1Plan plan);
    void easu(Fsr1Plan plan,int x,int y);
    void easuDirect(Input kind,int texture,float[] matrix,Fsr1Plan plan,int x,int y);
    void rcasDirect(Input kind,int texture,float[] matrix,Fsr1Plan plan,int x,int y,float strength,float saturation);
    void discardDirect();
    default void labResidual(float amount) {}
    default void automaticFilter(float amount) {}
    default void profileContrast(float amount) {}
    default void colors(int brightness,int contrast) {}
    default void finishing(int mode,boolean dither,int percent,int simplePercent) {}
    void rcas(Fsr1Plan plan,int x,int y,float strength,float saturation);
    void end();
    void releaseTargets();
    default String nativeStatus() { return ""; }
    default String finishStatus() { return ""; }
    void release();
  }
  private final Backend backend;
  private volatile boolean broken,closed;
  private volatile boolean directRejected;
  private int sourceWidth,sourceHeight,lastWidth=-1,lastHeight=-1,lastOutputWidth,lastOutputHeight;
  private boolean lastDirect,lastNative;
  private int statusMode=-1;
  private final boolean allowReducedRcas;
  private int[] caps;
  private volatile int sharpness=50,saturation=100,brightness=0,contrast=100;
  private float rcasStrength=Fsr1Plan.rcasStrength(sharpness);
  private volatile int finishingMode,simpleSharpness;
  private volatile boolean finishDither,profileContrast;
  private volatile Fsr1Plan plan;
  private ImageGpuTimer timer;
  public void setGpuTimer(ImageGpuTimer timer) { this.timer=timer; }
  public long estimatedTargetBytes() {
    Fsr1Plan p=plan;
    return !broken && !closed && p!=null && p.active() ? p.workingBytes : 0;
  }
  private volatile String status="aguardando vídeo";
  private volatile long frames,totalNs,maxNs;
  public Fsr1Drawer(Context context) { this(context, false); }
  public Fsr1Drawer(Context context,boolean allowReducedRcas) {
    this(new GlesBackend(context.getApplicationContext(),allowReducedRcas,false),allowReducedRcas);
  }
  // Only the top-level video drawer owns the viewport and sampler unit
  // between frames. Generic offscreen callers still get full state restoration.
  public static Fsr1Drawer forVideoSurface(Context context,boolean television) {
    return new Fsr1Drawer(new GlesBackend(context.getApplicationContext(),television,television),television);
  }
  public boolean reversedWindowRows() { return backend instanceof GlesBackend driver && driver.reversedRows; }
  public static Fsr1Drawer forOrientationCheck(Context context,boolean reverse) {
    GlesBackend driver=new GlesBackend(context.getApplicationContext(),false,false);
    driver.windowReversal=reverse;
    return new Fsr1Drawer(driver);
  }
  Fsr1Drawer(Backend backend) { this(backend,false); }
  Fsr1Drawer(Backend backend,boolean allowReducedRcas) {
    this.backend=backend;
    this.allowReducedRcas=allowReducedRcas;
  }
  @Override public void configure(int width,int height,int sharpness,int saturation) {
    sourceWidth=width;sourceHeight=height;
    int amount=Math.max(0,Math.min(100,sharpness));
    if(this.sharpness!=amount) {
      this.sharpness=amount;
      rcasStrength=Fsr1Plan.rcasStrength(amount);
    }
    this.saturation=Math.max(0,Math.min(200,saturation));
  }
  @Override public void setLabResidual(int percent) { backend.labResidual(percent/100f); }
  @Override public void setAutomaticFilter(int percent) { backend.automaticFilter(percent/100f); }
  @Override public void setProfileContrast(boolean enabled) { profileContrast=enabled; }
  @Override public void setSimpleSharpness(int amount) {
    simpleSharpness=Math.max(0,Math.min(100,amount));
  }
  @Override public void setColorAdjustments(int brightness,int contrast) {
    this.brightness=Math.max(-50,Math.min(50,brightness));this.contrast=Math.max(50,Math.min(150,contrast));
  }
  @Override public void setTreatmentFinishing(int mode,boolean dither) {
    finishingMode=Math.max(0,Math.min(2,mode));finishDither=dither;
  }
  @Override public int lastPassCount() { Fsr1Plan current=plan;return current!=null && current.active()?current.passes():0; }
  @Override public boolean drawOes(int t,float[] m,int fw,int fh,int x,int y,int w,int h) {
    return draw(Input.OES,t,null,m,fw,fh,x,y,w,h);
  }
  @Override public boolean drawRgb(int t,float[] m,int fw,int fh,int x,int y,int w,int h) {
    return draw(Input.RGB,t,null,m,fw,fh,x,y,w,h);
  }
  @Override public boolean drawYuv(int[] t,float[] m,int fw,int fh,int x,int y,int w,int h) {
    return draw(Input.YUV,0,t,m,fw,fh,x,y,w,h);
  }
  private boolean draw(Input kind,int texture,int[] textures,float[] matrix,int fw,int fh,int x,int y,int w,int h) {
    return draw(kind,texture,textures,matrix,fw,fh,x,y,w,h,false,0,false);
  }

  // Only the treatment's own aligned RGBA8 buffer qualifies. The two-pixel tolerance
  // for selecting an RCAS plan is not a guarantee of sample-center alignment.
  boolean alignedRcas(int iw,int ih,int x,int y,int w,int h) {
    return !closed && !broken && !directRejected && (sharpness>0 || simpleSharpness>0)
        && sourceWidth==iw && sourceHeight==ih && TvNativeShader.eligible(allowReducedRcas,iw,ih,x,y,w,h);
  }

  // The caller owns the framebuffer and restores GL state in its finally block.
  boolean drawTreatedRgb(int texture,float[] matrix,int fw,int fh,int x,int y,int w,int h,
                         int framebuffer,boolean scissor) {
    return draw(Input.RGB,texture,null,matrix,fw,fh,x,y,w,h,true,framebuffer,scissor);
  }

  private boolean draw(Input kind,int texture,int[] textures,float[] matrix,int fw,int fh,
                       int x,int y,int w,int h,boolean nested,int target,boolean clipped) {
    if(closed || broken) return false;
    boolean direct=kind!=Input.YUV && !directRejected;
    // RCAS samples the full decoded texture on the output grid. A smaller TV Surface
    // needs neither an EASU upscale nor a full-resolution intermediate texture.
    boolean reduced=allowReducedRcas && w<=sourceWidth && h<=sourceHeight && w>0 && h>0;
    // Surface and decoder rounding can disagree by a chroma pair. Sharpen on
    // the output grid without turning genuine phone downscaling into RCAS.
    boolean aligned=(sharpness>0 || simpleSharpness>0) && Fsr1Plan.matchesNativeGrid(sourceWidth,sourceHeight,w,h);
    int gridWidth=reduced||aligned?w:sourceWidth,gridHeight=reduced||aligned?h:sourceHeight;
    boolean nativeRcas=(sharpness>0 || simpleSharpness>0) && gridWidth==w && gridHeight==h;
    boolean easuOnly=sharpness==0 && simpleSharpness==0 && saturation==100 && brightness==0 && contrast==100 && !finishDither;
    boolean changed=plan==null || lastWidth!=sourceWidth || lastHeight!=sourceHeight || lastOutputWidth!=w ||
        lastOutputHeight!=h || lastDirect!=direct || lastNative!=nativeRcas || plan.easuOnly!=easuOnly;
    if(!changed && !plan.active()) return false;
    boolean begun=false;
    long start=System.nanoTime();
    try {
      if(nested) backend.beginTreatment(target,clipped);else backend.begin();
      begun=true;
      if(caps==null) caps=backend.capabilities();
      if(changed) {
        lastWidth=sourceWidth;lastHeight=sourceHeight;lastOutputWidth=w;lastOutputHeight=h;
        lastDirect=direct;lastNative=nativeRcas;
        plan=Fsr1Plan.create(gridWidth,gridHeight,w,h,caps[0],caps[1],caps[2],direct,nativeRcas,easuOnly);
        if(!plan.active()) { status=plan.bypass;backend.releaseTargets();return false; }
      }
      try {
        render(kind,texture,textures,matrix,fw,fh,x,y);
      } catch(RuntimeException directFailure) {
        if(!plan.directInput) throw directFailure;
        // One bounded compatibility retry: never recompile a rejected direct path every frame.
        directRejected=true;lastDirect=false;
        backend.discardDirect();
        plan=Fsr1Plan.create(gridWidth,gridHeight,w,h,caps[0],caps[1],caps[2],false,nativeRcas,easuOnly);
        if(!plan.active()) { status=plan.bypass;backend.releaseTargets();return false; }
        render(kind,texture,textures,matrix,fw,fh,x,y);
      }
      int mode=finishingMode*2+(simpleSharpness>0?1:0);
      if (changed || statusMode!=mode) {
        statusMode=mode;
        status=plan.easuOnly?"ativo EASU (sem nitidez)":mode==0?(plan.nativeRcas?"ativo RCAS nativo (sem EASU)":"ativo EASU + RCAS (denoise)"):
            (plan.nativeRcas?"ativo "+finishingLabel()+" nativo (sem EASU)":"ativo EASU + "+finishingLabel());
      }
      long elapsed=System.nanoTime()-start;
      totalNs+=elapsed;maxNs=Math.max(maxNs,elapsed);frames++;
      return true;
    } catch(RuntimeException error) {
      broken=true;status="retorno à escala padrão: shader/GPU recusou o filtro";
      try { backend.release(); } catch(RuntimeException ignored) { /* Restore the caller's target below. */ }
      return false;
    } finally { if(begun) backend.end(); }
  }
  private void render(Input kind,int texture,int[] textures,float[] matrix,int fw,int fh,int x,int y) {
    Fsr1Plan p=plan;
    backend.prepare(p);
    if(timer!=null) timer.stage(p.nativeRcas ? ImageGpuTimer.Stage.RCAS : ImageGpuTimer.Stage.EASU);
    if(p.easuOnly) {
      if(p.directInput) backend.easuDirect(kind,texture,matrix,p,x,y);
      else {
        backend.copy(kind,texture,textures,matrix,fw,fh,p);
        backend.easu(p,x,y);
      }
      return;
    }
    backend.profileContrast(profileContrast && finishingMode==1 ? sharpness/100f : 0f);
    backend.colors(brightness,contrast);backend.finishing(finishingMode,finishDither,sharpness,simpleSharpness);
    float strength=rcasStrength,sat=saturation/100f;
    if(p.directInput) {
      if(p.nativeRcas) backend.rcasDirect(kind,texture,matrix,p,x,y,strength,sat);
      else {
        backend.easuDirect(kind,texture,matrix,p,0,0);
        if(timer!=null) timer.stage(ImageGpuTimer.Stage.RCAS);
        backend.rcas(p,x,y,strength,sat);
      }
    } else {
      backend.copy(kind,texture,textures,matrix,fw,fh,p);
      if(!p.nativeRcas) backend.easu(p,0,0);
      if(timer!=null) timer.stage(ImageGpuTimer.Stage.RCAS);
      backend.rcas(p,x,y,strength,sat);
    }
  }
  @Override public Stage stage() {
    Fsr1Plan p=plan;
    if (broken) return Stage.FAILED;
    if (p==null || closed) return Stage.PENDING;
    if (!p.active()) return isBypassed() ? Stage.BYPASSED : Stage.FAILED;
    return p.nativeRcas ? Stage.RCAS : p.easuOnly ? Stage.EASU : Stage.EASU_RCAS;
  }
  @Override public boolean isBypassed() {
    Fsr1Plan p=plan;
    return !broken && !closed && p!=null && Fsr1Plan.NO_UPSCALING.equals(p.bypass);
  }
  @Override public String failureReason() {
    if(broken) return status;
    Fsr1Plan p=plan;
    return p!=null && !p.active() && !Fsr1Plan.NO_UPSCALING.equals(p.bypass)?p.bypass:null;
  }
  @Override public String diagnostics() {
    Fsr1Plan p=plan;
    String dimensions=!broken && !closed && p!=null && p.active()?" | "+p.passes()+" passagem(ns) • "+
        (p.directInput?"textura direta":"preparação RGB")+" | "+p.inputWidth+"x"+p.inputHeight+" → "+p.outputWidth+"x"+p.outputHeight+
        String.format(Locale.US," | texturas estimadas %.1f MiB",p.workingBytes/1048576.0):"";
    long count=frames;
    String timing=count==0?"":" | submissão CPU/GL média/pico "+String.format(Locale.US,"%.2f/%.2f ms",totalNs/1e6/count,maxNs/1e6)+" (não mede GPU/tela)";
    return "AMD FSR 1.0.2: "+status+dimensions+" | "+finishingLabel()+" "+sharpness+"%"+
        (simpleSharpness>0?" + nitidez simples "+simpleSharpness+"%":"")+
        (directRejected?" | caminho direto recusado; compatibilidade nesta sessão":"")+
        (!dimensions.isEmpty() && p.nativeRcas && p.directInput ? backend.nativeStatus() : "")+
        (!dimensions.isEmpty() && !p.nativeRcas && !p.easuOnly ? backend.finishStatus() : "")+timing;
  }
  private String finishingLabel() { return finishingMode==2?"USM luminância":finishingMode==1?"RCAS adaptativo":"RCAS"; }
  @Override public void showOriginal() {
    if(closed || broken) return;
    if(plan!=null)backend.releaseTargets();
    plan=null;
    status="pausado na comparação original";
  }
  @Override public void release() { if(closed) return;closed=true;backend.release(); }

  private static final class Sources {
    final String vertex,easu,rcas;
    Sources(Context context) { vertex=read(context,"fullscreen.vert");easu=read(context,"easu.frag");rcas=LabDetailShader.expand(read(context,"rcas.frag")); }
    private static String read(Context context,String file) {
      try(InputStream in=context.getAssets().open("fsr1/"+file);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
        byte[] buffer=new byte[4096];int n;
        while((n=in.read(buffer))!=-1) out.write(buffer,0,n);
        return out.toString("UTF-8");
      } catch(IOException error) { throw new IllegalStateException("Shaders FSR indisponíveis",error); }
    }
  }
  private static Sources cachedSources;
  private static synchronized Sources sources(Context context) {
    if(cachedSources==null) cachedSources=new Sources(context);
    return cachedSources;
  }
  static String copyVertexShader() {
    return "varying highp vec2 tc;\nattribute vec4 in_pos;\nattribute vec4 in_tc;\nuniform mat4 tex_mat;\n"+
        "void main(){gl_Position=in_pos;tc=(tex_mat*in_tc).xy;}\n";
  }
  static String copyFragmentShader(GlGenericDrawer.ShaderType type) {
    return copyFragmentShader(type, "void main(){gl_FragColor=sample(tc);}\n");
  }
  private static String copyFragmentShader(GlGenericDrawer.ShaderType type,String source) {
    return GlGenericDrawer.createFragmentShaderString(source,type)
        .replace("precision mediump float;","precision highp float;")
        .replace("varying vec2 tc;","varying highp vec2 tc;");
  }
  // Only for an aligned, exact 2x expansion of an already oriented 1080p texture.
  // Pull each of the four phases 1/16 texel toward its center. One bilinear
  // fetch, with positive weights, preserves flat fields and cannot add halos.
  // For source coordinate p in texels, p + (.5 - fract(p)) / 4 equals
  // .75*p + .125 + .25*floor(p). Interpolate the affine part in normalized
  // coordinates. The other varying is always 1/4 texel or more from a boundary.
  static String tvDoubleVertex() {
    return "varying highp vec2 grid;\nvarying highp vec2 tc;\n"+
        "attribute vec4 in_pos, in_tc;\nuniform mat4 tex_mat;\n"+
        "void main(){gl_Position=in_pos;vec2 uv=(tex_mat*in_tc).xy;"+
        "const vec2 size=vec2(1920.,1080.);grid=uv*size;tc=.75*uv+.125/size;}\n";
  }
  static String tvDoubleShader() {
    return copyFragmentShader(GlGenericDrawer.ShaderType.RGB,
        "varying highp vec2 grid;\nvoid main(){const vec2 size=vec2(1920.,1080.);"+
        "gl_FragColor=sample(tc+floor(grid)*(.25/size));}\n");
  }
  static String tvDoubleFallback() {
    return copyFragmentShader(GlGenericDrawer.ShaderType.RGB,
        "void main(){const vec2 size=vec2(1920.,1080.);"+
        "vec2 uv=tc+(.5-fract(tc*size))*(.25/size);gl_FragColor=sample(uv);}\n");
  }
  public static RendererCommon.GlDrawer videoCopyDrawer(boolean doubleHd) {
    return new CopyDrawer(doubleHd);
  }

  /** Retain WebRTC's exact samplers/color transform, with full precision in the input copy too. */
  private static final class CopyDrawer extends GlGenericDrawer {
    private final boolean doubleHd;
    CopyDrawer() { this(false); }
    CopyDrawer(boolean doubleHd) {
      super(copyVertexShader(),"void main(){gl_FragColor=sample(tc);}\n",new ShaderCallbacks() {
        @Override public void onNewShader(GlShader shader) {}
        @Override public void onPrepareShader(GlShader shader,float[] m,int fw,int fh,int vw,int vh) {}
      });
      this.doubleHd=doubleHd;
    }
    @Override GlShader createShader(ShaderType type) {
      if (doubleHd && type==ShaderType.RGB) {
        try {
          return ImageShaderPreparation.compile(tvDoubleVertex(),tvDoubleShader());
        } catch (RuntimeException unsupported) {
          return ImageShaderPreparation.compile(copyVertexShader(),tvDoubleFallback());
        }
      }
      return ImageShaderPreparation.compile(copyVertexShader(),copyFragmentShader(type));
    }
  }
  // Constant across the frame. Only evaluated for a nonzero adaptive amount.
  static float manualWeight(float adaptive,float simple,float profile) {
    return simple/(adaptive+simple)*(1f-.48f*profile);
  }
  // EASU already produced a normalized 1:1 RGBA8 grid. The existing full-precision
  // luma program can combine both active sharpeners without a per-fragment division.
  static boolean combinedFinish(Fsr1Plan p,int mode,float adaptive,float simple) {
    return !p.nativeRcas && !p.easuOnly && mode==1 && adaptive>0 && simple>0;
  }
  static String pausedRcasShader(String source) {
    return "#define TV_RCAS_NO_CLEANUP 1\n"+peakRcasShader(source);
  }
  // The OES sampler clamps to the full texture. For a crop, clamping has
  // to happen in source pixel space instead, before applying the matrix.
  static boolean fullDecoderGrid(float[] m) {
    return TvNativeShader.axisAligned(m) &&
        ((m[0]==1f && m[12]==0f) || (m[0]==-1f && m[12]==1f)) &&
        ((m[5]==1f && m[13]==0f) || (m[5]==-1f && m[13]==1f));
  }

  // At full HD all five coordinates are affine. Evaluate the decoder
  // transform at the four corners and interpolate at full precision.
  static String gridVertex() {
    return """
        attribute highp vec2 in_pos;
        uniform highp vec2 source_origin, source_step_x, source_step_y;
        uniform highp float auto_filter;
        varying highp vec2 center_uv;
        varying highp vec4 cross_uv;
        varying highp float auto_chroma;
        void main() {
          gl_Position=vec4(in_pos,0.,1.);
          auto_chroma=min(.8,auto_filter*2.30);
          vec2 step_uv=vec2(source_step_x.x,source_step_y.y);
          center_uv=source_origin+((in_pos+1.)*vec2(960.,540.)-.5)*step_uv;
          cross_uv=center_uv.xyxy+vec4(-step_uv,step_uv);
        }
        """;
  }
  static String gridRcasShader(String source, boolean paused) {
    return "#define TV_RCAS_GRID 1\n"+(paused?pausedRcasShader(source):peakRcasShader(source));
  }
  static String peakRcasShader(String source) {
    return "#define TV_RCAS_PEAK 1\n"+tvRcasShader(source);
  }
  static String tvRcasShader(String source) {
    // Use the same symmetric cross on decoder and RGB frames. Fixed offsets
    // avoid the per-pixel derivative check and conditional fallback texture reads.
    return "#define TV_RCAS 1\n"+TvNativeShader.fragment(source,false)
        .replace("uniform samplerExternalOES source_tex;", "uniform highp samplerExternalOES source_tex;");
  }
  static String directShader(String source,Input kind) {
    if(kind==null) return source;
    if(kind==Input.YUV) throw new IllegalArgumentException("YUV requires RGB preparation");
    return "#define FSR_DIRECT_INPUT 1\n"+(kind==Input.OES?"#define FSR_SOURCE_OES 1\n":"")+source;
  }
  /** Pixel-center transform matches the old RGB preparation, including rotation/crop/mirroring. */
  static void sourceTransform(float[] m,int width,int height,float[] out) {
    out[2]=m[0]/width;out[3]=m[1]/width;out[4]=m[4]/height;out[5]=m[5]/height;
    out[0]=m[12]+out[2]*.5f+out[4]*.5f;out[1]=m[13]+out[3]*.5f+out[5]*.5f;
  }
  // The calibration is specific to a decoder texture enlarged to QHD via
  // an intermediate, then sharpened onto a window. Other paths have their
  // own texture transforms and must not inherit this correction.
  static boolean calibratedWindow(Input kind,Fsr1Plan p,int target) {
    return kind==Input.OES && p.directInput && !p.nativeRcas && !p.easuOnly && target==0 &&
        p.inputWidth==1920 && p.inputHeight==1080 && p.outputWidth==2560 && p.outputHeight==1440;
  }

  // Leave the decoder transform and the EASU sampling grid intact. The
  // correction belongs to the final read of the RGBA8 intermediate only.
  static String windowRcasShader(String fragment, boolean reverse) {
    return reverse ? "#define FSR_WINDOW_FLIP_Y 1\n"+fragment : fragment;
  }
  // Private to a single linked program. GLES keeps its uniforms across program
  // switches, but texture bindings, vertex state and the viewport are context state.
  private static final class Uniform {
    private final int location;
    private float x = Float.NaN, y;

    Uniform(GlShader shader, String name) { location = shader.getUniformLocation(name); }

    void set(float value) {
      if (x == value) return;
      GLES20.glUniform1f(location, value);
      x = value;
    }

    // Only sampler unit zero, small mode indices and boolean flags use this overload.
    void set(int value) {
      if (x == value) return;
      GLES20.glUniform1i(location, value);
      x = value;
    }

    void set(float first, float second) {
      if (x == first && y == second) return;
      GLES20.glUniform2f(location, first, second);
      x = first;
      y = second;
    }
  }

  private enum Finish { STANDARD, LUMA, TV, TV_PEAK, TV_GRID, TV_GRID_PAUSED, TV_PAUSED }
  private static final class Pass {
    final GlShader shader;
    final int position;
    final Uniform texture,input,output,origin,strength,saturation,brightness,contrast;
    final Uniform labResidual,automaticFilter,sourceOrigin,sourceX,sourceY,finishingMode,adaptiveAmount,simpleAmount,profileAmount,manualWeight,dither;
    Pass(Sources source,boolean rcas) { this(source,rcas,null); }
    Pass(Sources source,boolean rcas,Input direct) { this(source,rcas,direct,Finish.STANDARD); }
    final boolean peak,grid;
    Pass(Sources source,boolean rcas,Input direct,Finish finish) { this(source,rcas,direct,finish,false); }
    Pass(Sources source,boolean rcas,Input direct,Finish finish,boolean flipRows) {
      boolean paused=finish==Finish.TV_PAUSED || finish==Finish.TV_GRID_PAUSED;
      grid=finish==Finish.TV_GRID || finish==Finish.TV_GRID_PAUSED;
      peak=paused || grid || finish==Finish.TV_PEAK;
      boolean nativeLuma=finish!=Finish.STANDARD;
      String fragment=directShader(rcas?source.rcas:source.easu,direct);
      if (grid) fragment=gridRcasShader(fragment,paused);
      else if (paused) fragment=pausedRcasShader(fragment);
      else if (peak) fragment=peakRcasShader(fragment);
      else if (nativeLuma) fragment = finish==Finish.TV ? tvRcasShader(fragment) : TvNativeShader.fragment(fragment,false);
      if (rcas && direct==null) fragment=windowRcasShader(fragment,flipRows);
      GlShader s=ImageShaderPreparation.compile(grid?gridVertex():source.vertex,fragment);
      try {
        position=s.getAttribLocation("in_pos");
        texture=new Uniform(s,"source_tex");
        input=peak?null:new Uniform(s,"input_size");
        output=rcas?null:new Uniform(s,"output_size");
        origin=peak?null:new Uniform(s,"viewport_origin");
        manualWeight=nativeLuma && !peak?new Uniform(s,"manual_weight"):null;
        simpleAmount=rcas && !peak?new Uniform(s,"simple_sharpness"):null;
        if (peak) {
          strength=saturation=brightness=contrast=finishingMode=profileAmount=adaptiveAmount=dither=null;
        } else {
          strength=rcas?new Uniform(s,"rcas_strength"):null;
          saturation=rcas?new Uniform(s,"saturation"):null;
          brightness=rcas?new Uniform(s,"brightness"):null;
          contrast=rcas?new Uniform(s,"contrast_adjust"):null;
          finishingMode=rcas && !nativeLuma?new Uniform(s,"sharpening_mode"):null;
          profileAmount=rcas?new Uniform(s,"profile_amount"):null;
          adaptiveAmount=rcas?new Uniform(s,"adaptive_amount"):null;
          dither=rcas?new Uniform(s,"finish_dither"):null;
        }
        labResidual=rcas?new Uniform(s,"lab_residual"):null;
        automaticFilter=paused?null:new Uniform(s,"auto_filter");
        sourceOrigin=direct==null?null:new Uniform(s,"source_origin");
        sourceX=direct==null?null:new Uniform(s,"source_step_x");
        sourceY=direct==null?null:new Uniform(s,"source_step_y");
        shader=s;
      } catch(RuntimeException error) { s.release();throw error; }
    }
  }
  private static final class GlesBackend implements Backend {
    private float brightness,contrast;
    private int finishingMode;private float adaptiveAmount,simpleAmount,profileAmount;private boolean dither;
    private float automatic,labResidual;
    @Override public void labResidual(float amount) { labResidual=amount; }
    @Override public void automaticFilter(float amount) { automatic=amount; }
    @Override public void profileContrast(float amount) { profileAmount=amount; }
    @Override public void finishing(int mode,boolean dither,int percent,int simplePercent) {
      finishingMode=mode;this.dither=dither;adaptiveAmount=percent/100f;simpleAmount=simplePercent/100f;
    }
    @Override public void colors(int brightness,int contrast) { this.brightness=brightness/100f;this.contrast=contrast/100f-1f; }
    private static final FloatBuffer QUAD=GlUtil.createFloatBuffer(new float[]{-1,-1,1,-1,-1,1,1,1});
    private final Context context;
    private final int[] framebuffer=new int[1],viewport=new int[4],activeTexture=new int[1];
    private boolean scissor,blend,boundOes,treatmentTarget;
    private volatile boolean reversedRows;
    private Boolean windowReversal;
    private final float[] transform=new float[6];
    private final Pass[] directEasu=new Pass[2],directRcas=new Pass[2],nativeLumaRcas=new Pass[2];
    private final boolean television;
    // An unsupported vertex path falls back to the pixel-space cross.
    private final Pass[] gridRcas=new Pass[2];
    private boolean gridRejected;
    private final Pass[] peakRcas=new Pass[2],pausedRcas=new Pass[2];
    private boolean pausedRejected;
    private boolean nativeRejected,peakRejected;
    private CopyDrawer copy;
    private GlTextureFrameBuffer input,upscaled;
    private Pass easu;
    private final Pass[] rcas=new Pass[2],combined=new Pass[2];
    private volatile boolean combinedRejected,usedCombined;
    private final boolean videoSurface;
    private boolean targetSaved;
    GlesBackend(Context context,boolean television,boolean videoSurface) {
      this.context=context;this.television=television;this.videoSurface=videoSurface;
    }
    @Override public void beginTreatment(int target,boolean clipped) {
      treatmentTarget=true;
      framebuffer[0]=target;
      scissor=clipped;
      boundOes=false;
    }
    @Override public void begin() {
      treatmentTarget=false;
      boundOes=false;
      targetSaved=false;
      if (!videoSurface) {
        saveTarget();
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT,viewport,0);
        GLES20.glGetIntegerv(GLES20.GL_ACTIVE_TEXTURE,activeTexture,0);
      }
    }
    private void saveTarget() {
      GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING,framebuffer,0);
      scissor=GLES20.glIsEnabled(GLES20.GL_SCISSOR_TEST);blend=GLES20.glIsEnabled(GLES20.GL_BLEND);
      targetSaved=true;
    }
    @Override public int[] capabilities() {
      int[] texture=new int[1],renderbuffer=new int[1],range=new int[2],precision=new int[1];
      GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE,texture,0);
      GLES20.glGetIntegerv(GLES20.GL_MAX_RENDERBUFFER_SIZE,renderbuffer,0);
      GLES20.glGetShaderPrecisionFormat(GLES20.GL_FRAGMENT_SHADER,GLES20.GL_HIGH_FLOAT,range,0,precision,0);
      GlUtil.checkNoGLES2Error("FSR capabilities");
      return new int[]{texture[0],renderbuffer[0],precision[0]};
    }
    @Override public void prepare(Fsr1Plan p) {
      if (!p.directInput || p.nativeRcas || p.easuOnly) reversedRows=false;
      // Native direct RCAS draws into the current target like GlGenericDrawer.
      // Defer state queries until a pass actually needs to change targets.
      // This includes the same-frame retry if direct shading was rejected.
      if (!treatmentTarget && !targetSaved && !(p.nativeRcas && p.directInput)) saveTarget();
      if (treatmentTarget || targetSaved) {
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);GLES20.glDisable(GLES20.GL_BLEND);
      }
      if(!p.directInput) {
        if(copy==null) copy=new CopyDrawer();
        if(input==null) input=new GlTextureFrameBuffer(GLES20.GL_RGBA);
        resize(input,p.inputWidth,p.inputHeight);
        if(!p.nativeRcas && easu==null) easu=new Pass(sources(context),false);
      } else if(input!=null) { input.release();input=null; }
      if(!p.nativeRcas && !p.easuOnly) {
        if(upscaled==null) upscaled=new GlTextureFrameBuffer(GLES20.GL_RGBA);
        resize(upscaled,p.outputWidth,p.outputHeight);
      } else if(upscaled!=null) { upscaled.release();upscaled=null; }
    }
    private static void resize(GlTextureFrameBuffer target,int w,int h) {
      if(target.getWidth()==w && target.getHeight()==h) return;
      target.setSize(w,h);
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,target.getTextureId());
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_NEAREST);
      GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_NEAREST);
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,0);
      GlUtil.checkNoGLES2Error("FSR texture");
    }
    @Override public void copy(Input kind,int t,int[] textures,float[] m,int fw,int fh,Fsr1Plan p) {
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,input.getFrameBufferId());
      if(kind==Input.OES) copy.drawOes(t,m,fw,fh,0,0,p.inputWidth,p.inputHeight);
      else if(kind==Input.RGB) copy.drawRgb(t,m,fw,fh,0,0,p.inputWidth,p.inputHeight);
      else copy.drawYuv(textures,m,fw,fh,0,0,p.inputWidth,p.inputHeight);
      GlUtil.checkNoGLES2Error("FSR RGB preparation");
    }
    private static void start(Pass pass,int texture,int iw,int ih,int x,int y,int w,int h) {
      start(pass,texture,GLES20.GL_TEXTURE_2D,iw,ih,x,y,w,h);
    }
    private static void start(Pass pass,int texture,int target,int iw,int ih,int x,int y,int w,int h) {
      pass.shader.useProgram();QUAD.position(0);
      GLES20.glEnableVertexAttribArray(pass.position);
      GLES20.glVertexAttribPointer(pass.position,2,GLES20.GL_FLOAT,false,0,QUAD);
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(target,texture);
      pass.texture.set(0);
      if (!pass.peak) pass.input.set(iw,ih);
      GLES20.glViewport(x,y,w,h);
    }
    private void bindEasuTarget(Fsr1Plan plan) {
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,plan.easuOnly?framebuffer[0]:upscaled.getFrameBufferId());
      if(plan.easuOnly && scissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
    }
    private void setEasu(Pass pass,Fsr1Plan plan,int x,int y) {
      // Only use the original sampling grid for enlargement. The native
      // path goes through the existing single-pass finish.
      boolean enlarged=plan.outputWidth>plan.inputWidth || plan.outputHeight>plan.inputHeight;
      pass.automaticFilter.set(enlarged?automatic:0f);
      pass.output.set(plan.outputWidth,plan.outputHeight);
      pass.origin.set(x,y);
    }
    @Override public void easu(Fsr1Plan p,int x,int y) {
      bindEasuTarget(p);
      start(easu,input.getTextureId(),p.inputWidth,p.inputHeight,x,y,p.outputWidth,p.outputHeight);
      setEasu(easu,p,x,y);
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);GlUtil.checkNoGLES2Error("FSR EASU");
    }
    private Pass directPass(Input kind,boolean rcas) {
      if(kind==Input.YUV) throw new IllegalArgumentException("YUV requires RGB preparation");
      Pass[] cache=rcas?directRcas:directEasu;
      if(cache[kind.ordinal()]==null) cache[kind.ordinal()]=new Pass(sources(context),rcas,kind);
      return cache[kind.ordinal()];
    }
    private void startDirect(Pass pass,Input kind,int texture,float[] m,Fsr1Plan p,int x,int y) {
      int target=kind==Input.OES?android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES:GLES20.GL_TEXTURE_2D;
      if(kind==Input.OES) boundOes=true;
      start(pass,texture,target,p.inputWidth,p.inputHeight,x,y,p.outputWidth,p.outputHeight);
      sourceTransform(m,p.inputWidth,p.inputHeight,transform);
      if (!p.nativeRcas) {
        boolean eligible=calibratedWindow(kind,p,framebuffer[0]);
        if (eligible && windowReversal==null) windowReversal=FsrWindowOrientation.read(context);
        reversedRows=eligible && windowReversal;
      }
      pass.sourceOrigin.set(transform[0],transform[1]);
      pass.sourceX.set(transform[2],transform[3]);
      pass.sourceY.set(transform[4],transform[5]);
    }
    @Override public void easuDirect(Input kind,int texture,float[] m,Fsr1Plan p,int x,int y) {
      bindEasuTarget(p);
      Pass pass=directPass(kind,false);startDirect(pass,kind,texture,m,p,x,y);
      setEasu(pass,p,x,y);
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);GlUtil.checkNoGLES2Error("FSR direct EASU");
    }
    private volatile String directFinish="";
    @Override public String nativeStatus() { return directFinish; }
    @Override public void rcasDirect(Input kind,int texture,float[] m,Fsr1Plan p,int x,int y,float strength,float saturation) {
      if (treatmentTarget || targetSaved) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,framebuffer[0]);
        if(scissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
      }
      Pass pass=rcasPass(kind,p,x,y,m,strength,saturation);
      startDirect(pass,kind,texture,m,p,x,y);setRcas(pass,x,y,strength,saturation);
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);GlUtil.checkNoGLES2Error("FSR direct RCAS");
      if (television) directFinish=pass.grid ? " | RCAS_TV_CROSS_PEAK_GRID" :
          pass.peak ? " | RCAS_TV_CROSS_PEAK" :
          pass.manualWeight!=null ? " | RCAS_TV_CROSS" :
          nativeRejected ? " | RCAS_TV_FALLBACK" : " | RCAS_DIRECT";
    }
    private Pass rcasPass(Input kind,Fsr1Plan p,int x,int y,float[] m,float strength,float saturation) {
      // Direct RCAS runs at 1:1. Use the fused luma finish only on full-screen
      // 1080p TV. Phones retain their original taps even at viewport offsets.
      if (!nativeRejected && finishingMode == 1 && adaptiveAmount > 0 &&
          (!television || TvNativeShader.eligible(true,p.inputWidth,p.inputHeight,x,y,p.outputWidth,p.outputHeight))) {
        int index=kind.ordinal();
        if (television && !peakRejected && adaptiveAmount==1f && simpleAmount==1f && profileAmount==1f &&
            strength==1f && saturation==1f && brightness==0f && contrast==0f && !dither && TvNativeShader.axisAligned(m)) {
          // No extra taps, no second pass. Keep separate program state so
          // leaving economy immediately restores the requested cleanup.
          if (kind==Input.OES && !gridRejected && fullDecoderGrid(m)) {
            int slot=automatic==0f?0:1;
            if (gridRcas[slot]!=null) return gridRcas[slot];
            try {
              return gridRcas[slot]=new Pass(sources(context),true,kind,slot==0?Finish.TV_GRID_PAUSED:Finish.TV_GRID);
            } catch (RuntimeException unsupported) {
              gridRejected=true;
            }
          }
          if (automatic == 0f && !pausedRejected) {
            if (pausedRcas[index]!=null) return pausedRcas[index];
            try {
              return pausedRcas[index]=new Pass(sources(context),true,kind,Finish.TV_PAUSED);
            } catch (RuntimeException unsupported) {
              pausedRejected=true;
            }
          }
          if (peakRcas[index]!=null) return peakRcas[index];
          try {
            return peakRcas[index]=new Pass(sources(context),true,kind,Finish.TV_PEAK);
          } catch (RuntimeException unsupported) {
            peakRejected=true;
          }
        }
        if (nativeLumaRcas[index]!=null) return nativeLumaRcas[index];
        try {
          return nativeLumaRcas[index]=new Pass(sources(context),true,kind,television?Finish.TV:Finish.LUMA);
        } catch (RuntimeException unsupported) {
          nativeRejected=true;
        }
      }
      return directPass(kind,true);
    }
    private void setRcas(Pass pass,int x,int y,float strength,float saturation) {
      pass.labResidual.set(labResidual);
      if (pass.automaticFilter==null) return;
      pass.automaticFilter.set(automatic);
      if (pass.peak) return;
      if(pass.manualWeight!=null) pass.manualWeight.set(manualWeight(adaptiveAmount,simpleAmount,profileAmount));
      else pass.finishingMode.set(finishingMode);
      pass.simpleAmount.set(simpleAmount);
      pass.origin.set(x,y);
      pass.strength.set(strength);
      pass.saturation.set(saturation);
      pass.brightness.set(brightness);
      pass.contrast.set(contrast);
      pass.adaptiveAmount.set(adaptiveAmount);
      pass.profileAmount.set(profileAmount);
      pass.dither.set(dither?1:0);
    }
    @Override public void discardDirect() {
      RuntimeException failure=null;
      for(Pass[] cache:new Pass[][]{directEasu,directRcas,nativeLumaRcas,peakRcas,pausedRcas,gridRcas}) for(int i=0;i<cache.length;i++) {
        Pass pass=cache[i];cache[i]=null;
        try { if(pass!=null) pass.shader.release(); } catch(RuntimeException error) { if(failure==null) failure=error; }
      }
      if(failure!=null) throw failure;
    }
    @Override public void rcas(Fsr1Plan p,int x,int y,float strength,float saturation) {
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,framebuffer[0]);
      if(scissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
      int orientation=reversedRows?1:0;
      usedCombined=false;
      if(!combinedRejected && combinedFinish(p,finishingMode,adaptiveAmount,simpleAmount)) {
        try {
          if(combined[orientation]==null) combined[orientation]=new Pass(sources(context),true,null,Finish.LUMA,reversedRows);
          finishPrepared(combined[orientation],p,x,y,strength,saturation);
          usedCombined=true;
          return;
        } catch(RuntimeException unsupported) {
          // The EASU texture is still valid. Retry only this pass, once, on the
          // same frame. Keep the original input path and user settings.
          combinedRejected=true;
          for(int i=0;i<8 && GLES20.glGetError()!=GLES20.GL_NO_ERROR;i++){}
        }
      }
      if(rcas[orientation]==null) rcas[orientation]=new Pass(sources(context),true,null,Finish.STANDARD,reversedRows);
      finishPrepared(rcas[orientation],p,x,y,strength,saturation);
    }
    @Override public String finishStatus() {
      return (reversedRows?" | RCAS_WINDOW_Y_CORRECTED":"")+
          (usedCombined?" | RCAS_LUMA_COMBINED":combinedRejected?" | RCAS_LUMA_FALLBACK":"");
    }
    private void finishPrepared(Pass pass,Fsr1Plan p,int x,int y,float strength,float saturation) {
      start(pass,(p.nativeRcas?input:upscaled).getTextureId(),p.outputWidth,p.outputHeight,x,y,p.outputWidth,p.outputHeight);
      setRcas(pass,x,y,strength,saturation);
      GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);GlUtil.checkNoGLES2Error("FSR RCAS");
    }
    @Override public void end() {
      if(treatmentTarget) return;
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,0);
      if(boundOes) GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,0);
      if(!videoSurface) {
        GLES20.glActiveTexture(activeTexture[0]);
        GLES20.glViewport(viewport[0],viewport[1],viewport[2],viewport[3]);
      }
      if(!targetSaved) return;
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,framebuffer[0]);
      if(scissor) GLES20.glEnable(GLES20.GL_SCISSOR_TEST);else GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
      if(blend) GLES20.glEnable(GLES20.GL_BLEND);else GLES20.glDisable(GLES20.GL_BLEND);
    }
    @Override public void releaseTargets() {
      if(input!=null) { input.release();input=null; }
      if(upscaled!=null) { upscaled.release();upscaled=null; }
    }
    @Override public void release() {
      RuntimeException failure=null;
      Runnable[] cleanup={()->{if(input!=null) input.release();},()->{if(upscaled!=null) upscaled.release();},
          ()->{if(easu!=null) easu.shader.release();},()->{if(rcas[0]!=null) rcas[0].shader.release();},
          ()->{if(rcas[1]!=null) rcas[1].shader.release();},()->{if(combined[0]!=null) combined[0].shader.release();},
          ()->{if(combined[1]!=null) combined[1].shader.release();},()->{if(copy!=null) copy.release();},this::discardDirect};
      for(Runnable action:cleanup) try { action.run(); } catch(RuntimeException error) { if(failure==null) failure=error; }
      input=null;upscaled=null;easu=null;rcas[0]=rcas[1]=combined[0]=combined[1]=null;copy=null;
      if(failure!=null) throw failure;
    }
  }
}
