package org.webrtc;

import android.opengl.GLES20;

/** Exact 2x copy to the opaque, origin-aligned UHD window. Requires GLES 3. */
public final class TvUhdPresenter {
  // One oversized triangle covers every pixel without a diagonal or any
  // attributes. The source FBO already includes the decoder transform.
  static final String VERTEX =
      "#version 300 es\n" +
      "out highp vec2 grid;\n" +
      "void main(){\n" +
      "  vec2 corner=vec2((gl_VertexID<<1)&2,gl_VertexID&2);\n" +
      "  grid=corner*vec2(1920.,1080.);\n" +
      "  gl_Position=vec4(corner*2.-1.,0.,1.);\n" +
      "}";
  // A single highp interpolant carries i+{.25,.75}. Scaling on the
  // vertices leaves only the phase correction in the fragment. Keep
  // i+{.3125,.6875} and the single filtered read of the original copy.
  static final String FRAGMENT =
      "#version 300 es\n" +
      "precision highp float;\n" +
      "uniform lowp sampler2D tex;\n" +
      "in highp vec2 grid;\n" +
      "out highp vec4 color;\n" +
      "void main(){\n" +
      "  const vec2 size=vec2(1920.,1080.);\n" +
      "  highp vec2 uv=grid*(.75/size)+.125/size+floor(grid)*(.25/size);\n" +
      "  color=texture(tex,uv);\n" +
      "}";

  private final GlShader shader = ImageShaderPreparation.compile(VERTEX, FRAGMENT);

  public TvUhdPresenter() {
    try {
      shader.useProgram();
      GLES20.glUniform1i(shader.getUniformLocation("tex"), 0);
      GlUtil.checkNoGLES2Error("TV UHD sampler");
    } catch (RuntimeException error) {
      release();
      throw error;
    }
  }

  public void draw(int texture) {
    shader.useProgram();
    GLES20.glViewport(0, 0, 3840, 2160);
    GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
    try {
      GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
      GlUtil.checkNoGLES2Error("TV UHD triangle");
    } finally {
      GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0);
    }
  }

  public void release() {
    shader.release();
  }
}
