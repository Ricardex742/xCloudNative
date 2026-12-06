package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;

/** Draws the calibrated spatial profiles directly from WebRTC's input textures. */
public final class SpatialProfileDrawer implements FsrUpscaler {
  private static final String VERTEX =
      "attribute vec4 in_pos; attribute vec4 in_tc; uniform mat4 tex_mat; " +
      "varying highp vec2 tc; varying highp vec2 profile_uv; " +
      "void main(){gl_Position=in_pos; tc=(tex_mat*in_tc).xy; profile_uv=in_tc.xy;}";

  private static final class Kernel {
    final int period;
    final float[] weights;

    Kernel(int period, JSONArray values) throws JSONException {
      this.period = period;
      int phases = period * period;
      if (values.length() != phases) throw new JSONException("Invalid spatial kernel phase count");
      weights = new float[phases * 20];
      for (int phase = 0; phase < phases; phase++) {
        JSONArray row = values.getJSONArray(phase);
        if (row.length() != 18) throw new JSONException("Invalid spatial kernel sample count");
        for (int j = 0; j < 18; j++) weights[phase * 20 + j] = (float) row.getDouble(j);
      }
    }

    boolean matches(int width, int height, int outputWidth, int outputHeight) {
      return (long) width * period == (long) outputWidth * (period - 1)
          && (long) height * period == (long) outputHeight * (period - 1);
    }
  }

  private static Kernel[] cachedKernels;

  private static synchronized Kernel[] kernels(Context context) {
    if (cachedKernels != null) return cachedKernels;
    try {
      JSONArray tables = new JSONArray(TreatmentShaderDrawer.asset(context, "spatial-profile-weights.json"));
      Kernel[] result = new Kernel[3];
      for (int i = 0; i < result.length; i++) result[i] = new Kernel(i + 2, tables.getJSONArray(i));
      cachedKernels = result;
      return result;
    } catch (JSONException error) {
      throw new IllegalStateException("Spatial profile weights are invalid", error);
    }
  }

  private static final class Parameters implements GlGenericDrawer.ShaderCallbacks {
    final boolean vivid;
    final Kernel kernel;
    int width, height;
    float strength = 1, saturation = 1, brightness, contrast = 1;
    private int sizeLocation, outputLocation, xLocation, yLocation, weightsLocation;
    private int strengthLocation, vividLocation, saturationLocation, brightnessLocation, contrastLocation;
    boolean checkDraw;

    Parameters(boolean vivid, Kernel kernel) {
      this.vivid = vivid;
      this.kernel = kernel;
    }

    @Override public void onNewShader(GlShader shader) {
      sizeLocation = shader.getUniformLocation("source_size");
      xLocation = shader.getUniformLocation("step_x");
      yLocation = shader.getUniformLocation("step_y");
      strengthLocation = shader.getUniformLocation("strength");
      vividLocation = shader.getUniformLocation("vivid");
      saturationLocation = shader.getUniformLocation("saturation");
      brightnessLocation = shader.getUniformLocation("brightness");
      contrastLocation = shader.getUniformLocation("contrast");
      if (kernel != null) {
        outputLocation = shader.getUniformLocation("output_size");
        weightsLocation = shader.getUniformLocation("weights[0]");
      }
      checkDraw = true;
    }

    @Override public void onPrepareShader(GlShader shader, float[] matrix, int fw, int fh, int vw, int vh) {
      GLES20.glUniform2f(sizeLocation, width, height);
      GLES20.glUniform2f(xLocation, matrix[0] / width, matrix[1] / width);
      GLES20.glUniform2f(yLocation, matrix[4] / height, matrix[5] / height);
      GLES20.glUniform1f(strengthLocation, strength);
      GLES20.glUniform1f(vividLocation, vivid ? 1 : 0);
      GLES20.glUniform1f(saturationLocation, saturation);
      GLES20.glUniform1f(brightnessLocation, brightness);
      GLES20.glUniform1f(contrastLocation, contrast);
      if (kernel != null) {
        GLES20.glUniform2f(outputLocation, vw, vh);
        if (checkDraw) {
          GLES20.glUniform4fv(weightsLocation, kernel.weights.length / 4, kernel.weights, 0);
        }
      }
    }
  }

  private static final class Drawer extends GlGenericDrawer {
    private final String source;

    Drawer(String source, Parameters parameters) {
      super(VERTEX, source, parameters);
      this.source = source;
    }

    @Override GlShader createShader(ShaderType type) {
      String fragment = GlGenericDrawer.createFragmentShaderString(source, type)
          .replace("precision mediump float;", "precision highp float;")
          .replace("varying vec2 tc;", "varying highp vec2 tc;");
      return ImageShaderPreparation.compile(VERTEX, fragment);
    }
  }

  private final Context context;
  private final boolean vivid;
  private final String name;
  private Drawer drawer;
  private Parameters parameters;
  private String shaderSource;
  private Kernel[] availableKernels;
  private boolean adaptiveOnly;
  private int width, height, sharpness = 100, saturation = 100, brightness, contrast = 100;
  private int previousWidth, previousHeight, previousOutputWidth, previousOutputHeight;
  private volatile int activePeriod, drawnWidth, drawnHeight;
  private volatile String failure;

  public SpatialProfileDrawer(Context context, boolean vivid, String name) {
    this.context = context.getApplicationContext();
    this.vivid = vivid;
    this.name = name;
  }

