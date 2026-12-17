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

  SceneLuminance(Context context) {
    String code = TreatmentShaderDrawer.asset(context, "scene-meter.glsl");
    meters = new TextureDrawers<>(() -> new GlGenericDrawer(Fsr1Drawer.copyVertexShader(), code, new Params()) {
      @Override GlShader createShader(ShaderType type) {
        String vertex = Fsr1Drawer.copyVertexShader();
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

  static String compactFragment(String code, GlGenericDrawer.ShaderType type) {
    return fragment("#define METER_COMPACT 1\n" + code, type);
  }

  private final class Params implements GlGenericDrawer.ShaderCallbacks {
    private int x, y, previous, amount;
    @Override public void onNewShader(GlShader program) {
      x = program.getUniformLocation("scene_x");
      y = program.getUniformLocation("scene_y");
      previous = program.getUniformLocation("previous_scene");
      amount = program.getUniformLocation("response");
    }
    @Override public void onPrepareShader(GlShader program, float[] m, int fw, int fh, int vw, int vh) {
      GLES20.glUniform2f(x, m[0], m[1]);
      GLES20.glUniform2f(y, m[4], m[5]);
      GLES20.glUniform1i(previous, 3); // WebRTC reserves units 0–2 for YUV.
      GLES20.glUniform1f(amount, response);
    }
  }

  static boolean needsSample(long lastNs, long nowNs, boolean interpolated) {
    return lastNs == 0 || (!interpolated && nowNs-lastNs >= 80_000_000L);
  }
  boolean due(long nowNs, boolean interpolated) { return needsSample(lastNs, nowNs, interpolated); }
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

  void release() {
    meters.release();
    for (GlTextureFrameBuffer target : targets) if (target != null) target.release();
  }
}
