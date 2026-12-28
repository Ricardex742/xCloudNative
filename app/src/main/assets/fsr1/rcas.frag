// Copyright (c) 2021 Advanced Micro Devices, Inc. All rights reserved.
// MIT license: LICENSE.txt. FSR 1.0.2 RCAS with FSR_RCAS_DENOISE, GLES 2 highp port.
#ifdef FSR_SOURCE_OES
#extension GL_OES_EGL_image_external : require
#endif
precision highp float;
#ifdef FSR_SOURCE_OES
uniform samplerExternalOES source_tex;
#else
uniform sampler2D source_tex;
#endif
#ifdef FSR_DIRECT_INPUT
uniform vec2 source_origin;
uniform vec2 source_step_x;
uniform vec2 source_step_y;
#endif
uniform float lab_residual;
#ifdef TV_RCAS_PEAK
const vec2 input_size=vec2(1920.,1080.);
// Both sharpeners and profile contrast are at 100%. Cleanup and the
// inline laboratory remain independent of the fixed 1/(1+1) * (1-.48) mix.
const float manual_weight=.26,simple_sharpness=1.;
#ifdef TV_RCAS_GRID
varying highp vec2 center_uv;
varying highp vec4 cross_uv;
varying highp float auto_chroma;
#endif
const float adaptive_amount=1.,profile_amount=1.,rcas_strength=1.;
const vec2 viewport_origin=vec2(0.);
#else
uniform vec2 input_size;
uniform vec2 viewport_origin;
uniform float rcas_strength;
uniform float saturation;
#ifdef TV_NATIVE
const int sharpening_mode=1;
uniform float manual_weight;
#else
uniform int sharpening_mode;
#endif
uniform float adaptive_amount;
uniform float profile_amount;
uniform float simple_sharpness;
uniform bool finish_dither;
uniform float brightness;
uniform float contrast_adjust;
#endif
vec3 sampleInput(vec2 p) {
#ifdef TV_RCAS_PEAK
    // Axis-aligned decoder matrices still include cropping, scaling and flips.
    vec2 uv=source_origin+p*vec2(source_step_x.x,source_step_y.y);
#elif defined(FSR_DIRECT_INPUT)
    vec2 uv=source_origin+p.x*source_step_x+p.y*source_step_y;
#else
    vec2 uv=(p+0.5)/input_size;
#endif
#ifdef TV_NATIVE
    // Direct 1:1 SDR input already has normalized samples. Keep coordinate bounds
    // in loadPixel, and protect the center and final output once per fragment.
    return texture2D(source_tex,uv).rgb;
#else
    return clamp(texture2D(source_tex,uv).rgb,0.0,1.0);
#endif
}
vec3 loadPixel(vec2 p) {
    return sampleInput(clamp(p,vec2(0.0),input_size-1.0));
}
#ifdef TV_NATIVE
vec3 tvSample(vec2 p,vec2 offset){
 #ifdef TV_RCAS
 // The 1:1 viewport places p inside the source grid. A cross tap can
 // only cross a boundary on the displaced axis. Clamp before the UV transform.
 vec2 pos=p+offset;
 return sampleInput(vec2(offset.x==0.?p.x:clamp(pos.x,0.,input_size.x-1.),
                         offset.y==0.?p.y:clamp(pos.y,0.,input_size.y-1.)));
 #else
 return loadPixel(p+offset);
 #endif
}
/* TV_CROSS */
#endif
float luma(vec3 c) { return c.b*0.5+(c.r*0.5+c.g); }
// Luma-only finishing with coring and a local overshoot bound. Original project code (MIT).
/* LAB_DETAIL */
float Y(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
vec3 adaptiveSharpen(vec3 e,vec3 w,vec3 r,vec3 n,vec3 s,int mode,float amount){
 #ifndef TV_NATIVE
 if(amount<=0.)return e;
 #endif
 if(mode==0)return clamp(e+labDetail(e,w,r,n,s,amount),0.,1.);
 float y=Y(e),yn=Y(n),ys=Y(s),yw=Y(w),yr=Y(r);
 float lowTap=min(min(yn,ys),min(yw,yr)),highTap=max(max(yn,ys),max(yw,yr));
 float lo=min(y,lowTap),hi=max(y,highTap);
 float range=hi-lo,delta;
 if(mode==2){float d=y-(yn+ys+yw+yr)*.25;delta=sign(d)*max(abs(d)-4./255.,0.)*amount*2.;}
 else{
  float noise=1.-.5*clamp(abs((yn+ys+yw+yr)*.25-y)/max(range,1.e-6),0.,1.);
  // RCAS on luma. Reuse the four edge samples and the strength computed by Fsr1Plan.
  // One scalar lobe avoids three-channel division and a per-pixel exponential on TV.
  float mn=min(min(yn,ys),min(yw,yr)),mx=max(max(yn,ys),max(yw,yr));
  float limit=min(lo/max(4.*mx,1.e-6),(1.-hi)/max(4.-4.*mn,1.e-6));
  float lobe=-min(.1875,limit)*rcas_strength*noise;
  delta=(lobe*(yn+ys+yw+yr)+y)/(4.*lobe+1.)-y;
 }
 delta*=(1.+lab_residual)*smoothstep(4./255.,9./255.,highTap-lowTap);
 // Restore soft transitions inside the local envelope. Strong edges and
 // shallow codec steps get a narrower outward margin, even at max strength.
 float margin=min(range*.135,(2.+3.5*amount)*(1.-.75*clamp(15.*range-.72,0.,1.))/255.);
 if(mode==1){
  // SGSR-style edge voting on RCAS's existing taps keeps the finish luma-only and single-pass.
  float vote=abs(y-yn)+abs(y-ys)+abs(y-yw)+abs(y-yr);
  delta*=smoothstep(8./255.,24./255.,vote);
  margin=min(margin,range*.125);
 }
 // Do not sharpen weak compression steps, even when automatic extras
 // have paused. Symmetric detail and linear gradients retain their shape.
 float residual=y-.25*(yn+ys+yw+yr);
 delta=mix(delta,-.52*amount*residual,labSeam(highTap-lowTap,abs(yn-ys),abs(yw-yr),residual));
 delta=clamp(y+delta,lo-margin,hi+margin)-y;
 // Equal channel changes keep chroma intact, including at saturated colors.
 delta=clamp(delta,-min(min(e.r,e.g),e.b),1.-max(max(e.r,e.g),e.b));
 return e+vec3(delta);
}

#ifdef TV_RCAS
// Reuse the same luma taps for RCAS, simple sharpening and automatic cleanup.
vec3 tvFinish(vec3 center,vec3 west,vec3 east,vec3 north,vec3 south,
              float manual,float automatic) {
  // Zero residual on uniform pixels already gives zero shift and chroma.
  vec4 taps=vec4(labY(west),labY(east),labY(north),labY(south));
  float lowTap=min(min(taps.x,taps.y),min(taps.z,taps.w));
  float highTap=max(max(taps.x,taps.y),max(taps.z,taps.w));
  float y=labY(center),span=highTap-lowTap;
  float range=max(highTap,y)-min(lowTap,y);
  float dy=y-dot(taps,vec4(.25));
  // A horizontal step contributes one tap, a diagonal can contribute two.
  // A ridge has a residual larger than those slopes can account for.
  vec2 across=abs(taps.xz-taps.yw);
  float slope=max(across.x,across.y);
  float ridge=max(0.,3.28*abs(dy)-max(slope,3.*min(across.x,across.y)-slope));
  vec2 gates=clamp(vec2(2.75,1.375)-31.875*vec2(span,span-slope+ridge),0.,1.);
  float seam=gates.x*gates.y;
  float shift;
  float clean=clamp(1.72-13.*range-16.*(span-slope),0.,1.);
#ifdef TV_RCAS_PEAK
  #ifdef TV_RCAS_NO_CLEANUP
  // Without the extra cleanup, also skip empty RCAS support. At
  // span <= .0197 the only remaining gain is -.559. For |dy| <= .065
  // the gain floor is <= -.56 and the inward shift stays in range.
  shift=mix(-.559*dy,-.52*dy,seam);
  if (seam<1. && (span>.0197 || abs(dy)>.065))
  #else
  // At a full seam the lobe is overwritten. span <= .055, span-slope
  // and ridge <= .01177, so |dy| <= (2*.055+.01177)/3.28 and range
  // is below .093. Thus clean > .32 while AA < .112 on both axes.
  shift=-.52*dy-dy*automatic*clean;
  // Both gates are clamped to [0,1]. Only the full path needs
  // their product, so the branch need not wait for the multiply.
  if (min(gates.x,gates.y)<1.)
  #endif
#endif
  {
    float hard=clamp(29.*range-2.72,0.,1.);
    float supported=clamp(35.*span-.69,0.,1.);
    // Same luma RCAS negative lobe as the full adaptive path, algebraically
    // expressed as a gain on the center residual already evaluated above.
    // Both y and the tap mean lie inside the same range.
    float noise=1.-.5*abs(dy)/max(range,.0001);
    float room=min(min(y,lowTap)/max(highTap,.0001),
                       (1.-max(y,highTap))/max(1.-lowTap,.0001));
    float k=min(.75,room)*rcas_strength*noise;
    // Interpolate the two gains before limiting the common luma residual.
    // Protect strong isolated strokes from the negative gain on quiet areas.
    float extra=(1.+lab_residual+.24*profile_amount)*k/(1.-k)*supported;
    // In the unsupported band the manual term damps codec specks. Bound
    // its negative gain for partial RCAS settings and large manual weights.
    float gain=mix(extra,manual*(4.8*supported-2.15),manual_weight);
    // Limit shifts inside high-contrast ramps too. Clipping only the
    // extrema still distorts intermediate coverage on a moving edge.
    gain*=clamp(2.35-3.45*range,0.,1.);
    float margin=min(.08/255.+.68*ridge,(1.75+8.25*adaptive_amount)*(1.-hard)/255.);
    // With the fixed .26 mix, gain cannot fall below -.559.
    #ifdef TV_RCAS_PEAK
    float floorGain=min(10.*abs(dy)-1.21,0.);
    #else
    float floorGain=clamp(10.*abs(dy)-1.21,-.62,0.);
    #endif
    shift=clamp(dy*max(gain,floorGain),min(y,lowTap)-y-margin,max(y,highTap)-y+margin);
    shift=mix(shift,-.52*max(manual,adaptive_amount)*dy,seam);
    float aa=clamp(4.45*min(across.x,across.y)-.1335,0.,.4)*(1.-hard);
    shift-=dy*automatic*max(clean,aa);
  }
  vec3 fringe=(center-.25*(west+east+north+south))-dy;
  // Limit the chroma correction to avoid recoloring thin saturated lines.
  #if defined(TV_RCAS_GRID) && !defined(TV_RCAS_NO_CLEANUP)
  // The cleanup setting is constant across the grid. Only the local
  // mask and the signed fringe need to be evaluated at every pixel.
  float chromaWeight=auto_chroma;
  #else
  float chromaWeight=min(.8,automatic*2.30);
  #endif
  vec3 chroma=(chromaWeight*clean)*clamp(fringe,-.018,.018);
  shift=clamp(shift,-min(min(center.r,center.g),center.b),1.-max(max(center.r,center.g),center.b));
  return clamp(center+shift-chroma,0.,1.);
}
#endif
void main() {
    vec2 p=floor(gl_FragCoord.xy-viewport_origin);
#ifdef FSR_WINDOW_FLIP_Y
    // Map the local output pixel to the matching row of the EASU target.
    // The center and the entire sharpening cross use the same orientation.
    p.y = input_size.y - 1.0 - p.y;
#endif
#ifdef TV_NATIVE
    // Active luma RCAS, 1:1 full viewport. Only neighbors can cross the image boundary.
    // Direct decoder and RGBA8 TV sources are already normalized.
    #ifdef TV_RCAS
    #ifdef TV_RCAS_GRID
    vec3 e=texture2D(source_tex,center_uv).rgb;
    vec3 d=texture2D(source_tex,vec2(cross_uv.x,center_uv.y)).rgb;
    vec3 f=texture2D(source_tex,vec2(cross_uv.z,center_uv.y)).rgb;
    vec3 b=texture2D(source_tex,vec2(center_uv.x,cross_uv.y)).rgb;
    vec3 h=texture2D(source_tex,vec2(center_uv.x,cross_uv.w)).rgb;
    #else
    vec3 e=sampleInput(p),b,d,f,h;
    tvCross(p,e,d,f,b,h);
    #endif
    #else
    vec3 e=clamp(sampleInput(p),0.,1.),b,d,f,h;
    tvCross(p,e,d,f,b,h);
    #endif
    #ifdef TV_RCAS
    #ifdef TV_RCAS_NO_CLEANUP
    vec3 color=tvFinish(e,d,f,h,b,simple_sharpness,0.);
    #else
    vec3 color=tvFinish(e,d,f,h,b,simple_sharpness,auto_filter);
    #endif
    #else
    vec3 lumaColor=adaptiveSharpen(e,d,f,h,b,sharpening_mode,adaptive_amount);
    vec3 simple=adaptiveSharpen(e,d,f,h,b,0,simple_sharpness);
    vec3 color=autoFinish(mix(lumaColor,simple,manual_weight),e,d,f,h,b);
    #endif
#else
    vec3 e=loadPixel(p);
    vec3 color=e;
    if(rcas_strength>0.0 || simple_sharpness>0.0) {
        vec3 b=loadPixel(p+vec2(0.0,-1.0));
        vec3 d=loadPixel(p+vec2(-1.0,0.0));
        vec3 f=loadPixel(p+vec2(1.0,0.0));
        vec3 h=loadPixel(p+vec2(0.0,1.0));
        if(sharpening_mode>0) {
            color=adaptiveSharpen(e,d,f,h,b,sharpening_mode,adaptive_amount);
        } else if(rcas_strength>0.0) {
        float bl=luma(b),dl=luma(d),el=luma(e),fl=luma(f),hl=luma(h);
        float range=max(max(max(bl,dl),max(el,fl)),hl)-min(min(min(bl,dl),min(el,fl)),hl);
        float noise=clamp(abs(0.25*(bl+dl+fl+hl)-el)/max(range,1.0e-6),0.0,1.0);
        noise=1.0-0.5*noise;
        vec3 mn=min(min(b,d),min(f,h));
        vec3 mx=max(max(b,d),max(f,h));
        vec3 hitMin=min(mn,e)/max(4.0*mx,vec3(1.0e-6));
        vec3 denom=4.0*mn-4.0;
        denom=mix(vec3(-1.0),vec3(1.0),step(vec3(0.0),denom))*max(abs(denom),vec3(1.0e-6));
        vec3 hitMax=(1.0-max(mx,e))/denom;
        vec3 lobes=max(-hitMin,hitMax);
        float lobe=max(-0.1875,min(max(max(lobes.r,lobes.g),lobes.b),0.0))*rcas_strength*noise;
        color=(lobe*(b+d+f+h)+e)/(4.0*lobe+1.0);
        // The stock mode also supports the optional cleanup. Its luma
        // weights sum to two, so convert back to the normalized range.
        if(auto_filter>0.) {
            float span=.5*(max(max(bl,dl),max(fl,hl))-min(min(bl,dl),min(fl,hl)));
            float residual=.5*(el-.25*(bl+dl+fl+hl));
            float seam=labSeam(span,.5*abs(bl-hl),.5*abs(dl-fl),residual);
            color=mix(color,e,seam*min(1.,auto_filter*5.));
        }
        }
        if(simple_sharpness>0.0) {
            vec3 simple=adaptiveSharpen(e,d,f,h,b,0,simple_sharpness);
            float manual=simple_sharpness/(adaptive_amount+simple_sharpness);
            color=mix(color,simple,manual*(1.-.48*profile_amount));
        }
        color=autoFinish(color,e,d,f,h,b);
    }
#endif
    // App preset only. Separate broad surfaces even at a 1:1 pixel ratio. Keep
    // neutral hues, endpoints and HUD strokes. The AMD reference path stays neutral.
    // At zero profile strength the correction is identically zero.
    #ifndef TV_RCAS
    if(profile_amount>0.)
    #endif
    {
        float y=Y(color);
        float delta=profile_amount*y*(1.-y)*(1.10*y-.512);
        // Use only a fraction of the smaller channel margin on color. The luma
        // curve uses less than half of the room in the direction of travel.
        vec2 room=vec2(min(min(color.r,color.g),color.b),1.-max(max(color.r,color.g),color.b));
        delta*=clamp(6.*(delta>0.?room.y:room.x),0.,1.);
        float gain=profile_amount*min(.25,.54*min(room.x,room.y));
        color+=delta+(color-y)*gain;
    }
    #ifndef TV_RCAS_PEAK
    if(saturation!=1.0) {
        float luminance=dot(color,vec3(0.299,0.587,0.114));
        color=mix(vec3(luminance),color,saturation);
    }
    if(brightness!=0.0 || contrast_adjust!=0.0) color=(color-0.5)*(1.0+contrast_adjust)+0.5+brightness;
    if(finish_dither)color+=(fract(52.9829189*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715))))-.5)/255.;
    #endif
    gl_FragColor=vec4(clamp(color,0.0,1.0),1.0);
}
