package org.webrtc;

import android.opengl.GLES20;
import android.opengl.GLES30;
import java.nio.FloatBuffer;

/** One 64³ RGBA16F correction cube for the active TV profile. Owned by the EGL thread. */
final class TvGradeTable {
  static final long BYTES=4096L*64*8;
  private ImageTreatmentPipeline.HalfTarget target;
  private final FloatBuffer quad=GlUtil.createFloatBuffer(new float[]{-1,-1,1,-1,-1,1,1,1});
  private final Writer[] writers=new Writer[2];
  private boolean rejected,discard,volumeChecked;
  private TvGradeVolume volume;
  boolean isVolume() { return volume!=null; }

  void rejectVolume() {
    if(volume!=null) volume.release();
    volume=null;
    profile=0;
  }
  private final int[] attachment={GLES20.GL_COLOR_ATTACHMENT0};
  private int profile;
  private long revision;

  static boolean eligible(TreatmentOptions options,int sharp,int simple,int saturation,int brightness,int contrast) {
    // Interpolation error in the correction scales with intensity. Extend
    // the existing peak preset only to the first quarter of the slider,
    // where the residual carries at most a quarter of that error.
    int level=options.toneIntensity;
    return options.tone!=0 && (level==100 || (level>0 && level<=25)) && options.sharpening==0 &&
        TreatmentShaderDrawer.featureMask(options)==16 && (simple>0?simple:sharp)==100 &&
        saturation==100 && brightness==0 && contrast==100;
  }

  static int features(int tone) {
    return TreatmentShaderDrawer.tvMask(TreatmentShaderDrawer.NATIVE | TreatmentShaderDrawer.SIMPLE |
        TreatmentShaderDrawer.FULL_SHARPNESS | TreatmentShaderDrawer.PEAK_PROFILE |
        TreatmentShaderDrawer.AXIS_PEAK | 16 | (tone << TreatmentShaderDrawer.TONE_SHIFT));
  }

  static String fragment(String source,int mask) {
    return "#define TV_TABLE_WRITE 1\n"+TreatmentShaderDrawer.nativeFragment(
        TreatmentShaderDrawer.specialize(source,mask),GlGenericDrawer.ShaderType.RGB,mask);
  }

  private static final class Writer {
    final GlShader program;
    final int position,night;
    Writer(String source,int tone) {
      int mask=features(tone);
      program=ImageShaderPreparation.compile(TreatmentShaderDrawer.nativeVertex(mask,true),fragment(source,mask));
      try {
        program.useProgram();
        position=program.getAttribLocation("in_pos");
        GLES20.glUniform1i(program.getUniformLocation("scene_key"),3);
        GLES20.glUniform1i(program.getUniformLocation("use_scene"),1);
        night=tone==TreatmentOptions.TONE_HDR ? -1 : program.getUniformLocation("night");
      } catch(RuntimeException e) {
        program.release();
        throw e;
      }
    }
  }

  boolean bind(String source,int tone,boolean sampled,long sceneRevision,int framebuffer) {
    if(rejected) return false;
    if(sampled && !volumeChecked) {
      volumeChecked=true;
      if(TvGradeVolume.supported()) volume=new TvGradeVolume();
    }
    if(volume!=null) {
      if(!sampled && (profile!=tone || revision!=sceneRevision)) return false;
      try {
        volume.bind(source,tone,sampled);
        profile=tone;
        revision=sceneRevision;
        return true;
      } catch(RuntimeException unavailable) {
        unbind();
        rejectVolume();
        for(int i=0;i<8 && GLES20.glGetError()!=GLES20.GL_NO_ERROR;i++) {}
        // The scene texture is still on unit 3. Retry the atlas this frame.
        if(!sampled) return false;
      }
    }
    if(sampled) {
      // A meter sample already saved the caller's target, disabled blending and
      // clipping, and left the new exposure on unit 3. Never read it back.
      try {
        if(target==null) {
          String version=GLES20.glGetString(GLES20.GL_VERSION);
          boolean core=version!=null && version.startsWith("OpenGL ES 3.");
          if(!core) {
            String extensions=GLES20.glGetString(GLES20.GL_EXTENSIONS);
            if(extensions==null || !extensions.contains("GL_OES_texture_half_float_linear")) {
              rejected=true;
              return false;
            }
          }
          target=new ImageTreatmentPipeline.HalfTarget(core,true);
          target.resize(4096,64);
          discard=core;
        }
        int slot=tone==TreatmentOptions.TONE_HDR?0:1;
        Writer w=writers[slot];
        if(w==null) writers[slot]=w=new Writer(source,tone);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,target.framebuffer);
        // Only on a complete refresh. Between meter samples the previous
        // cube is the live color correction and must never be discarded.
        if(discard) GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER,1,attachment,0);
        GLES20.glViewport(0,0,4096,64);
        w.program.useProgram();
        if(w.night>=0) GLES20.glUniform1f(w.night,tone==TreatmentOptions.TONE_CINEMA_DARK?1f:0f);
        quad.position(0);
        GLES20.glEnableVertexAttribArray(w.position);
        try {
          GLES20.glVertexAttribPointer(w.position,2,GLES20.GL_FLOAT,false,0,quad);
          GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
        } finally {
          GLES20.glDisableVertexAttribArray(w.position);
        }
        GlUtil.checkNoGLES2Error("TV color table");
        profile=tone;
        revision=sceneRevision;
      } catch(RuntimeException unavailable) {
        rejected=true;
        release();
        for(int i=0;i<8 && GLES20.glGetError()!=GLES20.GL_NO_ERROR;i++) {}
        return false;
      } finally {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,framebuffer);
        // The source drawer establishes the video viewport immediately afterwards.
      }
    }
    // A slider edit or a pass through another renderer can skip a meter update.
    if(target==null || profile!=tone || revision!=sceneRevision) return false;
    GLES20.glActiveTexture(GLES20.GL_TEXTURE4);
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,target.texture);
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    return true;
  }

  void unbind() {
    GLES20.glActiveTexture(GLES20.GL_TEXTURE4);
    GLES20.glBindTexture(isVolume()?GLES30.GL_TEXTURE_3D:GLES20.GL_TEXTURE_2D,0);
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
  }

  long bytes() { return target==null && volume==null ? 0 : BYTES; }

  void release() {
    rejectVolume();
    if(target!=null) target.release();
    target=null;
    for(int i=0;i<writers.length;i++) {
      if(writers[i]!=null) writers[i].program.release();
      writers[i]=null;
    }
  }
}
