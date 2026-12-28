package org.webrtc;

import android.opengl.GLES20;
import android.opengl.GLES30;
import android.opengl.GLES31;

/** One GPU-written RGBA16F cube in place of the atlas. Only used on the UHD EGL thread. */
final class TvGradeVolume {
  private static final int TARGET=GLES30.GL_TEXTURE_3D;
  private static final int EDGE=64;
  private final int[] texture=new int[1];
  private final int[] programs=new int[2];
  private int night=-1;

  static boolean supported() {
    String version=GLES20.glGetString(GLES20.GL_VERSION);
    if(version==null) return false;
    return supported(version,GLES20.glGetString(GLES20.GL_RENDERER),GLES20.glGetString(GLES20.GL_EXTENSIONS));
  }

  static boolean supported(String version,String renderer,String extensions) {
    return (version.startsWith("OpenGL ES 3.1") || version.startsWith("OpenGL ES 3.2")) &&
        renderer!=null && renderer.startsWith("Mali-G") && extensions!=null &&
        (" "+extensions+" ").contains(" GL_OES_EGL_image_external_essl3 ");
  }

  static String vertex(String shader) {
    return "#version 300 es\n"+shader.replace("varying ","out ").replace("attribute ","in ")
        .replace("texture2D(","texture(");
  }

  static String reader(String shader) {
    return "#version 300 es\n#define TV_VOLUME_READ 1\n"+shader
        .replace("GL_OES_EGL_image_external :", "GL_OES_EGL_image_external_essl3 :")
        .replace("precision highp float;", "precision highp float;\nout highp vec4 tvOutput;")
        .replace("gl_FragColor","tvOutput").replace("varying ","in ").replace("texture2D(","texture(");
  }

  static String writer(String source,int tone) {
    // Use the same grade, neutral neighborhood and scene weights as the 2D writer.
    // Its varyings become invocation-local variables populated from the 1x1 meter.
    return "#version 310 es\n#define TV_VOLUME_WRITE 1\n"+
        TvGradeTable.fragment(source,TvGradeTable.features(tone))
            .replace("varying ","").replace("texture2D(","texture(")
            .replace("/* TV_VOLUME_EXPOSURE */",
                TreatmentShaderDrawer.sceneWeights(tone==TreatmentOptions.TONE_HDR,true));
  }

  private static int compile(String code) {
    int shader=GLES20.glCreateShader(GLES31.GL_COMPUTE_SHADER);
    if(shader==0) throw new IllegalStateException("TV compute shader unavailable");
    int program=0;
    try {
      int[] status=new int[1];
      GLES20.glShaderSource(shader,code);
      GLES20.glCompileShader(shader);
      GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,status,0);
      if(status[0]==0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
      program=GLES20.glCreateProgram();
      if(program==0) throw new IllegalStateException("TV compute program unavailable");
      GLES20.glAttachShader(program,shader);
      GLES20.glLinkProgram(program);
      GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,status,0);
      if(status[0]==0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
      GLES20.glUseProgram(program);
      GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"scene_key"),3);
      GlUtil.checkNoGLES2Error("TV compute writer");
      return program;
    } catch(RuntimeException failure) {
      if(program!=0) GLES20.glDeleteProgram(program);
      throw failure;
    } finally {
      GLES20.glDeleteShader(shader);
    }
  }

  void bind(String source,int tone,boolean sampled) {
    GLES20.glActiveTexture(GLES20.GL_TEXTURE4);
    try {
      if(texture[0]==0) {
        GLES20.glGenTextures(1,texture,0);
        if(texture[0]==0) throw new IllegalStateException("TV volume unavailable");
        GLES20.glBindTexture(TARGET,texture[0]);
        GLES30.glTexStorage3D(TARGET,1,GLES30.GL_RGBA16F,EDGE,EDGE,EDGE);
        GLES20.glTexParameteri(TARGET,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(TARGET,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(TARGET,GLES30.GL_TEXTURE_WRAP_R,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(TARGET,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(TARGET,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
        GlUtil.checkNoGLES2Error("TV grade volume");
      } else GLES20.glBindTexture(TARGET,texture[0]);
    } finally {
      GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }
    if(!sampled) return;
    int slot=tone==TreatmentOptions.TONE_HDR?0:1;
    if(programs[slot]==0) {
      programs[slot]=ImageShaderPreparation.measure(() -> compile(writer(source,tone)));
      if(slot==1) night=GLES20.glGetUniformLocation(programs[slot],"night");
    } else GLES20.glUseProgram(programs[slot]);
    if(slot==1) GLES20.glUniform1f(night,tone==TreatmentOptions.TONE_CINEMA_DARK?1f:0f);
    GLES31.glBindImageTexture(0,texture[0],0,true,0,GLES31.GL_WRITE_ONLY,GLES30.GL_RGBA16F);
    try {
      // Finish earlier sampler reads before overwriting the cube. Only
      // subsequent texture fetches depend on the new data. No CPU fence.
      GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
      GLES31.glDispatchCompute(EDGE/8,EDGE/4,EDGE/2);
      GLES31.glMemoryBarrier(GLES31.GL_TEXTURE_FETCH_BARRIER_BIT);
    } finally {
      GLES31.glBindImageTexture(0,0,0,false,0,GLES31.GL_WRITE_ONLY,GLES30.GL_RGBA16F);
    }
    GlUtil.checkNoGLES2Error("TV volume refresh");
  }

  void release() {
    if(texture[0]!=0) GLES20.glDeleteTextures(1,texture,0);
    texture[0]=0;
    for(int i=0;i<programs.length;i++) {
      if(programs[i]!=0) GLES20.glDeleteProgram(programs[i]);
      programs[i]=0;
    }
  }
}