  @Override public void configure(int width, int height, int sharpness, int saturation) {
    this.width = width;
    this.height = height;
    this.sharpness = sharpness;
    this.saturation = saturation;
  }

  @Override public void setColorAdjustments(int brightness, int contrast) {
    this.brightness = brightness;
    this.contrast = contrast;
  }

  @Override public boolean drawOes(int texture, float[] matrix, int fw, int fh, int x, int y, int w, int h) {
    return draw(ImageTreatmentPipeline.Input.OES, texture, null, matrix, fw, fh, x, y, w, h);
  }

  @Override public boolean drawRgb(int texture, float[] matrix, int fw, int fh, int x, int y, int w, int h) {
    return draw(ImageTreatmentPipeline.Input.RGB, texture, null, matrix, fw, fh, x, y, w, h);
  }

  @Override public boolean drawYuv(int[] textures, float[] matrix, int fw, int fh, int x, int y, int w, int h) {
    return draw(ImageTreatmentPipeline.Input.YUV, 0, textures, matrix, fw, fh, x, y, w, h);
  }

  private boolean draw(ImageTreatmentPipeline.Input kind, int texture, int[] textures, float[] matrix,
      int fw, int fh, int x, int y, int w, int h) {
    if (failure != null || w <= 0 || h <= 0 || width <= 0 || height <= 0) return false;
    try {
      try {
        render(kind, texture, textures, matrix, fw, fh, x, y, w, h);
      } catch (RuntimeException rejected) {
        if (adaptiveOnly) throw rejected;
        // Some GLES2 drivers cannot dynamically index a uniform array in fragment shaders.
        adaptiveOnly = true;
        release();
        clearErrors();
        render(kind, texture, textures, matrix, fw, fh, x, y, w, h);
      }
      activePeriod = parameters.kernel == null ? 0 : parameters.kernel.period;
      drawnWidth = w;
      drawnHeight = h;
      return true;
    } catch (RuntimeException rejected) {
      failure = "GPU recusou o perfil de imagem";
      try { release(); } catch (RuntimeException ignored) { /* Ordinary rendering will resume. */ }
      clearErrors();
      return false;
    }
  }

  private void render(ImageTreatmentPipeline.Input kind, int texture, int[] textures, float[] matrix,
      int fw, int fh, int x, int y, int w, int h) {
    prepareDrawer(w, h);
    parameters.width = width;
    parameters.height = height;
    parameters.strength = sharpness / 100f;
    parameters.saturation = saturation / 100f;
    parameters.brightness = brightness / 100f;
    parameters.contrast = contrast / 100f;
    switch (kind) {
      case OES: drawer.drawOes(texture, matrix, fw, fh, x, y, w, h); break;
      case RGB: drawer.drawRgb(texture, matrix, fw, fh, x, y, w, h); break;
      case YUV: drawer.drawYuv(textures, matrix, fw, fh, x, y, w, h); break;
    }
    if (parameters.checkDraw) {
      GlUtil.checkNoGLES2Error("spatial image profile");
      parameters.checkDraw = false;
    }
  }

  private void prepareDrawer(int outputWidth, int outputHeight) {
    if (drawer != null && previousWidth == width && previousHeight == height
        && previousOutputWidth == outputWidth && previousOutputHeight == outputHeight) return;
    if (shaderSource == null) {
      shaderSource = TreatmentShaderDrawer.asset(context, "spatial-profile.glsl");
      if (!adaptiveOnly) {
        int[] limit = new int[1];
        GLES20.glGetIntegerv(GLES20.GL_MAX_FRAGMENT_UNIFORM_VECTORS, limit, 0);
        adaptiveOnly = limit[0] < 96;
        if (!adaptiveOnly) availableKernels = kernels(context);
      }
    }
    Kernel selected = null;
    if (!adaptiveOnly && availableKernels != null) {
      for (Kernel kernel : availableKernels) {
        if (kernel.matches(width, height, outputWidth, outputHeight)) {
          selected = kernel;
          break;
        }
      }
    }
    if (drawer == null || parameters.kernel != selected) {
      release();
      parameters = new Parameters(vivid, selected);
      int period = selected == null ? 0 : selected.period;
      drawer = new Drawer("#define PROFILE_PERIOD " + period + "\n" + shaderSource, parameters);
    }
    previousWidth = width;
    previousHeight = height;
    previousOutputWidth = outputWidth;
    previousOutputHeight = outputHeight;
  }

  private static void clearErrors() {
    while (GLES20.glGetError() != GLES20.GL_NO_ERROR) { /* Discard failed shader state. */ }
  }

  @Override public int lastPassCount() { return failure == null && drawnWidth > 0 ? 1 : 0; }

  @Override public String failureReason() { return failure; }

  @Override public String diagnostics() {
    if (failure != null) return name + " · " + failure;
    if (drawnWidth == 0) return name + " · aguardando vídeo";
    return String.format(Locale.US, "%s · 1 passagem · %s · %dx%d", name,
        activePeriod > 0 ? activePeriod + "/" + (activePeriod - 1) + " calibrado" : "adaptativo", drawnWidth, drawnHeight);
  }

  @Override public void release() {
    if (drawer != null) drawer.release();
    drawer = null;
    parameters = null;
  }
}
