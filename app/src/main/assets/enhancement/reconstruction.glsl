// xCloudNative spatial reconstruction, MIT. Not an implementation of DLSS or temporal FSR.
// One input pass: conservative luma restoration, directional detail and optional cubic sampling.
// RECON_LEVEL is specialized before shader compilation: 1=5 taps, 2=9, 3=13 (+13 for enlargement).
#ifdef LAB_RESTORE
uniform float reconstruction_strength;
#else
uniform vec2 step_x,step_y,source_size,output_size,viewport_origin;
uniform vec2 bounds_min,bounds_max;
uniform float reconstruction_strength,saturation,brightness,contrast_adjust;
uniform bool finish_dither;
#endif
float luminance(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
#ifndef LAB_RESTORE
vec3 readAt(vec2 p){return sample(clamp(p,bounds_min,bounds_max)).rgb;}
vec3 offsetAt(vec2 d){return readAt(tc+d.x*step_x+d.y*step_y);}
// Catmull-Rom expressed as 9 bilinear fetches. Middle positive weights can share a fetch.
// The decoded texture transform is retained; offsets are in the logical source pixel axes.
#if RECON_LEVEL == 3
vec3 cubicSample(){
 vec2 grid=(gl_FragCoord.xy-viewport_origin)/output_size*source_size-.5;
 vec2 f=fract(grid),f2=f*f,f3=f2*f;
 vec2 w0=-.5*f+f2-.5*f3,w1=1.-2.5*f2+1.5*f3;
 vec2 w2=.5*f+2.*f2-1.5*f3,w3=-.5*f2+.5*f3;
 vec2 middle=w1+w2,mid=w2/middle;
 vec2 base=tc-f.x*step_x-f.y*step_y;
 vec3 color=vec3(0.);
 for(int row=0;row<3;row++){
  float dy=row==0?-1.:row==1?mid.y:2.;
  float wy=row==0?w0.y:row==1?middle.y:w3.y;
  for(int col=0;col<3;col++){
   float dx=col==0?-1.:col==1?mid.x:2.;
   float wx=col==0?w0.x:col==1?middle.x:w3.x;
   color+=readAt(base+dx*step_x+dy*step_y)*wx*wy;
  }
 }
 // Cubic lobes must not introduce extrema or colored fringes around subtitles/HUD.
 vec3 a=readAt(base),b=readAt(base+step_x),c=readAt(base+step_y),d=readAt(base+step_x+step_y);
 return clamp(color,min(min(a,b),min(c,d)),max(max(a,b),max(c,d)));
}
#endif
#endif
// Shared by standalone reconstruction and the Lab composite on the same grid.
// In the latter, the HUD guard already has all five RGB samples.
#ifdef LAB_RESTORE
float restoreCross(vec3 original,vec3 west,vec3 east,vec3 north,vec3 south){
#else
vec3 restoreCross(vec3 original,vec3 west,vec3 east,vec3 north,vec3 south){
#endif
  vec3 result=original;
  float y=luminance(original),w=luminance(west),e=luminance(east),n=luminance(north),s=luminance(south);
  float lower=min(min(w,e),min(n,s)),upper=max(max(w,e),max(n,s));
  float lo=min(y,lower),hi=max(y,upper);
  float dx=abs(e-w),dy=abs(n-s),range=hi-lo,gradient=dx+dy;
  float activity=abs(e-y)+abs(w-y)+abs(n-y)+abs(s-y);
  float coherence=clamp(gradient/max(activity,1.e-6),0.,1.);
  float strongest=max(max(abs(e-y),abs(w-y)),max(abs(n-y),abs(s-y)));
  float nearer=dx>dy?min(abs(e-y),abs(w-y)):min(abs(n-y),abs(s-y));
  // A clean step needs no deblurring. Also reject small encoder ripples beside that step.
  float sharpBoundary=clamp(10.*strongest-.875,0.,1.)*clamp(1.37-20.*nearer,0.,1.);
  sharpBoundary=max(sharpBoundary,clamp(16.*strongest-3.5,0.,1.));
  float crossMean=(w+e+n+s)*.25;
  float residual=y-crossMean;
  float fine=residual,wide=0.;
  // Small uncorrelated differences are likely quantization noise. Large texture is preserved.
  float clean=clamp(1.85-28.*range,0.,1.)*(1.-coherence)*.40;
  // Exclude the center when looking for support. Reduce an isolated
  // compression speck without attenuating a line of identical contrast.
  float isolated=clamp(1.56-50.*(upper-lower),0.,1.)*clamp(2.24-20.*range,0.,1.);
  // Only soften shallow, one-sided steps. Exclude opposed taps of
  // strokes and keep the signed residual at zero on a continuous slope.
  float seam=clamp((22./255.-range)*31.875,0.,1.)*clamp(1.-(activity-strongest)*51.,0.,1.);
  clean=max(clean,max(.48*isolated,.56*seam));
  #if RECON_LEVEL >= 2
   float nw=luminance(offsetAt(vec2(-1,1))),ne=luminance(offsetAt(vec2(1,1)));
   float sw=luminance(offsetAt(vec2(-1,-1))),se=luminance(offsetAt(vec2(1,-1)));
   // Gaussian detail and normal-direction detail share the same samples.
   float gaussian=(4.*y+2.*(w+e+n+s)+nw+ne+sw+se)/16.;
   float normal=mix((n+s)*.5,(w+e)*.5,dx/max(gradient,1.e-6));
   fine=mix(y-gaussian,y-normal,.35*coherence);
  #endif
  #if RECON_LEVEL == 3
   float w2=luminance(offsetAt(vec2(-2,0))),e2=luminance(offsetAt(vec2(2,0)));
   float n2=luminance(offsetAt(vec2(0,2))),s2=luminance(offsetAt(vec2(0,-2)));
   wide=(y-(w2+e2+n2+s2)*.25)-fine;
   // Avoid sharpening a continuous ramp or encoder ringing in a flat region.
   wide=sign(wide)*max(abs(wide)-2./255.,0.)*.20*coherence;
   if(output_size.x>source_size.x*1.01 || output_size.y>source_size.y*1.01){
    result=mix(original,cubicSample(),reconstruction_strength);
   }
  #endif
  // Do not classify coherent codec block steps as genuine fine detail.
  float support=clamp((range-.135)*9.,0.,1.)*coherence;
  float floorNoise=mix(2.75,1.,support)/255.;
  fine=sign(fine)*max(abs(fine)-floorNoise,0.);
  // Recover contrast only when the two cross axes agree on a transition.
  // Do not amplify shallow compression steps or strong HUD boundaries.
  float gain=clamp(18.*range-1.10,0.,1.)*(2.65+7.25*support)*max(2.5*coherence-1.5,0.);
  float curvature=(e+w)-(n+s);
  float across=abs(curvature);
  gain*=clamp(1.5-9.*across,0.,1.);
  // At a steep edge, measure curvature along its tangent. A large
  // disagreement there is unreliable coverage, not missing sharpness.
  // Blend the axes continuously as the edge rotates through 45 degrees.
  float along=residual+.25*curvature*clamp(10.*(dx-dy),-1.,1.);
  float slope=clamp(10.*gradient-3.25,0.,1.);
  float steep=slope*clamp(63.75*abs(along)-1.16,0.,1.);
  // A large range with little net slope is often a codec ripple.
  // Keep the response to low-contrast texture and to a consistent ramp.
  gain*=clamp(1.65-5.*range+2.5*slope,0.,1.)*clamp(1.35-14.*abs(along),0.,1.);
  float detail=(fine*gain+wide)*(1.-isolated)*(1.-sharpBoundary);
  float minor=min(dx,dy),inset=min(y-lo,hi-y);
  float direction=clamp(5.*gradient-14.*minor-1.,0.,1.)*clamp(3.-3.*gradient,0.,1.);
  float repair=clamp(-1.1*along,-.078,.078)*clamp(17.*inset-.35,0.,1.)*direction;
  // Attenuate conflicting curvature only inside a directional transition.
  // On a true diagonal the two axes carry the same edge.
  float bias=clamp(7.*across-.48,0.,1.)*clamp(1.50-3.*strongest,0.,1.);
  float damp=clamp(residual*.80,-.03,.03)*bias*clamp(2.-8.*minor,0.,1.);
  damp*=clamp(2.34-3.*coherence+support,0.,1.);
  // Reject weak oscillations between opposing taps. The inset keeps
  // extrema, flat steps and one-pixel strokes out of both corrections.
  damp+=.42*residual*clamp(1.75-8.*range-2.0*coherence,0.,1.);
  damp*=clamp(51.*inset,0.,1.);
  float target=y+(mix(detail,repair,steep)-damp-clean*residual)*reconstruction_strength;
  target=clamp(target,lo,hi); // No new local extrema, including at 1-pixel text.
  #if RECON_LEVEL < 3
  // Without cubic resampling, the bounded target already refers to the original pixel.
  float delta=clamp(target-y,-.08,.08);
  #else
  // Cubic reconstruction and detail share one bound; do not stack their overshoot.
  float reconstructedY=luminance(result);
  float combined=clamp(reconstructedY+(target-y),lo,hi);
  float delta=clamp(combined-reconstructedY,-.08,.08);
  #endif
  delta=clamp(delta,-min(min(result.r,result.g),result.b),1.-max(max(result.r,result.g),result.b));
  #ifdef LAB_RESTORE
  return delta;
  #else
  result+=vec3(delta); // Luma change keeps chroma differences unchanged.
  return result;
  #endif
}
#ifndef LAB_RESTORE
void main(){
 vec3 result=readAt(tc);
 if(reconstruction_strength>0.){
  result=restoreCross(result,offsetAt(vec2(-1,0)),offsetAt(vec2(1,0)),
                      offsetAt(vec2(0,1)),offsetAt(vec2(0,-1)));
 }
 float y=dot(result,vec3(.299,.587,.114));result=mix(vec3(y),result,saturation);
 result=(result-.5)*(1.+contrast_adjust)+.5+brightness;
 if(finish_dither)result+=(fract(52.9829189*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715))))-.5)/255.;
 gl_FragColor=vec4(clamp(result,0.,1.),1.);
}
#endif
