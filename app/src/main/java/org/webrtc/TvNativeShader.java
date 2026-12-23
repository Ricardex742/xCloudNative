package org.webrtc;

/** Shared specialization for single-pass, native-grid TV filters. */
final class TvNativeShader {
  private TvNativeShader() {}

  static boolean eligible(boolean tv, int fw, int fh, int x, int y, int w, int h) {
    return tv && x == 0 && y == 0 && fw == 1920 && fh == 1080 && w == fw && h == fh;
  }

  // The decoder may crop or flip either axis. Only a rotation or shear
  // requires the cross terms of the texture transform.
  static boolean axisAligned(float[] matrix) {
    return matrix[1]==0f && matrix[4]==0f;
  }

  // Each 2x2 group already fetched the center and one neighbor on each axis.
  // A checker in the fourth component tests whether the differences come from
  // this row/column. Use explicit taps for coarse, shifted or unsupported derivatives.
  // Callers only use symmetric cross operations, so the order within a pair is free.
  private static final String CROSS = """
      void tvCross(vec2 p, vec3 center, out highp vec3 a, out highp vec3 b, out highp vec3 c, out highp vec3 d) {
      #ifdef TV_QUAD
        vec2 side = mod(floor(gl_FragCoord.xy), 2.) * 2. - 1.;
        vec4 lane = vec4(center, side.x * side.y);
        vec4 dx = dFdx(lane), dy = dFdy(lane);
        a = tvSample(p, vec2(side.x, 0.));
        c = tvSample(p, vec2(0., side.y));
        if (dx.w == 2. * side.y && dy.w == 2. * side.x) {
          b = center - side.x * dx.rgb;
          d = center - side.y * dy.rgb;
        } else {
          b = tvSample(p, vec2(-side.x, 0.));
          d = tvSample(p, vec2(0., -side.y));
        }
      #else
        a = tvSample(p, vec2(-1., 0.));
        b = tvSample(p, vec2( 1., 0.));
        c = tvSample(p, vec2(0., -1.));
        d = tvSample(p, vec2(0.,  1.));
      #endif
      }
      """;

  static String fragment(String source) {
    return fragment(source,true);
  }

  static String fragment(String source,boolean reuseQuad) {
    String program=source.replace("/* TV_CROSS */", CROSS);
    if (!reuseQuad) return "#define TV_NATIVE 1\n" + program;
    return """
        #if defined(GL_OES_standard_derivatives) && defined(GL_FRAGMENT_PRECISION_HIGH)
        #extension GL_OES_standard_derivatives : enable
        #define TV_QUAD 1
        #endif
        #define TV_NATIVE 1
        """ + program;
  }
}
