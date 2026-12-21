package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;

/** Source texture → display in one pass. Variants have a fixed, bounded sample footprint. */
public final class ReconstructionDrawer extends GlGenericDrawer {
  private final String source;
  private final Parameters parameters;
  public ReconstructionDrawer(Context context,int level) { this(context,Math.max(1,Math.min(3,level)),new Parameters()); }
  private ReconstructionDrawer(Context context,int level,Parameters p) {
    this("#define RECON_LEVEL "+level+"\n"+TreatmentShaderDrawer.asset(context,"reconstruction.glsl"),p);
  }
  private ReconstructionDrawer(String source,Parameters p) { super(Fsr1Drawer.copyVertexShader(),source,p);this.source=source;parameters=p; }
  @Override GlShader createShader(ShaderType type) {
    return ImageShaderPreparation.compile(Fsr1Drawer.copyVertexShader(),GlGenericDrawer.createFragmentShaderString(source,type)
        .replace("precision mediump float;","precision highp float;").replace("varying vec2 tc;","varying highp vec2 tc;"));
  }
  public void configure(int strength,int saturation,int brightness,int contrast,boolean dither) {
    parameters.strength=Math.max(0,Math.min(100,strength))/100f;parameters.saturation=saturation/100f;
    parameters.brightness=brightness/100f;parameters.contrast=contrast/100f-1;parameters.dither=dither;
  }
  @Override public void drawOes(int t,float[] m,int fw,int fh,int x,int y,int w,int h) { parameters.x=x;parameters.y=y;super.drawOes(t,m,fw,fh,x,y,w,h); }
  @Override public void drawRgb(int t,float[] m,int fw,int fh,int x,int y,int w,int h) { parameters.x=x;parameters.y=y;super.drawRgb(t,m,fw,fh,x,y,w,h); }
  @Override public void drawYuv(int[] t,float[] m,int fw,int fh,int x,int y,int w,int h) { parameters.x=x;parameters.y=y;super.drawYuv(t,m,fw,fh,x,y,w,h); }
  private static final class Parameters implements ShaderCallbacks {
    private GlShader shader;
    private final TextureSteps steps=new TextureSteps();
    private int source,output,origin,lower,upper,gain,sat,light,adjust,noise;
    private boolean cold,lastDither;
    private float xx,xy,yx,yy,tx,ty,lastStrength,lastSat,lastLight,lastContrast;
    private int lastX,lastY,inputW,inputH,outputW,outputH;
    int x,y;
    float strength=.5f,saturation=1,brightness,contrast;
    boolean dither;

    private int location(String key) {
      try { return shader.getUniformLocation(key); }
      catch(RuntimeException optimizedOut) { return -1; }
    }
    @Override public void onNewShader(GlShader shader) {
      this.shader=shader;
      cold=true;
      steps.linked(location("step_x"),location("step_y"));
      source=location("source_size");output=location("output_size");origin=location("viewport_origin");
      lower=location("bounds_min");upper=location("bounds_max");
      gain=location("reconstruction_strength");sat=location("saturation");light=location("brightness");
      adjust=location("contrast_adjust");noise=location("finish_dither");
    }
    @Override public void onPrepareShader(GlShader shader,float[] m,int fw,int fh,int vw,int vh) {
      if(this.shader!=shader)onNewShader(shader);
      steps.upload(m,fw,fh);
      boolean resized=cold || inputW!=fw || inputH!=fh;
      if(resized && source>=0)GLES20.glUniform2f(source,fw,fh);
      if(output>=0 && (cold || outputW!=vw || outputH!=vh))GLES20.glUniform2f(output,vw,vh);
      if(origin>=0 && (cold || lastX!=x || lastY!=y))GLES20.glUniform2f(origin,x,y);
      // The decoder may change the crop in the same matrix object. Translation
      // moves the bounds even if the two sampling axes have not changed.
      if(resized || xx!=m[0] || xy!=m[1] || yx!=m[4] || yy!=m[5] || tx!=m[12] || ty!=m[13]) {
        xx=m[0];xy=m[1];yx=m[4];yy=m[5];tx=m[12];ty=m[13];
        float halfX=.5f*(Math.abs(xx)/fw+Math.abs(yx)/fh),halfY=.5f*(Math.abs(xy)/fw+Math.abs(yy)/fh);
        GLES20.glUniform2f(lower,tx+Math.min(0,xx)+Math.min(0,yx)+halfX,ty+Math.min(0,xy)+Math.min(0,yy)+halfY);
        GLES20.glUniform2f(upper,tx+Math.max(0,xx)+Math.max(0,yx)-halfX,ty+Math.max(0,xy)+Math.max(0,yy)-halfY);
      }
      if(cold || lastStrength!=strength)GLES20.glUniform1f(gain,strength);
      if(cold || lastSat!=saturation)GLES20.glUniform1f(sat,saturation);
      if(cold || lastLight!=brightness)GLES20.glUniform1f(light,brightness);
      if(cold || lastContrast!=contrast)GLES20.glUniform1f(adjust,contrast);
      if(cold || lastDither!=dither)GLES20.glUniform1i(noise,dither?1:0);
      cold=false;
      inputW=fw;inputH=fh;outputW=vw;outputH=vh;lastX=x;lastY=y;
      lastStrength=strength;lastSat=saturation;lastLight=brightness;lastContrast=contrast;lastDither=dither;
    }
  }
}
