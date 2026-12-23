package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;

/** EGL-thread-only exposure estimate. History is two 1x1 textures, never a frame or a CPU readback. */
final class SceneLuminance {
  private final TextureDrawers<GlGenericDrawer> meters;
  private final GlTextureFrameBuffer[] targets = new GlTextureFrameBuffer[2];
  private int index;
  private long lastNs;
  private float response;

  SceneLuminance(Context context, boolean television) {
    String code = TreatmentShaderDrawer.asset(context, "scene-meter.glsl");
    meters = new TextureDrawers<>(() -> new GlGenericDrawer(Fsr1Drawer.copyVertexShader(), code, new Params()) {
      @Override GlShader createShader(ShaderType type) {
        String vertex = Fsr1Drawer.copyVertexShader();
        if (television) {
          try {
            return ImageShaderPreparation.compile(vertex, groupedFragment(code, type));
          } catch (RuntimeException unsupported) {
            // Retry all 144 positions with the serial loop before the compact fallback.
          }
        }
        try {
          return ImageShaderPreparation.compile(vertex, fragment(code, type));
        } catch (RuntimeException unsupported) {
          // Some GLES 2 compilers unroll the loop and exceed their instruction limit.
          return ImageShaderPreparation.compile(vertex, compactFragment(code, type));
        }
      }
    });
  }

  static String fragment(String code, GlGenericDrawer.ShaderType type) {
    return GlGenericDrawer.createFragmentShaderString(code, type)
        .replace("precision mediump float;", "precision highp float;")
        .replace("varying vec2 tc;", "varying highp vec2 tc;");
  }

  static String groupedFragment(String code, GlGenericDrawer.ShaderType type) {
    return fragment("#define METER_GROUPED 1\n" + code, type);
  }

  static String compactFragment(String code, GlGenericDrawer.ShaderType type) {
    return fragment("#define METER_COMPACT 1\n" + code, type);
  }

  private final class Params implements GlGenericDrawer.ShaderCallbacks {
    private final TextureSteps axes = new TextureSteps();
    private int amount;
    @Override public void onNewShader(GlShader program) {
      axes.linked(program.getUniformLocation("scene_x"), program.getUniformLocation("scene_y"));
      GLES20.glUniform1i(program.getUniformLocation("previous_scene"), 3); // Units 0–2 belong to WebRTC.
      amount = program.getUniformLocation("response");
    }
    @Override public void onPrepareShader(GlShader program, float[] m, int fw, int fh, int vw, int vh) {
      axes.upload(m, 1, 1); // The meter spans the full transformed image.
      GLES20.glUniform1f(amount, response);
    }
  }

  // Avoid a tile flush on every fifth source frame when the TV is already
  // missing its budget. Keep the full lattice and time-based 320 ms response.
  // New transforms, profile changes and restarts still meter immediately.
  static boolean needsSample(long lastNs, long nowNs, boolean interpolated, boolean constrainedTv) {
    long interval = constrainedTv ? 125_000_000L : 80_000_000L;
    return lastNs == 0 || (!interpolated && nowNs-lastNs >= interval);
  }
  boolean due(long nowNs, boolean interpolated, boolean constrainedTv) {
    return needsSample(lastNs, nowNs, interpolated, constrainedTv);
  }
  void reset() { lastNs = 0; }
  int texture() { return targets[index].getTextureId(); }

  // The caller restores the framebuffer, viewport and scissor before drawing the video.
  void measure(ImageTreatmentPipeline.Input kind, int id, int[] planes, float[] m, int w, int h, long nowNs) {
    if (targets[0] == null) {
      for (int i=0; i<2; i++) {
        targets[i] = new GlTextureFrameBuffer(GLES20.GL_RGBA);
        targets[i].setSize(1, 1);
      }
    }
    GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
    GLES20.glDisable(GLES20.GL_BLEND);
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[1-index].getFrameBufferId());
    GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture());
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    response = lastNs == 0 ? 1f : (float)-Math.expm1(-(nowNs-lastNs)/320_000_000.0);
    GlGenericDrawer drawer = meters.get(kind == ImageTreatmentPipeline.Input.RGB);
    switch (kind) {
      case OES: drawer.drawOes(id, m, w, h, 0, 0, 1, 1); break;
      case RGB: drawer.drawRgb(id, m, w, h, 0, 0, 1, 1); break;
      case YUV: drawer.drawYuv(planes, m, w, h, 0, 0, 1, 1); break;
    }
    GlUtil.checkNoGLES2Error("SDR scene metering");
    index = 1-index;
    lastNs = nowNs;
  }

  void releaseTargets() {
    reset();
    index=0;
    for (int i=0; i<targets.length; i++) {
      if (targets[i]!=null) targets[i].release();
      targets[i]=null;
    }
  }

  void release() {
    meters.release();
    releaseTargets();
  }
}
