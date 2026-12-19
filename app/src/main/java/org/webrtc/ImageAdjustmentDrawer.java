package org.webrtc;

import android.opengl.GLES20;

/** Optional single-pass color/unsharp filter using the existing WebRTC OES/RGB/YUV shader adapter. */
public final class ImageAdjustmentDrawer extends GlGenericDrawer {
    private static final String FRAGMENT_SHADER =
        "uniform float sharpness;\n" +
        "uniform float saturation;\n" +
        "uniform float brightness;\n" +
        "uniform float contrast_adjust;\n" +
        "uniform vec2 step_x;\n" +
        "uniform vec2 step_y;\n" +
        "/* LAB_DETAIL */\n" +
        "void main() {\n" +
        "  vec3 color = sample(tc).rgb;\n" +
        "  if (sharpness > 0.0) {\n" +
        "    vec3 w = sample(clamp(tc - step_x, 0.0, 1.0)).rgb;\n" +
        "    vec3 e = sample(clamp(tc + step_x, 0.0, 1.0)).rgb;\n" +
        "    vec3 n = sample(clamp(tc + step_y, 0.0, 1.0)).rgb;\n" +
        "    vec3 s = sample(clamp(tc - step_y, 0.0, 1.0)).rgb;\n" +
        "    color = autoFinish(clamp(color + labDetail(color,w,e,n,s,sharpness), 0.0, 1.0),color,w,e,n,s);\n" +
        "  }\n" +
        "  if (saturation != 1.0) {\n" +
        "    float luminance = dot(color, vec3(0.299, 0.587, 0.114));\n" +
        "    color = mix(vec3(luminance), color, saturation);\n" +
        "  }\n" +
        "  if (brightness != 0.0 || contrast_adjust != 0.0) color = (color - 0.5) * (1.0 + contrast_adjust) + 0.5 + brightness;\n" +
        "  gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);\n" +
        "}\n";

    private static final class Adjustments implements ShaderCallbacks {
        float automatic;
        int automaticLocation;
        volatile float sharpness = 0;
        volatile float saturation = 1;
        volatile float brightness = 0, contrast = 0;
        volatile int width = 1920;
        volatile int height = 1080;
        private int sharpnessLocation, saturationLocation, stepXLocation, stepYLocation, brightnessLocation, contrastLocation;
        // Uniforms belong to the linked program. Invalidate on re-link or texture type change.
        private float lastAutomatic, lastSharpness, lastSaturation, lastBrightness, lastContrast;
        private float lastX, lastY, lastU, lastV;
        public void onNewShader(GlShader shader) {
            lastAutomatic = lastSharpness = lastSaturation = lastBrightness = lastContrast = Float.NaN;
            lastX = lastY = lastU = lastV = Float.NaN;
            automaticLocation=shader.getUniformLocation("auto_filter");
            sharpnessLocation=shader.getUniformLocation("sharpness");
            saturationLocation=shader.getUniformLocation("saturation");
            brightnessLocation=shader.getUniformLocation("brightness");contrastLocation=shader.getUniformLocation("contrast_adjust");
            stepXLocation=shader.getUniformLocation("step_x");
            stepYLocation=shader.getUniformLocation("step_y");
        }
        public void onPrepareShader(GlShader shader, float[] matrix, int frameWidth, int frameHeight, int viewportWidth, int viewportHeight) {
            float a = automatic, s = sharpness, sat = saturation, b = brightness, c = contrast;
            if (a != lastAutomatic) GLES20.glUniform1f(automaticLocation, lastAutomatic = a);
            if (s != lastSharpness) GLES20.glUniform1f(sharpnessLocation, lastSharpness = s);
            if (sat != lastSaturation) GLES20.glUniform1f(saturationLocation, lastSaturation = sat);
            if (b != lastBrightness) GLES20.glUniform1f(brightnessLocation, lastBrightness = b);
            if (c != lastContrast) GLES20.glUniform1f(contrastLocation, lastContrast = c);
            if (s == 0) return;
            int w = Math.max(1, width), h = Math.max(1, height);
            float x = matrix[0] / w, y = matrix[1] / w, u = matrix[4] / h, v = matrix[5] / h;
            if (x != lastX || y != lastY) GLES20.glUniform2f(stepXLocation, lastX = x, lastY = y);
            if (u != lastU || v != lastV) GLES20.glUniform2f(stepYLocation, lastU = u, lastV = v);
        }
    }
    private final Adjustments adjustments;
    public ImageAdjustmentDrawer() { this(new Adjustments()); }
    private ImageAdjustmentDrawer(Adjustments adjustments) { super(LabDetailShader.expand(FRAGMENT_SHADER),adjustments); this.adjustments=adjustments; }
    @Override GlShader createShader(ShaderType type) {
        return ImageShaderPreparation.measure(() -> super.createShader(type));
    }
    public void setAutomaticFilter(int percent) { adjustments.automatic = percent/100f; }
    public void configure(int sharpness, int saturation, int width, int height) { configure(sharpness,saturation,width,height,0,100); }
    public void configure(int sharpness, int saturation, int width, int height, int brightness, int contrast) {
        adjustments.brightness=Math.max(-50,Math.min(50,brightness))/100f;
        adjustments.contrast=Math.max(50,Math.min(150,contrast))/100f-1f;
        adjustments.sharpness=Math.max(0,Math.min(100,sharpness))/100f;
        adjustments.saturation=Math.max(0,Math.min(200,saturation))/100f;
        adjustments.width=width; adjustments.height=height;
    }
}
