// xCloudNative image laboratory, MIT. Independent implementation; no vendor models.
#ifdef LAB_RESTORE
varying vec2 tc;
#ifdef LAB_EXTERNAL
uniform samplerExternalOES source;
uniform vec2 mirror_axis;
#else
uniform sampler2D source;
#endif
uniform vec2 frame_size;
uniform int protection,comparison;
#define output_size frame_size
const float saturation=1.,brightness=0.,contrast_adjust=0.;
const int graded_sdr=0;
#elif defined(LAB_FINISH)
// The finish already runs on the output grid. Its RGB input is independent
// of the unmodified capture used by the HUD and temporal guards.
uniform sampler2D source;
uniform vec2 frame_size;
#define output_size frame_size
const bool scaler_only=false;
const int graded_sdr=SDR_TONE;
uniform int protection,comparison;
#ifdef TV_PEAK_PROFILE
const float saturation=1.,brightness=0.,contrast_adjust=0.;
#endif
#ifdef LAB_TEMPORAL
uniform bool history_ready;
#endif
#else
precision highp float;
varying vec2 tc;
uniform sampler2D source,processed;
uniform vec2 frame_size,stage_size,output_size;
uniform float saturation,brightness,contrast_adjust;
uniform int protection,comparison,graded_sdr;
uniform bool scaler_only;
#endif
// Match the Rec.709 basis in lab-flow and restoreCross. In the fused
// program both stages now share the five luminance calculations.
float y(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
vec3 labAt(vec2 p){
#ifdef LAB_EXTERNAL
 // Match WebRTC's OES copy and the original sampler2D precision.
 // On the native grid the outer tap reaches at most half a texel
 // beyond the edge. OES clamps it, including on mirrored axes.
 return texture2D(source,abs(p-mirror_axis)).rgb;
#else
 return texture2D(source,clamp(p,.5/frame_size,1.-.5/frame_size)).rgb;
#endif
}
// Left and right zones mirror each other. Their feathered edges
// never overlap, so the nearer screen side supplies both horizontal masks.
float cornerHud(vec2 p){
 float x=min(p.x,1.-p.x);
 float side=smoothstep(-.015,.015,x);
 vec2 edges=1.-smoothstep(vec2(.285,.335),vec2(.315,.365),vec2(x));
 vec2 rows=smoothstep(vec2(.725,-.015),vec2(.755,.015),vec2(p.y))
          *(1.-smoothstep(vec2(.985,.235),vec2(1.015,.265),vec2(p.y)));
 return side*max(edges.x*rows.x,edges.y*rows.y);
}
vec3 linearLight(vec3 c){return mix(c/12.92,pow((c+.055)/1.055,vec3(2.4)),step(vec3(.04045),c));}
vec3 encodedLight(vec3 c){return mix(c*12.92,1.055*pow(max(c,vec3(0)),vec3(1./2.4))-.055,step(vec3(.0031308),c));}
// Saturation and the limits on a processed RGB change use the same
// display pivot. Keep them independent of motion and edge detection.
float displayLuma(vec3 c){return dot(c,vec3(.299,.587,.114));}
vec3 colors(vec3 c){float l=displayLuma(c);c=mix(vec3(l),c,saturation);return clamp((c-.5)*(1.+contrast_adjust)+.5+brightness,0.,1.);}
#ifdef LAB_TEMPORAL
uniform sampler2D history_tex,flow_tex;
// Resolve at the actual output sample location. The previous source grid
// may provide a closer sample than the two interpolated current pixels.
// Only carry a bounded change in luminance across the SDR color transform.
float reconstruct(vec3 raw,float c,float lo,float hi,float residual,float ridge){
 #ifdef LAB_FINISH
 if(!history_ready)return 0.;
 #endif
 vec4 motion=texture2D(flow_tex,tc);
 vec2 offset=(motion.xy*255.-128.)/16.;
 vec2 uv=tc+offset/frame_size;
 vec2 border=.5/frame_size;
 if(motion.z<=0. || any(lessThan(uv,border)) || any(greaterThan(uv,1.-border)))return 0.;
 vec3 old=texture2D(history_tex,uv).rgb;
 vec3 diff=abs(old-raw);
 float range=hi-lo;
 float variance=max(0.,128.*motion.w-dot(offset,offset));
 float trust=motion.z*(1.-smoothstep(.26,1.35,variance))*(1.-smoothstep(.026,.075,max(diff.r,max(diff.g,diff.b))));
 // Suppress ghosts on moving silhouettes, HUD and newly exposed surfaces.
 trust*=1.-smoothstep(.070,.18,range);
 if(trust<=0.)return 0.;
 float correction=clamp(y(old),lo,hi)-c;
 // At native size, stabilize only fluctuations which oppose the current
 // high-frequency residual. Never carry a uniform exposure change forward.
 float noise=(1.-smoothstep(.024,.079,range))*smoothstep(.001,.012,abs(residual));
 // A faint compression error should settle toward the neighborhood
 // average, but never erase a thin feature shared by opposite taps.
 float stable=clamp(correction,min(0.,-residual),max(0.,-residual))*noise*(1.-ridge);
 if(any(greaterThan(output_size,frame_size))){
  // Low-resolution compression errors spread to multiple output pixels.
  // Limit the historical contribution on enlarged cinema grades.
  bool scaledTone=graded_sdr==1 && !scaler_only;
  if(scaledTone)stable*=.70;
  // Interleave the two source grids along the axis with the most useful
  // fractional displacement. Even at 2x two interpolated samples can have
  // identical phases, so fetch the two real bracketing texels instead.
  vec2 a=.5-fract(tc*frame_size),b=.5-fract(uv*frame_size);
  vec2 gap=abs(a-b);
  vec2 valid=step(a*b,vec2(.00001))*step(frame_size+.5,output_size);
  vec2 quality=valid*smoothstep(.06,.25,gap)*(1.-smoothstep(.70,.98,gap));
  vec2 axis=quality.x>=quality.y?vec2(1.,0.):vec2(0.,1.);
  float coverage=max(quality.x,quality.y);
  if(coverage>0.){
   vec3 currentTap=texture2D(source,tc+a*axis/frame_size).rgb;
   vec3 historyTap=texture2D(history_tex,uv+b*axis/frame_size).rgb;
   float left=y(currentTap),right=y(historyTap);
   // Matching bilinear samples can hide opposite subpixel color edges.
   // Suppress only the cross-frame detail if the two real samples disagree.
   vec3 colorEdge=abs((historyTap-right)-(currentTap-left));
   coverage*=1.-smoothstep(.045,.13,max(colorEdge.r,max(colorEdge.g,colorEdge.b)));
   float t=abs(dot(a,axis))/max(.001,dot(gap,axis));
   float detail=clamp(mix(left,right,t),lo,hi)-c;
   // Newly visible texture must not be inferred from a poor directional match.
   coverage*=1.-smoothstep(.012,.032,abs(correction));
   float extra=scaledTone ? .55*clamp(detail,-.012,.012) : .65*clamp(detail,-.018,.018);
   return trust*mix(.54*stable,extra,coverage);
  }
 }
 return trust*.54*stable;
}
#endif
#ifdef LAB_FINISH
void labFinish(vec3 enhanced){
#else
void main(){
#endif
 vec3 raw=labAt(tc),base=colors(raw);
 if(comparison==1||(comparison==2&&tc.x<.5)){gl_FragColor=vec4(base,1.);return;}
 #if !defined(LAB_FINISH) && !defined(LAB_RESTORE)
 vec2 d=.25/output_size;
 // Four bilinear samples resolve the intermediate image; at 2x this is the
 // exact 2x2 linear-light average. Never sharpen again after reducing the image.
 vec3 enhanced;
 if(stage_size.x>output_size.x*1.01||stage_size.y>output_size.y*1.01)
  enhanced=encodedLight((linearLight(texture2D(processed,tc+vec2(-d.x,-d.y)).rgb)+linearLight(texture2D(processed,tc+vec2(d.x,-d.y)).rgb)+
            linearLight(texture2D(processed,tc+vec2(-d.x,d.y)).rgb)+linearLight(texture2D(processed,tc+d).rgb))*.25);
 else enhanced=texture2D(processed,tc).rgb;
 #ifndef LAB_TEMPORAL
 if(scaler_only){gl_FragColor=vec4(enhanced,1.);return;}
 #endif
 #endif
 vec2 px=1./frame_size;
 vec3 west=labAt(tc-vec2(px.x,0)),east=labAt(tc+vec2(px.x,0));
 vec3 north=labAt(tc+vec2(0,px.y)),south=labAt(tc-vec2(0,px.y));
 #ifdef LAB_RESTORE
 // This pass changes only luma. Keep the signed value through cleanup
 // and HUD protection, and quantize once at the output surface.
 float dl=restoreCross(raw,west,east,north,south);
 #endif
 float c=y(raw),w=y(west),e=y(east),n=y(north),s=y(south);
 float upper=max(max(w,e),max(n,s)),lower=min(min(w,e),min(n,s));
 float hi=max(c,upper),lo=min(c,lower);
 float range=hi-lo;
 float mask=0.;
 if(protection==1){
  // Conservative thin-feature heuristic, not OCR or semantic HUD detection.
  float thin=max(abs(w+e-2.*c),abs(n+s-2.*c));
  mask=smoothstep(.18,.45,range)*smoothstep(.12,.35,thin);
 }else if(protection==2){
  mask=cornerHud(tc);
 }
 // Change-only composition preserves the base. Bound luma and chroma changes
 // independently so codec noise, neural residuals and edges cannot explode.
 float limit=mix(.025,.10,smoothstep(.02,.20,range));
 #ifndef LAB_RESTORE
 vec3 delta=enhanced-base;
 float dl=displayLuma(delta);
 vec3 chroma=delta-vec3(dl);
 // A deliberate SDR grade can exceed the restoration-only cap even on flat colors.
 // Keep its headroom across lab transitions, while retaining the HUD mask and bounds.
 float chromaLimit=.025;
 if(graded_sdr==1){limit=.11;chromaLimit=.095;}
 #endif
 // Reuse the raw cross for a small luma correction. Suppress isolated errors
 // and tiny codec steps even when restoration is neural. A ramp yields zero,
 // and scene exposure, color and HUD protection remain independent.
 float error=c-.25*(w+e+n+s);
 // Permit slightly larger residuals only if all four neighbors agree.
 // A stroke running through the center has a much broader neighborhood.
 float evidence=max(upper-lower,.62*range);
 // Resampling spreads a single bad texel over several neighbors, so a
 // native-size cutoff misses it entirely. Keep the same cross, fade the
 // correction out before strong edges and preserve the native 1:1 curve.
 bool enlarged=graded_sdr==1 && any(greaterThan(output_size,frame_size));
 vec2 cleanup=enlarged ? vec2(.44,38./255.) : vec2(.32,21./255.);
 float clean=error*(cleanup.x*(1.-smoothstep(6./255.,cleanup.y,evidence)));
 // Reuse source gradients to soften faint one-sided codec boundaries.
 // A thin line has matching opposite taps, so it receives no extra blur.
 vec2 slopes=abs(vec2(w-e,n-s));
 float across=max(slopes.x,slopes.y);
 float ridge=smoothstep(.012,.040,upper-lower-across);
 clean*=1.-ridge;
 float mismatch=abs(slopes.x+slopes.y-4.*abs(error))+(upper-lower-across);
 float seam=clamp((22./255.-range)*31.875,0.,1.)*clamp((6./255.-mismatch)*63.75,0.,1.);
 clean=mix(clean,.42*error,seam);
 // Keep the small, smooth variations that carry subpixel texture when enlarged.
 if(enlarged)clean*=smoothstep(2./255.,5./255.,abs(error));
 #ifdef LAB_TEMPORAL
 float temporal=reconstruct(raw,c,lo,hi,error,ridge);
 if(scaler_only){
  gl_FragColor=vec4(clamp(enhanced+vec3(temporal*(1.-mask)),0.,1.),1.);
  return;
 }
 clean-=temporal;
 #endif
 #ifdef LAB_RESTORE
 gl_FragColor=vec4(clamp(raw+clamp(dl-clean,-limit,limit)*(1.-mask),0.,1.),1.);
 #else
 // Clip the length of the color correction in its original direction.
 // Independent channel clipping skews the hue on saturated surfaces.
 float peak=max(abs(chroma.r),max(abs(chroma.g),abs(chroma.b)));
 delta=vec3(clamp(dl-clean,-limit,limit))+chroma*min(1.,chromaLimit/max(.0001,peak));
 gl_FragColor=vec4(clamp(base+delta*(1.-mask),0.,1.),1.);
 #endif
}
