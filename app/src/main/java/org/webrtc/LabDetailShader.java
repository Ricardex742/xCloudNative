package org.webrtc;

/** Single-pass detail protection shared by the lab, manual sharpening and the spatial presets. */
final class LabDetailShader {
  private LabDetailShader() {}

  // No sampler or frame history. At 100%, raw unsharp masking would double isolated
  // quantization errors. Measure support *without* the center, so a spike cannot
  // vote for itself. A real line or edge has neighbors at different levels.
  private static final String DETAIL = """
      float labY(vec3 c) { return dot(c,vec3(.2126,.7152,.0722)); }
      float labSpan(vec3 w,vec3 e,vec3 n,vec3 s) {
        float a=labY(w),b=labY(e),c=labY(n),f=labY(s);
        return max(max(a,b),max(c,f))-min(min(a,b),min(c,f));
      }
      // One gain controls four bounded corrections on the existing cross. Protect
      // thin HUD strokes, hard edges and real color transitions. No extra taps or history.
      uniform float auto_filter;
      vec3 autoFinish(vec3 color,vec3 center,vec3 w,vec3 e,vec3 n,vec3 s) {
        if (auto_filter <= 0.) return color;
        vec3 residual=center-.25*(w+e+n+s);
        float dy=labY(residual);
        float span=labSpan(w,e,n,s);
        float energy=max(span,abs(dy)*2.);
        float flatArea=1.-smoothstep(.008,.030,energy);
        float softEdge=1.-smoothstep(.035,.11,energy);
        // Deband shallow steps, then remove compression residuals of up to a few codes.
        float clean=mix(softEdge,.6,flatArea);
        // Limit AA to slanted edges. Opposite neighbors agree on straight strokes.
        float slope=min(abs(labY(w-e)),abs(labY(n-s)));
        float aa=.4*smoothstep(.03,.11,slope)*(1.-smoothstep(.16,.32,energy));
        float y=clamp(dy,-.025,.025)*max(clean,aa);
        vec3 fringe=residual-dy;
        float chroma=.5*softEdge*(1.-smoothstep(.018,.065,max(max(abs(fringe.r),abs(fringe.g)),abs(fringe.b))));
        return clamp(color-auto_filter*(vec3(y)+fringe*chroma),0.,1.);
      }
      vec3 labDetail(vec3 center,vec3 w,vec3 e,vec3 n,vec3 s,float amount) {
        vec3 d=center-.25*(w+e+n+s);
        float span=labSpan(w,e,n,s);
        float peak=max(max(abs(d.r),abs(d.g)),abs(d.b));
        // Cancel small codec steps, leave clean ramps alone. Strong chromatic
        // details and small bright highlights must survive even at equal luma.
        // Isolated, medium-strength block errors are common in bright gradients.
        // Keep the response to supported strokes independent of their brightness.
        float support=max(span,.48*peak-8./255.);
        float gain=mix(-.48,1.,smoothstep(5./255.,16./255.,support));
        // Tighten the overshoot bound around high-contrast HUD edges.
        float limit=.175-.115*min(span,1.);
        return clamp(d*(amount*gain),vec3(-limit),vec3(limit));
      }
      """;

  static String expand(String shader) {
    return shader.replace("/* LAB_DETAIL */", DETAIL);
  }
}
