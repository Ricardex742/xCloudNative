// GLES 2 adaptation of MatheusDourado/xbox-xcloud-image-enhancer spatial.glsl (MIT).
#define SPATIAL_DETAIL 0
#ifndef SDR_TONE
#define SDR_TONE 0
#endif
#ifndef SDR_DETAIL
#define SDR_DETAIL 0
#endif
#ifndef SPATIAL_PRECISION
#define SPATIAL_PRECISION highp
#endif
#ifndef SPATIAL_CLEANUP
#define SPATIAL_CLEANUP 1
#endif
#ifndef SPATIAL_DEBAND
#define SPATIAL_DEBAND 1
#endif
#ifndef SPATIAL_CHROMA
#define SPATIAL_CHROMA 1
#endif
#ifndef SPATIAL_DETAIL
#define SPATIAL_DETAIL 1
#endif
#ifndef SPATIAL_ANTIALIAS
#define SPATIAL_ANTIALIAS 1
#endif
// Color math may run in mediump (half floats on Adreno/Mali); pixel coordinates stay highp.
precision SPATIAL_PRECISION float;
precision highp sampler2D;
uniform highp vec2 step_x,step_y;
uniform bool finish_image,finish_dither;
#ifdef TV_SIMPLE
const int sharpen_mode=0;
const float simple_sharpness=0.;
#elif defined(LIGHT_RCAS)
const int sharpen_mode=1;
uniform float simple_sharpness;
uniform vec2 light_params;
#else
uniform int sharpen_mode;
uniform float simple_sharpness;
#endif
#ifdef LIGHT_RCAS
#define SIMPLE_WEIGHT light_params.y
#else
#define SIMPLE_WEIGHT (simple_sharpness/(sharpness+simple_sharpness))
#endif
#ifdef TV_PEAK_PROFILE
const float sharpness=1.,tone_amount=1.;
#else
uniform float sharpness,saturation,brightness,contrast_adjust;
#endif
uniform float cleanup, deband, chroma, detail, antialias;
#ifdef SPATIAL_FIXED
const float debandTaps=SPATIAL_TAPS;
const bool quantize=SPATIAL_QUANTIZE,selective=SPATIAL_SELECTIVE;
#else
uniform float debandTaps;
uniform bool quantize,selective;
#endif

