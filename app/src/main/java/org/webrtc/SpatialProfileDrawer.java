package org.webrtc;

import android.content.Context;
import android.opengl.GLES20;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;

/** Draws the calibrated spatial profiles directly from WebRTC's input textures. */
public final class SpatialProfileDrawer implements FsrUpscaler {
  // Numeric values are shared with the TV_QHD_MODE preprocessor switch.
  private static final int STANDARD = 0, TV_CALIBRATED = 1, TV_LIGHT = 2, TV_NATIVE = 3;
  private static final String VERTEX =
      "attribute vec4 in_pos; attribute vec4 in_tc; uniform mat4 tex_mat; " +
      "varying highp vec2 tc; varying highp vec2 profile_uv; " +
      "void main(){gl_Position=in_pos; tc=(tex_mat*in_tc).xy; profile_uv=in_tc.xy;}";

  private static final class Kernel {
    final int period;
    final float[] weights;

    Kernel(int period, JSONArray values, int rowSize) throws JSONException {
      this.period = period;
      int phases = period * period;
      if (values.length() != phases) throw new JSONException("Invalid spatial kernel phase count");
      int stride = (rowSize + 3) / 4 * 4;
      weights = new float[phases * stride];
      for (int phase = 0; phase < phases; phase++) {
        JSONArray row = values.getJSONArray(phase);
        if (row.length() != rowSize) throw new JSONException("Invalid spatial kernel sample count");
        for (int j = 0; j < rowSize; j++) weights[phase * stride + j] = (float) row.getDouble(j);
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
      for (int i = 0; i < result.length; i++) result[i] = new Kernel(i + 2, tables.getJSONArray(i), 18);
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
    float strength = 1, simpleSharpness, saturation = 1, brightness, contrast = 1;
    float automatic;
    private int automaticLocation, sizeLocation, outputLocation, xLocation, yLocation, weightsLocation;
    private int strengthLocation, simpleSharpnessLocation, vividLocation, saturationLocation, brightnessLocation, contrastLocation;
    private int lastWidth, lastHeight, lastOutputWidth, lastOutputHeight;
    private float lastXX, lastXY, lastYX, lastYY;
    private float lastStrength, lastSimpleSharpness, lastSaturation, lastBrightness, lastContrast;
    boolean checkDraw;

    Parameters(boolean vivid, Kernel kernel) {
      this.vivid = vivid;
      this.kernel = kernel;
    }

    @Override public void onNewShader(GlShader shader) {
      automaticLocation = shader.getUniformLocation("auto_filter");
      sizeLocation = shader.getUniformLocation("source_size");
      xLocation = shader.getUniformLocation("step_x");
      yLocation = shader.getUniformLocation("step_y");
      strengthLocation = shader.getUniformLocation("strength");
      simpleSharpnessLocation = shader.getUniformLocation("simple_sharpness");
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
      GLES20.glUniform1f(automaticLocation, automatic);
      // Uniforms belong to the linked program and persist between draws, including texture rebinds.
      if (checkDraw || width != lastWidth || height != lastHeight || matrix[0] != lastXX
          || matrix[1] != lastXY || matrix[4] != lastYX || matrix[5] != lastYY) {
        GLES20.glUniform2f(sizeLocation, width, height);
        GLES20.glUniform2f(xLocation, matrix[0] / width, matrix[1] / width);
        GLES20.glUniform2f(yLocation, matrix[4] / height, matrix[5] / height);
        lastWidth = width;
        lastHeight = height;
        lastXX = matrix[0];
        lastXY = matrix[1];
        lastYX = matrix[4];
        lastYY = matrix[5];
      }
      if (checkDraw || strength != lastStrength || simpleSharpness != lastSimpleSharpness || saturation != lastSaturation
          || brightness != lastBrightness || contrast != lastContrast) {
        GLES20.glUniform1f(strengthLocation, strength);
        GLES20.glUniform1f(simpleSharpnessLocation, simpleSharpness);
        GLES20.glUniform1f(saturationLocation, saturation);
        GLES20.glUniform1f(brightnessLocation, brightness);
        GLES20.glUniform1f(contrastLocation, contrast);
        lastStrength = strength;
        lastSimpleSharpness = simpleSharpness;
        lastSaturation = saturation;
        lastBrightness = brightness;
        lastContrast = contrast;
      }
      if (kernel != null && (checkDraw || vw != lastOutputWidth || vh != lastOutputHeight)) {
        GLES20.glUniform2f(outputLocation, vw, vh);
        lastOutputWidth = vw;
        lastOutputHeight = vh;
      }
      if (checkDraw) {
        GLES20.glUniform1f(vividLocation, vivid ? 1 : 0);
        if (kernel != null) GLES20.glUniform4fv(weightsLocation, kernel.weights.length / 4, kernel.weights, 0);
      }
    }
  }

  private static final class Drawer extends GlGenericDrawer {
    private final String source;
    final Parameters parameters;

    Drawer(String source, Parameters parameters) {
      super(VERTEX, source, parameters);
      this.source = source;
      this.parameters = parameters;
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
  private TextureDrawers<Drawer> drawers;
  private Kernel activeKernel;
  private String shaderSource;
  private Kernel[] availableKernels;
  private final boolean television;
  private boolean adaptiveOnly, tvKernelRejected, preferLightTvScaling, sharedCross;
  private volatile boolean compactScaling;
  private int fragmentUniformVectors;
  private Kernel tvKernel;
  private int tvMode;
  private volatile int drawnTvMode;
  private int width, height, sharpness = 100, simpleSharpness, saturation = 100, brightness, contrast = 100;
  private int previousWidth, previousHeight, previousOutputWidth, previousOutputHeight;
  private volatile int activePeriod, drawnWidth, drawnHeight;
  private volatile String failure;

  public SpatialProfileDrawer(Context context, boolean vivid, String name, boolean television) {
    this.television = television;
    this.context = context.getApplicationContext();
    this.vivid = vivid;
    this.name = name;
  }

  public void setPreferLightScaling(boolean compact, boolean preferLight) {
    if (compactScaling != compact || preferLightTvScaling != preferLight) {
      compactScaling = compact;
      preferLightTvScaling = preferLight;
      previousOutputWidth = 0;
    }
  }

  public boolean isCalibratedTvQhd() { return drawnTvMode == TV_CALIBRATED; }

  private float automatic;
  @Override public void setAutomaticFilter(int percent) { automatic = percent / 100f; }
  @Override public void configure(int width, int height, int sharpness, int saturation) {
    this.width = width;
    this.height = height;
    this.sharpness = sharpness;
    this.saturation = saturation;
  }

  @Override public void setSimpleSharpness(int amount) {
    simpleSharpness = Math.max(0, Math.min(100, amount));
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
        // Some GLES2 drivers reject dynamically indexed fragment uniforms at link or draw time.
        if (tvMode == TV_CALIBRATED || tvMode == TV_NATIVE) tvKernelRejected = true;
        else if (adaptiveOnly || tvMode == TV_LIGHT) throw rejected;
        else adaptiveOnly = true;
        release();
        clearErrors();
        render(kind, texture, textures, matrix, fw, fh, x, y, w, h);
      }
      activePeriod = activeKernel == null ? 0 : activeKernel.period;
      drawnTvMode = tvMode;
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
    Drawer drawer = drawers.get(kind == ImageTreatmentPipeline.Input.RGB);
    Parameters parameters = drawer.parameters;
    parameters.automatic = automatic;
    parameters.width = width;
    parameters.height = height;
    parameters.strength = sharpness / 100f;
    parameters.simpleSharpness = simpleSharpness / 100f;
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
    if (drawers != null && previousWidth == width && previousHeight == height
        && previousOutputWidth == outputWidth && previousOutputHeight == outputHeight) return;
    if (shaderSource == null) {
      shaderSource = LabDetailShader.expand(TreatmentShaderDrawer.asset(context, "spatial-profile.glsl"));
      int[] limit = new int[1];
      GLES20.glGetIntegerv(GLES20.GL_MAX_FRAGMENT_UNIFORM_VECTORS, limit, 0);
      fragmentUniformVectors = limit[0];
      adaptiveOnly = fragmentUniformVectors < 96;
    }
    Kernel selected = null;
    int selectedTvMode = STANDARD;
    if (television && outputWidth <= width && outputHeight <= height && !tvKernelRejected) {
      // A subpixel shift alone becomes identity at 1:1. Share the neighborhood
      // between the profile and manual sharpening, even on the compact TV tier.
      selectedTvMode = TV_NATIVE;
    } else if (compactScaling) {
      selectedTvMode = TV_LIGHT;
    } else if (television && width == 1920 && height == 1080 && outputWidth == 2560 && outputHeight == 1440) {
      selectedTvMode = preferLightTvScaling || tvKernelRejected || fragmentUniformVectors < 80 ? TV_LIGHT : TV_CALIBRATED;
      if (selectedTvMode == TV_CALIBRATED) {
        if (tvKernel == null) {
          try {
            String coefficients = TreatmentShaderDrawer.asset(context, "spatial-tv-qhd.json");
            tvKernel = new Kernel(4, new JSONArray(coefficients), 16);
          } catch (JSONException error) {
            throw new IllegalStateException("Invalid TV QHD spatial kernel", error);
          }
        }
        selected = tvKernel;
      }
    } else if (!adaptiveOnly) {
      if (availableKernels == null) availableKernels = kernels(context);
      for (Kernel kernel : availableKernels) {
        if (kernel.matches(width, height, outputWidth, outputHeight)) {
          selected = kernel;
          break;
        }
      }
    }
    boolean share = !television && !adaptiveOnly && selectedTvMode == STANDARD && selected == null &&
        width == outputWidth && height == outputHeight;
    if (drawers == null || activeKernel != selected || tvMode != selectedTvMode || share != sharedCross) {
      release();
      sharedCross = share;
      tvMode = selectedTvMode;
      activeKernel = selected;
      int period = selected == null ? 0 : selected.period;
      // Keep the compact path and the retry after a driver rejection on the simpler shader.
      boolean fineDetail = !television && !adaptiveOnly && tvMode == STANDARD && period == 0;
      String code = "#define PROFILE_PERIOD " + period + "\n#define TV_QHD_MODE " + tvMode + "\n"
          + (fineDetail ? "#define PROFILE_FINE_DETAIL 1\n" : "")
          + (share ? "#define PROFILE_SHARED_CROSS 1\n" : "") + shaderSource;
      drawers = new TextureDrawers<>(() -> new Drawer(code, new Parameters(vivid, activeKernel)));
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
        drawnTvMode == TV_NATIVE ? "TV nativo" : drawnTvMode == TV_CALIBRATED ? "TV QHD calibrado" : drawnTvMode == TV_LIGHT ? (compactScaling ? "espacial leve" : "TV QHD leve") :
        activePeriod > 0 ? activePeriod + "/" + (activePeriod - 1) + " calibrado" : "adaptativo", drawnWidth, drawnHeight);
  }

  @Override public void release() {
    if (drawers != null) drawers.release();
    drawers = null;
    activeKernel = null;
  }
}
