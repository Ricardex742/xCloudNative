// Adaptive finishing with coring and a local overshoot bound. Original project code (MIT).
/* LAB_DETAIL */
float Y(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
vec3 adaptiveSharpen(vec3 e,vec3 w,vec3 r,vec3 n,vec3 s,int mode,float amount){
 #ifndef TV_FIXED_FINISH
 if(amount<=0.)return e;
 #endif
 #if SDR_TONE
 // The preset uses simple sharpening. Keep H.264's coarser 4:2:0 color
 // plane out of the luma boost and avoid sharpening weak color residuals.
 // Disabled profiles are compiled without SDR_TONE.
 #ifdef TV_FIXED_FINISH
 // TreatmentOptions disables a zero-strength grade before shader selection.
 // The fixed simple path can discard the other sharpener even at 1–99%.
 if(cinema>0.){
 #else
 if(mode==0 && cinema>0. && tone_amount>0.){
 #endif
  float y=Y(e),yn=Y(n),ys=Y(s),yw=Y(w),yr=Y(r);
  float lo=min(min(yn,ys),min(yw,yr)),hi=max(max(yn,ys),max(yw,yr));
  float span=hi-lo;
  vec3 residual=e-.25*(n+s+w+r);
  float fine=Y(residual);
  vec3 fringe=residual-fine;
  float quiet=clamp((.064-peak(fringe))*20.,0.,1.);
  float gain=mix(-.43,1.35,clamp((span-5./255.)*23.,0.,1.));
  gain=mix(gain,-.52,labSeam(span,abs(yn-ys),abs(yw-yr),fine));
  // A bright isolated point can be a highlight. Do not dim it.
  gain=max(gain,clamp(12.*abs(fine)-1.25,-.52,0.));
  // Preserve supported detail within the local range. Limit outward
  // halos to three codes without clipping real bright lines or text.
  float limit=clamp(.081-.16*max(span,2.*abs(fine)),.042,.064);
  float delta=clamp(gain*fine,-limit,limit);
  delta=clamp(delta,min(lo-y,0.)-3./255.,max(hi-y,0.)+3./255.);
  return clamp(e+amount*(delta-.67*quiet*fringe),0.,1.);
 }
 #endif
 if(mode==0)return clamp(e+labDetail(e,w,r,n,s,amount),0.,1.);
 float y=Y(e),yn=Y(n),ys=Y(s),yw=Y(w),yr=Y(r);
 float lowTap=min(min(yn,ys),min(yw,yr)),highTap=max(max(yn,ys),max(yw,yr));
 float lo=min(y,lowTap),hi=max(y,highTap);
 float range=hi-lo,delta;
 float residual=y-.25*(yn+ys+yw+yr);
 if(mode==2){float d=residual;delta=sign(d)*max(abs(d)-4./255.,0.)*amount*2.;}
 #ifdef TV_LIGHT_PEAK
 // At full strength the next ramp is identically zero below 4/255.
 // Keep its seam correction and the channel limits even on this path.
 else if(highTap-lowTap<=.0155)delta=0.;
 #endif
 else{
  #ifdef TV_LIGHT_PEAK
  // Half-float ALUs may flush subnormal denominators to zero.
  const float epsilon=.0001;
  #else
  const float epsilon=1.e-6;
  #endif
  float noise=1.-.5*clamp(abs(residual)/max(range,epsilon),0.,1.);
  vec3 mn=min(min(n,s),min(w,r)),mx=max(max(n,s),max(w,r));
  vec3 hitMin=min(mn,e)/max(4.*mx,vec3(epsilon));
  vec3 hitMax=(1.-max(mx,e))/min(4.*mn-4.,vec3(-epsilon));
  vec3 hit=max(-hitMin,hitMax);
  #ifdef LIGHT_RCAS
  float scale=light_params.x;
  #else
  float scale=pow(2.,-2.*(1.-amount));
  #endif
  float lobe=max(-.1875,min(max(max(hit.r,hit.g),hit.b),0.))*scale*noise;
  // Linearity of Rec.709 lets the light profile apply the lobe directly
  // to the signed luma residual. Preserve the per-channel RCAS limits above.
  #ifdef LIGHT_RCAS
  delta=(-4.*lobe)*residual/(4.*lobe+1.);
  #else
  delta=Y((lobe*(n+s+w+r)+e)/(4.*lobe+1.))-y;
  #endif
 }
 delta*=smoothstep(4./255.,9./255.,highTap-lowTap);
 // Restore soft transitions inside the local envelope. Strong edges and
 // shallow codec steps get a narrower outward margin, even at max strength.
 float margin=min(range*.135,(2.+3.5*amount)*(1.-.75*clamp(15.*range-.72,0.,1.))/255.);
 // Do not sharpen weak compression steps, even when automatic extras
 // have paused. Symmetric detail and linear gradients retain their shape.
 delta=mix(delta,-.52*amount*residual,labSeam(highTap-lowTap,abs(yn-ys),abs(yw-yr),residual));
 delta=clamp(y+delta,lo-margin,hi+margin)-y;
 // Equal channel changes keep chroma intact, including at saturated colors.
 delta=clamp(delta,-min(min(e.r,e.g),e.b),1.-max(max(e.r,e.g),e.b));
 return e+vec3(delta);
}
