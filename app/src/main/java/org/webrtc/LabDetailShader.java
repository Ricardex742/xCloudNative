package org.webrtc;

/** Single-pass detail protection shared by native, FSR and lab finishing. */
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
      // A weak one-sided step has a gradient across one axis. Both sides of
      // a thin stroke agree. Use a continuous weight, independent of screen
      // position, so scrolling across codec block boundaries does not pulse.
      float labSeam(float span,float dx,float dy,float residual) {
        // One-sided and diagonal steps change one and two taps respectively.
        // A thin line has matching opposite taps, so the span vetoes it.
        float mismatch=abs(dx+dy-4.*abs(residual))+(span-max(dx,dy));
        return clamp((22./255.-span)*31.875,0.,1.)*clamp((11./255.-mismatch)*(255./9.),0.,1.);
      }
      // One gain controls four bounded corrections on the existing cross. Protect
      // thin HUD strokes, hard edges and real color transitions. No extra taps or history.
      uniform float auto_filter;
      vec3 autoFinish(vec3 color,vec3 center,vec3 w,vec3 e,vec3 n,vec3 s) {
        // The fixed TV pass only calls this function with a positive weight.
        #ifndef TV_FIXED_FINISH
        if (auto_filter <= 0.) return color;
        #endif
        vec3 residual=center-.25*(w+e+n+s);
        float dy=labY(residual);
        float span=labSpan(w,e,n,s);
        float energy=max(span,abs(dy)*2.);
        float horizontal=abs(labY(w)-labY(e)),vertical=abs(labY(n)-labY(s));
        float softEdge=1.,ridge=0.,y=dy;
        #ifdef TV_LIGHT_PEAK
        // In this band energy < .035 and span < 3/255, hence
        // softEdge=clean=1, ridge=0, AA=0 and |dy| < .027.
        // Chroma still needs its own test on isoluminant strokes.
        if(max(span*86.,abs(dy)*58.)>1.)
        #endif
        {
          softEdge=1.-smoothstep(.035,.11,energy);
          // Limit AA to slanted edges. Opposite neighbors agree on straight strokes.
          float slope=min(horizontal,vertical);
          // Both ends of a real thin line agree along its axis. Unlike an isolated
          // error, the four neighbors still span the line and its background.
          ridge=smoothstep(3./255.,10./255.,span-max(horizontal,vertical));
          // Smooth quantization chatter without adding a second edge detector.
          float clean=max(softEdge,.55*(1.-smoothstep(.068,.146,energy)))*(1.-ridge);
          float aa=.4*smoothstep(.03,.11,slope)*(1.-smoothstep(.16,.32,energy));
          y=clamp(dy,-.027,.027)*max(clean,aa);
        }
        vec3 fringe=residual-dy;
        float chroma=.65*softEdge*(1.-smoothstep(.018,.065,max(max(abs(fringe.r),abs(fringe.g)),abs(fringe.b))));
        return clamp(color-auto_filter*(vec3(y)+fringe*chroma*(1.-ridge)),0.,1.);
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
        float dx=abs(labY(w)-labY(e)),dy=abs(labY(n)-labY(s)),across=max(dx,dy);
        #ifdef TV_LIGHT_PEAK
        // Below the support ramp both gains are negative. The positive
        // highlight/halo ceilings and the boost on positive gains are inert.
        // Check chroma support as well, including on isoluminant strokes.
        if(support<=.0175)return d*mix(-.43,-.52,labSeam(span,dx,dy,labY(d)));
        #endif
        float gain=mix(-.43,1.,smoothstep(4.5/255.,15./255.,support));
        gain=mix(gain,-.52,labSeam(span,dx,dy,labY(d)));
        // A point with no neighboring support can be a star or a compression
        // spike. Keep the bright point without increasing its amplitude.
        gain=min(gain,smoothstep(0.,8./255.,span));
        // Preserve hue by limiting a single gain, including on isoluminant edges.
        // Limit the boost across medium steps before bright rims form.
        float hard=clamp(23.*max(across,.44*peak)-1.81,0.,1.);
        // Retain microcontrast on supported mid-frequency texture.
        gain+=.41*max(0.,gain)*(1.-hard);
        float limit=mix(.058,2.8/255.,hard);
        return d*(amount*min(gain,limit/max(peak,.0001)));
      }
      """;

  static String expand(String shader) {
    return shader.replace("/* LAB_DETAIL */", DETAIL);
  }
}