float peak(vec3 c){return max(max(abs(c.r),abs(c.g)),abs(c.b));}
float lum(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
vec2 trunc2(vec2 v){return sign(v)*floor(abs(v));}
vec3 at(highp vec2 p){return sample(clamp(tc+p.x*step_x+p.y*step_y,vec2(0.),vec2(1.))).rgb;}
#if SDR_TONE
// Original SDR grade, in display-referred Rec.709 luma. No PQ, HDR metadata or Dolby decoder.
// cinema is uniform for the draw: 0 = HDR, 1 = bright room, 2 = dark room.
// All grades preserve black and white. Metering is optional on older GPUs.
#ifndef TV_PEAK_PROFILE
uniform float tone_amount;
#endif
#ifdef TV_CINEMA
const float cinema=TV_CINEMA;
#ifdef TV_SHARED_CINEMA
uniform float night;
#endif
#else
uniform float cinema;
#endif
#endif
/* ADAPTIVE_SHARPEN */
#if SDR_TONE
#ifdef TV_VERTEX_SCENE
varying highp vec3 scene_params;
#else
uniform sampler2D scene_key;
uniform bool use_scene;
#endif
vec3 gradeSdr(vec3 rgb,vec3 center,vec3 w,vec3 e,vec3 n,vec3 s){
 rgb=clamp(rgb,0.,1.);
 float y=lum(rgb);
 #ifdef TV_SINGLE_SAMPLE
 // The quad already contains neighboring luma. Keep high-contrast HUD strokes
 // without four more external texture reads or a separate edge texture.
 float hud=smoothstep(.18,.45,max(abs(dFdx(y)),abs(dFdy(y))));
 #else
 float mid=lum(center),l=lum(w),r=lum(e),u=lum(n),d=lum(s);
 float upper=max(max(l,r),max(u,d)),lower=min(min(l,r),min(u,d));
 float hi=max(mid,upper),lo=min(mid,lower);
 float span=hi-lo;
 // The lab's thin-feature mask keeps bright text, reticles and HUD outlines legible.
 float thin=max(abs(l+r-2.*mid),abs(u+d-2.*mid));
 float hud=smoothstep(.18,.45,span)*smoothstep(.12,.35,thin);
 #endif
 float envelope=y*(1.-y);
 #ifdef TV_VERTEX_SCENE
 vec3 scene=scene_params;
 #else
 vec3 scene=use_scene?texture2D(scene_key,vec2(.5)).rgb:vec3(.45,0.,0.);
 #endif
 float film=min(cinema,1.);
 #ifndef TV_SHARED_CINEMA
 float night=max(cinema-1.,0.);
 #endif
 float curve;
 if(cinema>0.){
  #ifdef TV_VERTEX_SCENE
  float dark=scene.r,bright=scene.g;
  #else
  float dark=1.-smoothstep(.10,.43,scene.r);
  float bright=smoothstep(.47,.83,scene.r);
  #endif
  // Lift near-black detail in daylight. In a dark room keep the midtones
  // deeper, while still adapting to dimly lit shots and bright skies.
  float toe=1.-smoothstep(0.,.46,y);
  float shoulder=smoothstep(.54,1.,y);
  // Open lower midtones for a lit room. Keep a toe in Dark so black detail
  // survives, and compress the upper highlights in both modes.
  curve=.34*(2.*y-1.)+mix(.265+.54*toe,-.122+.425*toe,night)-.39*shoulder;
  curve+=mix(.25,.24,night)*dark*(1.-smoothstep(.15,.62,y))-.28*bright*smoothstep(.33,.87,y);
 }else{
  // HDR10+-inspired SDR grade. Restore separation where the scene has
  // many dark or bright pixels, without shifting the entire exposure.
  // A brighter upper midrange than the FSR preset, with a soft toe and
  // shoulder. Coverage controls how far each end can expand in this scene.
  curve=.865*(2.*y-1.)+.24+.37*(1.-smoothstep(.045,.29,y))-.425*smoothstep(.69,1.,y);
  curve+=.60*scene.g*(1.-smoothstep(.08,.54,y))-.76*scene.b*smoothstep(.43,.81,y);
 }
 float change=envelope*curve;

 #if !defined(TV_SINGLE_SAMPLE) && !defined(TV_FULL_SHARPNESS)
 // Fine detail with noise coring. Avoid doubling a manually selected sharpening pass.
 float fine=mid-.25*(l+r+u+d);
 float detail=sign(fine)*max(abs(fine)-.008,0.)*mix(.48,.26,film)*(1.-sharpness);
 #if SDR_DETAIL
 // Four wider bilinear taps only on the full profile. Reject neighbors across large steps.
 vec4 surround=vec4(lum(at(vec2(-3.5,0.))),lum(at(vec2(3.5,0.))),
                    lum(at(vec2(0.,-3.5))),lum(at(vec2(0.,3.5))));
 vec4 delta=vec4(mid)-surround;
 vec4 weights=1.-smoothstep(vec4(.055),vec4(.24),abs(delta));
 detail+=dot(delta,weights)*mix(.085,.055,film);
 #endif
 // Do not put back a speck suppressed by manual sharpening. A real
 // stroke has supporting samples even when its center is excluded.
 float seam=labSeam(upper-lower,max(abs(l-r),abs(u-d)),fine);
 float textureWeight=smoothstep(.018,.055,upper-lower)*(1.-seam)*(1.-smoothstep(.18,.40,span));
 float limit=min(.024,span*.14);
 change+=clamp(detail,-limit,limit)*textureWeight*min(1.,envelope*8.);

 #endif
 // A shared chroma scale maintains hue. Leave already saturated primaries alone.
 float high=max(max(rgb.r,rgb.g),rgb.b),low=min(min(rgb.r,rgb.g),rgb.b);
 float spread=high-low;
 // Roll off shifts toward a channel boundary over the last eight
 // RGB codes, while allowing shadow lift to move away from black.
 float edge=min(1.,32.*min(low,1.-high));
 float headroom=1.-smoothstep(.92,1.,spread);
 // Keep saturated highlights colorful instead of lifting them toward white.
 if(cinema==0.) change*=1.-.72*smoothstep(.52,.90,spread);
 float margin=change>0.?1.-high:low;
 float target=clamp(y+change*headroom*min(1.,32.*margin),0.,1.);
 // Keep some margin even at the final 8-bit rounding step.
 vec2 room=vec2(low,1.-high);
 vec2 reserve=min(room,.25*room+.00125);
 target=clamp(target,reserve.x,1.-reserve.y);
 vec3 pivot=vec3(target);
 float chromaGain;
 if(cinema>0.){
  // A gentle warm bias on low-chroma midtones. The offset is nearly
  // luma-neutral in Rec.709 and fades toward black, white and vivid hues.
  // A warm neutral axis should not turn blue sky or cool gray metal beige.
  float cool=smoothstep(.012,.12,rgb.b-rgb.r);
  float warmth=edge*target*(1.-target)*(1.-smoothstep(.025,.31,spread))*(1.-.65*cool);
  pivot+=vec3(.081,-.011,-.122)*warmth;
  chromaGain=mix(.175,-.065,smoothstep(.17,.74,spread))-.035*scene.b;
 }else{
  // Boost moderately colorful surfaces, easing off near neutrals,
  // warm skin-like hues, luminous colors and scenes full of highlights.
  float body=smoothstep(.012,.105,spread)*(1.-smoothstep(.36,.86,spread));
  float warmHue=smoothstep(0.,.065,min(rgb.r-rgb.g,rgb.g-rgb.b));
  chromaGain=(.075+.51*body)*(1.-.805*warmHue)*
             (1.-.62*smoothstep(.64,.96,y))*(1.-.48*scene.b);
 }
 float boost=1.+chromaGain*headroom*min(1.,envelope*6.);
 // The blue and red pivots are the lower and upper bounds respectively.
 // Use the same scale for all channels to avoid hue shifts at the gamut limit.
 // The divisor must remain a normal number on half-float ALUs.
 float gain=min(boost,min((pivot.b-reserve.x)/max(y-low,.0001),
                         (1.-pivot.r-reserve.y)/max(high-y,.0001)));
 vec3 graded=pivot+(rgb-y)*max(0.,gain);
 return mix(rgb,graded,tone_amount*(1.-hud));
}
#endif
#ifdef TV_NATIVE
vec3 tvSample(vec2 p,vec2 offset){
 #ifdef TV_EXTERNAL_EDGE
 // External OES requires CLAMP_TO_EDGE. Preserve the decoder transform and
 // linear filtering, including for a fractional crop.
 return sample(tc+offset.x*step_x+offset.y*step_y).rgb;
 #else
 return at(offset);
 #endif
}
/* TV_CROSS */
#endif
#ifdef LAB_FINISH
void labFinish(vec3 enhanced);
#endif
void main(){
 #ifdef TV_GRADE_ONLY
 // Color before RCAS. Keep the HUD mask and the detail term of the original grade.
 vec3 c=at(vec2(0.));
 vec3 result=gradeSdr(c,c,at(vec2(-1.,0.)),at(vec2(1.,0.)),at(vec2(0.,1.)),at(vec2(0.,-1.)));
 #elif defined(TV_NATIVE)
 vec3 c=sample(tc).rgb,west,east,south,north;
 tvCross(vec2(0.),c,west,east,south,north);
 vec3 result=c;
 #ifdef TV_FLAT_SKIP
 // Strict RGB equality only. Sharpening and cleanup have zero residual here.
 if(any(notEqual(c,west)) || any(notEqual(c,east)) ||
    any(notEqual(c,north)) || any(notEqual(c,south))){
 #endif
 result=adaptiveSharpen(c,west,east,north,south,sharpen_mode,sharpness);
 if(simple_sharpness>0.){
  vec3 simple=adaptiveSharpen(c,west,east,north,south,0,simple_sharpness);
  result=mix(result,simple,SIMPLE_WEIGHT);
 }
 #ifndef TV_ECONOMY
 result=autoFinish(result,c,west,east,north,south);
 #endif
 #ifdef TV_FLAT_SKIP
 }
 #endif
 #if SDR_TONE
 result=gradeSdr(result,c,west,east,north,south);
 #endif
 #elif defined(TV_SINGLE_SAMPLE)
 vec3 c=sample(tc).rgb;
 vec3 result=gradeSdr(c,c,c,c,c,c);
 #else
 highp vec2 p=vec2(0.);vec3 c=at(p), result=c;
 vec3 west=at(p-vec2(1,0)),east=at(p+vec2(1,0));
 vec3 south=at(p-vec2(0,1)),north=at(p+vec2(0,1));
 // Gradient sign reversals identify fine texture/extrema, even at low contrast.
 // Reuse these neighbors for cleanup; no extra classification render target.
 float reversal=sqrt(max(0.,max(-lum(c-west)*lum(east-c),-lum(c-south)*lum(north-c))));
 float textureMask=smoothstep(.003,.015,reversal);
 // Color extrema matter even on nearly isoluminant colored text and fine lines.
 if(selective){
  vec3 rx=max(-(c-west)*(east-c),-(c-south)*(north-c));
  textureMask=max(textureMask,smoothstep(.003,.015,sqrt(max(0.,max(max(rx.r,rx.g),rx.b)))));
 }
 // Detect a small step between smooth regions; do not assume a codec block grid.
 #if SPATIAL_CLEANUP
 if(cleanup>0.)for(int axis=0;axis<2;axis++){
  vec2 d=axis==0?vec2(1,0):vec2(0,1);
  vec3 l=axis==0?west:south,ll=at(p-2.*d),r=axis==0?east:north,rr=at(p+2.*d);
  float left=selective?peak(c-l):abs(lum(c-l)),right=selective?peak(r-c):abs(lum(r-c));
  float outerL=selective?peak(l-ll):abs(lum(l-ll)),outerR=selective?peak(rr-r):abs(lum(rr-r));
  float jump=max(left,right),side=min(left,right);
  float smoothSides=1.-smoothstep(.003,.025,max(max(outerL,outerR),side));
  float smallStep=smoothstep(.003,.012,jump)*(1.-smoothstep(.04,.10,jump));
  // Reject a continuous ramp: it is not evidence of a compression boundary.
  float confidence=selective?1.-smoothstep(.2,.7,max(max(outerL,outerR),side)/max(jump,1e-5)):1.;
  vec3 across=left>right?l:r;
  // Preserve a weak stroke that crosses a block boundary. A large jump
  // on the other axis means this pixel is also on a real contour.
  float crossing=axis==0?peak(north-south):peak(west-east);
  float weight=cleanup*confidence*smoothSides*smallStep*.8*(1.-textureMask);
  result=mix(result,(c+across)*.5,weight*(1.-smoothstep(.055,.16,crossing)));
 }
 #endif
 #if SPATIAL_DEBAND
 if(deband>0.){
  // Keep opposing taps paired. A single outlier used to veto all
  // directions, even when a second pair followed the smooth surface.
  vec3 correction=vec3(0.);
  float radius=mix(2.,8.,deband);
  for(int axis=0;axis<2;axis++){
   if(float(axis*2)>=debandTaps)break;
   vec2 d=trunc2((axis==0?vec2(1.,.5):vec2(.5,-1.))*radius);
   vec3 a=at(p+d)-c,b=at(p-d)-c;
   float distance=max(peak(a),peak(b));
   float weight=1.-smoothstep(.006,.012+deband*.04,distance);
   correction+=(a+b)*weight;
  }
  result+=correction*(deband*.8*(1.-textureMask)/max(debandTaps,2.));
 }
 #endif
 #if SPATIAL_CHROMA
 if(chroma>0.){
  // Chroma from luma. 4:2:0 color is upsampled with a ~2 px blur while luma
  // stays sharp. Across a luma edge, samples 2 px away on each side carry
  // clean color; the center luma says which side (or blend) it belongs to.
  vec2 g=vec2(lum(east)-lum(west),lum(north)-lum(south));
  float gl=length(g);
  if(gl>4./255.){
   highp vec2 d=g/gl*2.;
   vec3 A=at(p-d),B=at(p+d);
   float yA=lum(A),yB=lum(B),Y=lum(result),span=yB-yA;
   float s=clamp((Y-yA)/(abs(span)>1e-4?span:1e-4),0.,1.);
   vec2 cA=vec2(A.b,A.r)-yA,cB=vec2(B.b,B.r)-yB,cur=vec2(result.b,result.r)-Y,pred=mix(cA,cB,s);
   // Only a blend of both sides is treated as upsampling blur; color outside
   // that range is real detail (thin colored lines, text) and is kept.
   vec2 inside=step(min(cA,cB)-2./255.,cur)*step(cur,max(cA,cB)+2./255.);
   // Move along a single color vector. A thin mark outside the
   // prediction in either channel is real detail, even at equal luma.
   float weight=chroma*smoothstep(4./255.,12./255.,abs(span))*min(inside.x,inside.y);
   vec2 cb_cr=mix(cur,pred,weight);
   float Bc=cb_cr.x+Y,Rc=cb_cr.y+Y;
   vec3 target=vec3(Rc,(Y-.2126*Rc-.0722*Bc)/.7152,Bc);
   // Avoid clipping one channel when a saturated edge is reconstructed.
   vec3 shift=target-result;
   vec3 room=mix(result,1.-result,step(vec3(0.),shift));
   vec3 allowed=room/max(abs(shift),vec3(.0001));
   result+=shift*clamp(min(min(allowed.r,allowed.g),allowed.b),0.,1.);
  }
 }
 #endif
 #if SPATIAL_DETAIL
 if(detail>0.){
  // Reuse center/cross samples; fetch only diagonals and distance-2 cross.
  vec3 w[8]=vec3[8](at(p+vec2(-1,-1)),at(p+vec2(1,-1)),at(p+vec2(-1,1)),at(p+vec2(1,1)),at(p+vec2(2,0)),at(p-vec2(2,0)),at(p+vec2(0,2)),at(p-vec2(0,2)));
  float lo=min(min(lum(c),min(lum(west),lum(east))),min(lum(south),lum(north))),hi=max(max(lum(c),max(lum(west),lum(east))),max(lum(south),lum(north)));
  for(int i=0;i<4;i++){float l=lum(w[i]);lo=min(lo,l);hi=max(hi,l);}
  // Cleanup/deband already smoothed this pixel: do not restore what they removed.
  float untouched=1.-smoothstep(.5/255.,2./255.,peak(result-c));
  // Luma-only detail: no colored fringes. Coring grows near strong edges so
  // encoder ringing/mosquito noise is not amplified with real texture. The
  // wide range (5x5 cross + ring) finds strong edges up to ~3 px away.
  float L=lum(result),range=hi-lo,wLo=lo,wHi=hi;
  for(int i=4;i<8;i++){float l=lum(w[i]);wLo=min(wLo,l);wHi=max(wHi,l);}
  float fine=lum(c)-.25*(lum(west)+lum(east)+lum(south)+lum(north));
  float ring=0.;
  for(int i=0;i<8;i++){
   vec2 d=i==0?vec2(3.5,.5):i==1?vec2(-3.5,-.5):i==2?vec2(.5,-3.5):i==3?vec2(-.5,3.5):i==4?vec2(2.5):i==5?vec2(-2.5):i==6?vec2(2.5,-2.5):vec2(-2.5,2.5);
   float l=lum(at(p+d));ring+=l;wLo=min(wLo,l);wHi=max(wHi,l);
  }
  float clarity=lum(c)-ring/8.;
  float t=1.5/255.+.06*range+.04*(wHi-wLo);
  fine=sign(fine)*max(abs(fine)-t,0.);clarity=sign(clarity)*max(abs(clarity)-t,0.);
  float dL=detail*untouched*(1.2*fine+.8*clarity*(1.-smoothstep(.15,.4,wHi-wLo)));
  float margin=detail*2./255.;
  // Bound new overshoot only; never pull an existing value back.
  result+=clamp(L+dL,min(L,lo-margin),max(L,hi+margin))-L;
 }
 #endif
 #if SPATIAL_ANTIALIAS
 if(antialias>0.){
  // Same directional AA as antialias.glsl, fused here when temporal is off:
  // saves a full-frame pass and render target (memory bandwidth on iGPUs).
  // Direction and blend come from the source; the blend is applied as a delta.
  float nw=lum(at(p+vec2(-1,1))),ne=lum(at(p+vec2(1,1))),sw=lum(at(p+vec2(-1,-1))),se=lum(at(p+vec2(1,-1)));
  float mid=lum(c),lo=min(mid,min(min(nw,ne),min(sw,se))),hi=max(mid,max(max(nw,ne),max(sw,se)));
  // Edge tangent: the diagonal gradient (ne+se-nw-sw, nw+ne-sw-se) turned 90 degrees, so the two
  // samples lie along the edge, not across it (v10.1: the y sign was mirrored, blurring across).
  vec2 dir=vec2(-(nw+ne-sw-se),ne+se-nw-sw);
  float major=max(abs(dir.x),abs(dir.y));
  // Do not smooth across the two sides of a one-pixel stroke.
  float weight=antialias*(1.-textureMask)*smoothstep(.04,.15,hi-lo)*smoothstep(.05,.35,min(abs(dir.x),abs(dir.y))/max(major,1e-5));
  if(weight>0.){
   highp vec2 d=dir/max(major,1e-5)*.5;
   vec3 smoothColor=(at(p-d)+at(p+d))*.5;
   float sl=lum(smoothColor);
   // Audit C03: result already carries the other filters, so the delta is bounded on it: the AA never pushes
   // the luma of the result past the source neighborhood (new overshoot only; an existing value is kept).
   if(sl>=lo&&sl<=hi){vec3 delta=(smoothColor-c)*weight;float L=lum(result),dl=lum(delta),target=clamp(L+dl,min(L,lo),max(L,hi));
    result+=abs(dl)>1e-5?delta*((target-L)/dl):delta;}
  }
 }
 #endif
 // On devices without float color targets, dither before this first quantization.
 if(quantize&&(deband>0.||finish_dither))result+=(fract(52.9829189*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715))))-.5)/255.;
 if(finish_image){
  if(sharpness>0.){
   float untouched=1.-smoothstep(.5/255.,2./255.,peak(result-c));
   vec3 sharpened=adaptiveSharpen(c,west,east,north,south,sharpen_mode,sharpness);
   // With a second sharpness control, blend both estimates from the same taps.
   // Applying one after the other would sharpen halos twice.
   if(simple_sharpness>0.){
    vec3 simple=adaptiveSharpen(c,west,east,north,south,0,simple_sharpness);
    sharpened=mix(sharpened,simple,SIMPLE_WEIGHT);
   }
   result+=(sharpened-c)*untouched;
  }
 }
 if(finish_image)result=autoFinish(result,c,west,east,north,south);
 #if SDR_TONE
 result=gradeSdr(result,c,west,east,north,south);
 #endif
 #endif
 #if !defined(TV_PEAK_PROFILE) && !defined(TV_GRADE_ONLY)
 if(finish_image){
  float y=dot(result,vec3(.299,.587,.114));result=mix(vec3(y),result,saturation);
  result=(result-.5)*(1.+contrast_adjust)+.5+brightness;
 }
 #endif
 #ifdef LAB_FINISH
 // Reproduce the old RGBA8 intermediate before applying the residual limits.
 labFinish(floor(clamp(result,0.,1.)*255.+.5)/255.);
 #else
 gl_FragColor=vec4(clamp(result,0.,1.),1.);
 #endif
}
