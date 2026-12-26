package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;
import java.nio.FloatBuffer;
import java.util.Locale;

/** GL-thread-only residual composition and bounded supersampling. No pixel readback. */
public final class ImageLabPipeline {
  private static final FloatBuffer QUAD=GlUtil.createFloatBuffer(new float[]{-1,-1,1,-1,-1,1,1,1});
  private static final String VERTEX="attribute vec2 pos;varying vec2 tc;void main(){gl_Position=vec4(pos,0.,1.);tc=pos*.5+.5;}";
  private final Context context;
  private GlTextureFrameBuffer base,stage;
  private Program normal,temporal;
  private GlShader restore;
  private ExternalRestore external;
  private boolean externalRejected;
  private boolean restoreRejected;
  private int restorePos,restoreSize,restoreStrength,restoreProtection,restoreComparison;
  private int sentW,sentH,sentStrength,sentProtection,sentComparison;
  private GlShader flow;
  private int flowPos,flowSize,flowWidth,flowHeight;
  private final TemporalResolvePlan pair=new TemporalResolvePlan();
  private GlTextureFrameBuffer previous,vectors;
  private boolean accumulating,aligned,rejected,scalerOnly;
  private volatile String resolveState="off";
  private final ImageLabPlan.Cache plans=new ImageLabPlan.Cache();
  private int maxTexture;
  private boolean enabled,active,neural;
  private int restoration,protection,comparison,level=3,stageW,stageH;
  private float requestedScale=1,appliedScale;
  private volatile String reason="off",composition="OFF";
  private volatile long targetBytes;
  /** Last successful Lab composition, independent of driver objects and requested quality. */
  public static final class Applied {
    public static final Applied OFF=new Applied(0,0,0,0,false);
    public final int width,height,restoration,level;
    public final float scale;
    public final boolean neural;
    private Applied(int width,int height,float scale,int restoration,boolean neural){
      this.width=width;this.height=height;this.scale=scale;
      this.restoration=restoration;this.neural=neural;
      level=scale==0?0:scale>1?3:neural?2:1;
    }
    Applied next(int w,int h,float factor,int strength,boolean usedNeural){
      if(w==width && h==height && factor==scale && strength==restoration && usedNeural==neural)return this;
      return new Applied(w,h,factor,strength,usedNeural);
    }
  }
  private volatile Applied applied=Applied.OFF;
  Applied applied(){return applied;}
  void completed(int strength,boolean usedNeural){
    Applied last=applied;
    Applied next=active && !scalerOnly ? last.next(stageW,stageH,appliedScale,strength,usedNeural) : Applied.OFF;
    if(next!=last)applied=next;
  }
  public ImageLabPipeline(Context context){this.context=context;}
  public boolean configure(boolean enabled,int restoration,int protection,float scale,int comparison,int level,boolean neural){
    boolean changed=this.enabled!=enabled||this.restoration!=restoration||this.protection!=protection||this.requestedScale!=scale||this.comparison!=comparison||this.level!=level||this.neural!=neural;
    this.enabled=enabled;this.neural=neural;this.restoration=Math.max(0,Math.min(100,restoration));
    this.protection=protection;this.requestedScale=Math.max(1,Math.min(2,scale));this.comparison=comparison;this.level=level;return changed;
  }
  public boolean enabled(){return enabled&&level>0;}
  public int restoration(){return enabled()?restoration:0;}
  public boolean neural(){return enabled()&&level>=2&&restoration>0&&neural;}
  public boolean begin(int iw,int ih,int ow,int oh,long otherBytes,int stageCopies){
    return begin(iw,ih,ow,oh,otherBytes,stageCopies,false,true,-1,false);
  }
  boolean begin(int iw,int ih,int ow,int oh,long otherBytes,int stageCopies,boolean request,boolean reset,
                long spatialBytes,boolean omitNativeStage){
    active=false;
    scalerOnly=!enabled();
    aligned=accumulating=false;
    if(scalerOnly && (!request || rejected)) {
      // A disabled Lab commonly stays idle for an entire game. Retire the
      // previous targets once, including history from a scaler-only resolve.
      if(base!=null || stage!=null || previous!=null || vectors!=null || applied!=Applied.OFF) releaseTargets();
      if(!"off".equals(reason)) reason="off";
      return false;
    }
    if(maxTexture==0) {
      int[] max=new int[1];
      GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE,max,0);
      maxTexture=max[0];
    }
    float wanted=!scalerOnly && level>=3?requestedScale:1;
    ImageLabPlan plan=plans.get(iw,ih,ow,oh,wanted,maxTexture,otherBytes,stageCopies,spatialBytes);
    // Evaluate the extra history AFTER selecting the ordinary spatial plan.
    // Never reduce the selected scale or supersampling to pay for this option.
    if(request && !rejected && TemporalResolvePlan.fits(plan,iw,ih,ow,oh,scalerOnly)){
      try {
        if(flow==null) {
          flow=ImageShaderPreparation.compile(VERTEX,TreatmentShaderDrawer.asset(context,"lab-flow.frag"));
          flowPos=flow.getAttribLocation("pos");flowSize=flow.getUniformLocation("frame_size");
          flowWidth=flowHeight=0;
          flow.useProgram();
          GLES20.glUniform1i(flow.getUniformLocation("source"),0);
          GLES20.glUniform1i(flow.getUniformLocation("history_tex"),1);
        }
        if(previous==null)previous=new GlTextureFrameBuffer(GLES20.GL_RGBA);
        previous.setSize(iw,ih);
        if(vectors==null)vectors=new GlTextureFrameBuffer(GLES20.GL_RGBA);
        vectors.setSize(TemporalResolvePlan.FLOW_W,TemporalResolvePlan.FLOW_H);
        aligned=pair.start(iw,ih,ow,oh,reset);
        accumulating=true;
        resolveState=aligned?(iw==ow && ih==oh?"stabilize":"upscale"):"priming";
      } catch(RuntimeException unsupported){rejectHistory();}
    }else releasePair();
    if(scalerOnly && !accumulating){
      releaseTargets();
      reason=rejected?"driver fallback":"temporal resolve outside size/memory limits";
      return false;
    }
    if(plan!=null){
      try {
        if(base==null)base=new GlTextureFrameBuffer(GLES20.GL_RGBA);
        base.setSize(iw,ih);
        // A native-grid finish can run in the composite. The full allocation
        // remains budgeted in case a driver rejects the combined program.
        if(omitNativeStage && plan.width==iw && plan.height==ih && ow==iw && oh==ih) {
          if(stage!=null){stage.release();stage=null;}
        } else {
          if(stage==null)stage=new GlTextureFrameBuffer(GLES20.GL_RGBA);
          stage.setSize(plan.width,plan.height);
        }
        stageW=plan.width;stageH=plan.height;appliedScale=plan.scale;active=true;
      } catch(RuntimeException failure){
        if(!accumulating)throw failure;
        rejectHistory();releaseTargets();
        return begin(iw,ih,ow,oh,otherBytes,stageCopies,false,true,spatialBytes,omitNativeStage);
      }
      updateBytes();
      reason=plan.scale<wanted?"supersampling reduced by texture/memory budget":"active";
      return true;
    }
    releaseTargets();reason="source/output exceeds texture or 64 MiB image-lab limit";return false;
  }
  private void releasePair(){
    if(previous!=null)previous.release();
    if(vectors!=null)vectors.release();
    previous=vectors=null;
    pair.reset();accumulating=aligned=false;
    resolveState=rejected?"driver fallback":"off";
  }
  boolean spatialFallback(){return active && plans.spatialFallback();}
  void showOriginal(){releaseTargets();reason="original";}
  private void rejectHistory(){
    rejected=true;releasePair();updateBytes();
    if(temporal!=null){temporal.shader.release();temporal=null;}
    if(flow!=null){flow.release();flow=null;}
    for(int i=0;i<8 && GLES20.glGetError()!=GLES20.GL_NO_ERROR;i++){}
  }
  private static void bind(int unit,int texture){
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit);
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture);
  }
  private static void quad(int pos){
    QUAD.position(0);GLES20.glEnableVertexAttribArray(pos);
    GLES20.glVertexAttribPointer(pos,2,GLES20.GL_FLOAT,false,0,QUAD);
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
  }
  // Run immediately after capturing the ungraded source, while scissor and blending are off.
  void estimateMotion(int iw,int ih){
    if(!aligned)return;
    try {
      GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,vectors.getFrameBufferId());
      GLES20.glViewport(0,0,TemporalResolvePlan.FLOW_W,TemporalResolvePlan.FLOW_H);
      flow.useProgram();
      if(iw!=flowWidth || ih!=flowHeight){
        GLES20.glUniform2f(flowSize,iw,ih);
        flowWidth=iw;flowHeight=ih;
      }
      bind(0,base.getTextureId());bind(1,previous.getTextureId());
      quad(flowPos);GlUtil.checkNoGLES2Error("lab motion");
    } catch(RuntimeException unsupported){rejectHistory();}
  }
  boolean aligned(){return aligned;}
  // Owned here until composition has consumed the raw frame. Treatment history
  // and the Lab's own temporal resolve are mutually exclusive.
  GlTextureFrameBuffer rawSource(){return base;}
  GlTextureFrameBuffer exchangeRaw(GlTextureFrameBuffer spare){
    if(accumulating || spare==null || spare==base) throw new IllegalStateException("Invalid raw history exchange");
    GlTextureFrameBuffer captured=base;
    base=spare;
    return captured;
  }
  boolean hasStage(){return stage!=null;}
  void allocateStage(){
    if(stage==null)stage=new GlTextureFrameBuffer(GLES20.GL_RGBA);
    stage.setSize(stageW,stageH);
    updateBytes();
  }
  void finishNative(TreatmentShaderDrawer output,int texture,float[] identity,int x,int y,int frameComparison) {
    try {
      bind(1,base.getTextureId());
      if(accumulating) {
        bind(2,previous.getTextureId());
        bind(4,vectors.getTextureId());
      }
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
      output.drawLabFinish(texture,identity,x,y,stageW,stageH,protection,frameComparison,accumulating,aligned);
      GlUtil.checkNoGLES2Error("native lab finish");
    } finally {
      if(accumulating)bind(4,0);
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }
    composition="NATIVE_FINISH";
    commitHistory();
  }
  // A full, unrotated grid (including either mirror) needs no RGB
  // capture when both the Lab and its guard consume the very same taps.
  static boolean fullGrid(float[] m) {
    return m[1]==0 && m[4]==0 && ((m[0]==1 && m[12]==0) || (m[0]==-1 && m[12]==1))
        && ((m[5]==1 && m[13]==0) || (m[5]==-1 && m[13]==1));
  }
  private static final class ExternalRestore {
    final GlShader program;
    final int pos,size,amount,hud,axes;
    int w,h,strength=-1,guard=-1,mirror=-1;
    ExternalRestore(Context context) {
      String prefix="#extension GL_OES_EGL_image_external : require\nprecision highp float;\n"+
          "#define LAB_RESTORE 1\n#define LAB_EXTERNAL 1\n#define RECON_LEVEL 1\n";
      program=ImageShaderPreparation.compile(VERTEX,prefix+
          TreatmentShaderDrawer.asset(context,"reconstruction.glsl")+"\n"+
          TreatmentShaderDrawer.asset(context,"lab-composite.frag"));
      try {
        pos=program.getAttribLocation("pos");
        size=program.getUniformLocation("frame_size");
        amount=program.getUniformLocation("reconstruction_strength");
        hud=program.getUniformLocation("protection");
        axes=program.getUniformLocation("mirror_axis");
        program.useProgram();
        GLES20.glUniform1i(program.getUniformLocation("source"),0);
        GLES20.glUniform1i(program.getUniformLocation("comparison"),0);
      } catch(RuntimeException failure) { program.release();throw failure; }
    }
    void draw(int texture,float[] matrix,int x,int y,int width,int height,int value,int mask) {
      program.useProgram();
      int flip=(matrix[12]==1?1:0)|(matrix[13]==1?2:0);
      if(w!=width || h!=height) GLES20.glUniform2f(size,width,height);
      if(value!=strength) GLES20.glUniform1f(amount,value/100f);
      if(mask!=guard) GLES20.glUniform1i(hud,mask);
      if(flip!=mirror) GLES20.glUniform2f(axes,matrix[12],matrix[13]);
      w=width;h=height;strength=value;guard=mask;mirror=flip;
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
      GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,texture);
      try {
        GLES20.glViewport(x,y,width,height);
        quad(pos);
        GlUtil.checkNoGLES2Error("external lab restoration");
      } finally { GLES20.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES,0); }
    }
  }
  boolean restoreExternal(int texture,float[] matrix,int x,int y,int w,int h) {
    if(externalRejected || !enabled() || restoration<=0 || neural() ||
        (level>=3 && requestedScale>1) || !fullGrid(matrix)) return false;
    try {
      if(external==null) external=new ExternalRestore(context);
      external.draw(texture,matrix,x,y,w,h,restoration,protection);
    } catch(RuntimeException unsupported) {
      externalRejected=true;
      if(external!=null){external.program.release();external=null;}
      for(int i=0;i<8 && GLES20.glGetError()!=GLES20.GL_NO_ERROR;i++){}
      return false;
    }
    if(base!=null || previous!=null || stage!=null || vectors!=null) releaseTargets();
    stageW=w;stageH=h;appliedScale=1;active=true;scalerOnly=false;
    composition="EXTERNAL_RESTORE";resolveState="off";reason="active";
    completed(restoration,false);
    return true;
  }
  // For a neutral level-one restoration, the composite and the restorer
  // read exactly the same source cross. No previous, filtered or scaled input.
  boolean restoreNative(int x,int y,int frameComparison) {
    if(restoreRejected || accumulating)return false;
    try {
      if(restore==null) {
        String prefix="precision highp float;\n#define LAB_RESTORE 1\n#define RECON_LEVEL 1\n";
        restore=ImageShaderPreparation.compile(VERTEX,prefix+
            TreatmentShaderDrawer.asset(context,"reconstruction.glsl")+"\n"+
            TreatmentShaderDrawer.asset(context,"lab-composite.frag"));
        restorePos=restore.getAttribLocation("pos");
        restoreSize=restore.getUniformLocation("frame_size");
        restoreStrength=restore.getUniformLocation("reconstruction_strength");
        restoreProtection=restore.getUniformLocation("protection");
        restoreComparison=restore.getUniformLocation("comparison");
        sentW=sentH=sentStrength=sentProtection=sentComparison=-1;
        restore.useProgram();
        GLES20.glUniform1i(restore.getUniformLocation("source"),0);
      } else restore.useProgram();
      if(sentW!=stageW || sentH!=stageH)GLES20.glUniform2f(restoreSize,stageW,stageH);
      if(sentStrength!=restoration)GLES20.glUniform1f(restoreStrength,restoration/100f);
      if(sentProtection!=protection)GLES20.glUniform1i(restoreProtection,protection);
      if(sentComparison!=frameComparison)GLES20.glUniform1i(restoreComparison,frameComparison);
      sentW=stageW;sentH=stageH;sentStrength=restoration;
      sentProtection=protection;sentComparison=frameComparison;
      bind(0,baseTexture());
      GLES20.glViewport(x,y,stageW,stageH);
      quad(restorePos);
      GlUtil.checkNoGLES2Error("native lab restoration");
      composition="NATIVE_RESTORE";
      return true;
    } catch(RuntimeException unsupported) {
      restoreRejected=true;
      if(restore!=null){restore.release();restore=null;}
      for(int i=0;i<8 && GLES20.glGetError()!=GLES20.GL_NO_ERROR;i++){}
      return false;
    }
  }
  public int baseFramebuffer(){return base.getFrameBufferId();}
  public int baseTexture(){return base.getTextureId();}
  int stageTexture(){return stage.getTextureId();}
  public int stageFramebuffer(){return stage.getFrameBufferId();}
  public int width(){return stageW;}
  public int height(){return stageH;}
  public int comparison(){return comparison;}
  public boolean active(){return active;}
  // Diagnostics run off the EGL thread and must never follow a released GL object.
  private void updateBytes(){
    targetBytes=base==null?0:4L*base.getWidth()*base.getHeight()+(stage==null?0:4L*stageW*stageH)+
        (previous==null?0:4L*previous.getWidth()*previous.getHeight()+TemporalResolvePlan.FLOW_BYTES);
  }
  public long bytes(){return targetBytes;}
  public void composite(int framebuffer,int x,int y,int width,int height,int iw,int ih,int saturation,int brightness,int contrast,int frameComparison,boolean gradedSdr){
    composite(framebuffer,x,y,width,height,iw,ih,saturation,brightness,contrast,frameComparison,gradedSdr,stage.getTextureId());
  }
  void composite(int framebuffer,int x,int y,int width,int height,int iw,int ih,int saturation,int brightness,int contrast,
                 int frameComparison,boolean gradedSdr,int processed){
    if(aligned){
      try {
        if(temporal==null)temporal=new Program(context,true);
        bind(2,previous.getTextureId());bind(3,vectors.getTextureId());
        composite(temporal,framebuffer,x,y,width,height,iw,ih,saturation,brightness,contrast,frameComparison,gradedSdr,processed);
      } catch(RuntimeException unsupported){rejectHistory();}
      finally {bind(3,0);}
    }
    if(!aligned){
      if(normal==null)normal=new Program(context,false);
      composite(normal,framebuffer,x,y,width,height,iw,ih,saturation,brightness,contrast,frameComparison,gradedSdr,processed);
    }
    composition=hasStage()?"STAGED":"IDENTITY";
    commitHistory();
  }
  private void commitHistory(){
    if(accumulating){
      // Retain only the raw source. Neither the temporal result nor the grade feeds back.
      GlTextureFrameBuffer spare=previous;previous=base;base=spare;pair.commit();
    }
  }
  private void composite(Program p,int framebuffer,int x,int y,int width,int height,int iw,int ih,
                         int saturation,int brightness,int contrast,int frameComparison,boolean gradedSdr,int processed){
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,framebuffer);GLES20.glViewport(x,y,width,height);p.shader.useProgram();
    p.configure(iw,ih,stageW,stageH,width,height,saturation,brightness,contrast,gradedSdr,
        scalerOnly,scalerOnly?1:protection,frameComparison);
    bind(0,base.getTextureId());bind(1,processed);
    quad(p.pos);GlUtil.checkNoGLES2Error("image lab composite");
  }
  private static final class Program {
    final GlShader shader;
    final int pos,frameSize,stageSize,outputSize,sat,light,contrastAdjust,graded,protect,compare,plain;
    Program(Context context,boolean history){
      String prefix=history?"#define LAB_TEMPORAL 1\n":"";
      shader=ImageShaderPreparation.compile(VERTEX,prefix+TreatmentShaderDrawer.asset(context,"lab-composite.frag"));
      try {
        pos=shader.getAttribLocation("pos");
        frameSize=u("frame_size");stageSize=u("stage_size");outputSize=u("output_size");
        sat=u("saturation");light=u("brightness");contrastAdjust=u("contrast_adjust");
        graded=u("graded_sdr");protect=u("protection");compare=u("comparison");plain=u("scaler_only");
        shader.useProgram();GLES20.glUniform1i(u("source"),0);GLES20.glUniform1i(u("processed"),1);
        if(history){GLES20.glUniform1i(u("history_tex"),2);GLES20.glUniform1i(u("flow_tex"),3);}
      } catch(RuntimeException error){shader.release();throw error;}
    }
    // Uniforms belong to the linked program, including while another program is bound.
    // Normal and temporal shaders each start cold, also after a context replacement.
    private boolean configured,lastGrade,lastPlain;
    private int inputW,inputH,stageW,stageH,outputW,outputH,lastSat,lastLight,lastContrast,lastProtection,lastComparison;
    void configure(int iw,int ih,int sw,int sh,int ow,int oh,int saturation,int brightness,int contrast,
                   boolean grade,boolean scalerOnly,int protection,int comparison){
      if(!configured || iw!=inputW || ih!=inputH)GLES20.glUniform2f(frameSize,iw,ih);
      if(!configured || sw!=stageW || sh!=stageH)GLES20.glUniform2f(stageSize,sw,sh);
      if(!configured || ow!=outputW || oh!=outputH)GLES20.glUniform2f(outputSize,ow,oh);
      if(!configured || saturation!=lastSat)GLES20.glUniform1f(sat,saturation/100f);
      if(!configured || brightness!=lastLight)GLES20.glUniform1f(light,brightness/100f);
      if(!configured || contrast!=lastContrast)GLES20.glUniform1f(contrastAdjust,contrast/100f-1);
      if(!configured || grade!=lastGrade)GLES20.glUniform1i(graded,grade?1:0);
      if(!configured || scalerOnly!=lastPlain)GLES20.glUniform1i(plain,scalerOnly?1:0);
      if(!configured || protection!=lastProtection)GLES20.glUniform1i(protect,protection);
      if(!configured || comparison!=lastComparison)GLES20.glUniform1i(compare,comparison);
      inputW=iw;inputH=ih;stageW=sw;stageH=sh;outputW=ow;outputH=oh;
      lastSat=saturation;lastLight=brightness;lastContrast=contrast;lastGrade=grade;
      lastPlain=scalerOnly;lastProtection=protection;lastComparison=comparison;
      configured=true;
    }
    private int u(String name){return shader.getUniformLocation(name);}
  }
  void failed(){composition="OFF";applied=Applied.OFF;reason="draw failed";}
  private void releaseTargets(){
    releasePair();
    if(base!=null)base.release();
    if(stage!=null)stage.release();
    base=stage=null;active=false;applied=Applied.OFF;
    stageW=stageH=0;appliedScale=0;targetBytes=0;composition="OFF";
  }
  public String diagnostics(){return String.format(Locale.US,"Image lab: %s | planned level=%d | requested restoration=%d%% | protection=%d | supersampling requested/applied=%.2fx/%.2fx | stage=%dx%d | storage=%.1f MiB | temporal resolve=%s | LAB_COMPOSITE/%s",reason,level,restoration,protection,requestedScale,appliedScale,stageW,stageH,bytes()/1048576.,resolveState,composition);}
  public void release(){
    maxTexture=0;releaseTargets();reason="off";
    if(normal!=null)normal.shader.release();
    if(temporal!=null)temporal.shader.release();
    if(flow!=null)flow.release();
    if(restore!=null)restore.release();
    if(external!=null){external.program.release();external=null;}
    normal=temporal=null;flow=restore=null;
  }
}
