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
// Both table writers and readers use the highp shader preamble. Round
// only on storage, preserving the cross, signed correction and HUD ramp.
#if !defined(TV_TABLE_WRITE) && !defined(TV_TABLE_READ)
precision SPATIAL_PRECISION float;
#endif
precision highp sampler2D;
uniform highp vec2 step_x,step_y;
#ifdef ADV_FINISH
const bool finish_image=ADV_FINISH;
#else
uniform bool finish_image;
#endif
uniform bool finish_dither;
uniform float lab_residual;
#ifdef ADV_SHARPEN
const int sharpen_mode=ADV_SHARPEN;
#ifdef ADV_SINGLE
const float simple_sharpness=0.;
#else
uniform float simple_sharpness;
#endif
#elif defined(TV_SIMPLE)
const int sharpen_mode=0;
const float simple_sharpness=0.;
#elif defined(LIGHT_RCAS)
const int sharpen_mode=1;
#ifdef TV_LIGHT_PEAK
const float simple_sharpness=1.;
const vec2 light_params=vec2(1.,.5);
#else
uniform float simple_sharpness;
uniform vec2 light_params;
#endif
#else
uniform int sharpen_mode;
uniform float simple_sharpness;
#endif
#ifdef LIGHT_RCAS
#define SIMPLE_WEIGHT light_params.y
#else
#define SIMPLE_WEIGHT (simple_sharpness/(sharpness+simple_sharpness))
#endif
#ifdef TV_LIGHT_PEAK
const float sharpness=1.,saturation=1.,brightness=0.,contrast_adjust=0.;
#elif defined(TV_PEAK_PROFILE)
const float sharpness=1.,tone_amount=1.;
#elif defined(TV_SLIDER_PROFILE) && defined(TV_FULL_SHARPNESS)
const float sharpness=1.;
#else
uniform float sharpness,saturation,brightness,contrast_adjust;
#endif
uniform float cleanup, deband, chroma, detail, antialias;
#ifdef SPATIAL_APP
uniform float debandTaps;
const bool quantize=true,selective=true;
#elif defined(SPATIAL_FIXED)
const float debandTaps=SPATIAL_TAPS;
const bool quantize=SPATIAL_QUANTIZE,selective=SPATIAL_SELECTIVE;
#else
uniform float debandTaps;
uniform bool quantize,selective;
#endif

float peak(vec3 c){return max(max(abs(c.r),abs(c.g)),abs(c.b));}
// Even a small luma error can cross the anti-ringing threshold on bright rims.
// Keep these dot products and the extrema at full precision on the packed path.
#ifdef TV_PACKED_GRADE
#define LUMA_PRECISION highp
#else
#define LUMA_PRECISION SPATIAL_PRECISION
#endif
LUMA_PRECISION float lum(LUMA_PRECISION vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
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
uniform highp float night;
#endif
#else
uniform float cinema;
#endif
#endif
/* ADAPTIVE_SHARPEN */
#if SDR_TONE
#ifdef TV_VERTEX_SCENE
varying highp vec3 scene_params;
#if defined(TV_AXIS_PEAK) && defined(TV_SHARED_CINEMA)
varying mediump vec2 film_params;
#endif
#else
uniform sampler2D scene_key;
uniform bool use_scene;
#endif
#ifdef TV_TABLE_READ
#ifdef TV_VOLUME_READ
uniform highp sampler3D grade_table;
#else
uniform highp sampler2D grade_table;
#endif
vec3 lookupSdr(vec3 rgb,float hud){
 rgb=clamp(rgb,0.,1.);
 highp vec3 grid=rgb*63.;
 #ifdef TV_VOLUME_READ
 vec3 offset=texture(grade_table,grid*(1./64.)+.5/64.).rgb;
 #else
 // Interpolate adjacent blue slices. Coordinates stay in the red/green
 // texel centers of one slice, including at a fully saturated endpoint.
 highp vec2 uv=grid.rg*vec2(1./4096.,1./64.)+vec2(floor(grid.b)/64.+.5/4096.,.5/64.);
 vec3 a=texture2D(grade_table,uv).rgb;
 vec3 b=texture2D(grade_table,uv+vec2(1./64.,0.)).rgb;
 vec3 offset=mix(a,b,fract(grid.b));
 #endif
 return rgb+offset*(tone_amount*(1.-hud));
}
#endif
// The image presets share one cross for sharpening, weak block boundaries,
// colored specks and diagonal cleanup. The center cannot vote for its own
// detail. Use one signed luma correction so H.264 chroma stays unsharpened.
vec3 profileFinish(vec3 c,vec3 w,vec3 e,vec3 n,vec3 s){
 LUMA_PRECISION float y=lum(c),l=lum(w),r=lum(e),t=lum(n),b=lum(s);
 LUMA_PRECISION float hi=max(max(l,r),max(t,b)),lo=min(min(l,r),min(t,b));
 vec2 acrossAxis=abs(vec2(l-r,t-b));
 float span=hi-lo,dx=acrossAxis.x,dy=acrossAxis.y,across=max(dx,dy);
 float fine=y-.25*(l+r+t+b);
 // Two comparable gradients can be the same diagonal step. Count the
 // second only as the slopes converge. Keep a tighter rim on codec steps.
 float stepHeight=max(across,3.*min(dx,dy)-across);
 float rim=max(0.,3.1875*abs(fine)-stepHeight);
 float bound=.245/255.+1.40*rim;
 float opposed=span-across;
 float shift;
 #if !defined(TV_ECONOMY) && !defined(TV_NO_AUTO)
 float clean=clamp(1.58-12.*span-25.*opposed,0.,1.);
 #endif
 #ifdef TV_TABLE_READ
 // At these bounds the support ramps are both zero (18*.057 < 1.03
 // and 27.5*.034 < .94). Keep this guard ahead of both ramps.
 // The rim bound is at most .1215, below the other limit (.1248).
 // AA <= max(0,5*across-.15), since the weaker gradient is
 // at most across. Here 17*span+20*opposed < 1.73. Therefore
 // cleanup dominates AA, even on a slope shared by both axes.
 float hud=0.;
 if(all(lessThanEqual(vec3(span,opposed,abs(fine)),vec3(.057,.034,.027)))){
  shift=clamp(-.52*fine,-bound,bound);
  #if !defined(TV_ECONOMY) && !defined(TV_NO_AUTO)
  shift-=auto_filter*fine*clean;
  #endif
 }else
 #endif
 {
  #ifdef TV_TABLE_READ
  // Reuse the original luma cross, including subpixel edges.
  float thin=max(abs(l+r-2.*y)-abs(l-r),abs(t+b-2.*y)-abs(t-b));
  hud=clamp(3.5*thin-1.12,0.,1.);
  #endif
  // Gate one-sided steps and narrow strokes separately. Opposite taps
  // cancel on a stroke, which can carry detail below the codec step floor.
  // Keep both ramps in multiply-add form for the packed TV path.
  #ifdef TV_TABLE_READ
  float support=clamp(max(18.*span-1.03,27.5*opposed-.94),0.,1.);
  #else
  float support=clamp(max(18.*span-1.03,27.5*span-27.5*across-.94),0.,1.);
  #endif
  float gain=(2.03+lab_residual)*support-.52;
  // Protect isolated highlights without promoting small bright codec errors.
  gain=max(gain,min(10.*abs(fine)-1.21,0.));
  // Reserve less than half a code on a clean step, with a wider
  // envelope for supported texture and a ceiling on hard transitions.
  vec2 limits=vec2(.138-.23*span,bound);
  float limit=min(limits.y,max(2./255.,limits.x));
  shift=sharpness*clamp(gain*fine,-limit,limit);
  #if !defined(TV_ECONOMY) && !defined(TV_NO_AUTO)
  vec2 aaGate=clamp(vec2(12.5,-6.)*vec2(min(dx,dy),span)+vec2(-.375,1.92),0.,1.);
  float aa=.4*aaGate.x*aaGate.y;
  shift-=auto_filter*clamp(fine,-.027,.027)*max(clean,aa);
  #endif
 }
 // Dampen small 4:2:0 fringes independently of luma. A saturated stroke
 // exceeds this range and must not be blended with the background.
 vec3 fringe=(c-.25*((w+e)+(n+s)))-fine;
 float quiet=clamp(2.48-24.*peak(fringe),0.,1.);
 float chroma=sharpness;
 // At full sharpness the cleanup weight (.65 or less) cannot increase this.
 #if !defined(TV_ECONOMY) && !defined(TV_NO_AUTO) && !defined(TV_FULL_SHARPNESS)
 chroma=max(chroma,auto_filter*.65*clean);
 #endif
 #ifdef TV_TABLE_READ
 // Combine the small residuals before adding them back to the center.
 vec3 adjusted=c+(shift-fringe*(quiet*chroma));
 return lookupSdr(adjusted,hud);
 #else
 return c+shift-fringe*(quiet*chroma);
 #endif
}
#ifdef TV_TABLE_WRITE
// The 64³ grid is already in gamut. At full strength only the reader
// needs a neighborhood and the HUD mask, computed from real video taps.
vec3 tableCorrection(vec3 rgb){
 float y=lum(rgb);
#else
vec3 gradeSdr(vec3 rgb,vec3 center,vec3 w,vec3 e,vec3 n,vec3 s){
 rgb=clamp(rgb,0.,1.);
 float y=lum(rgb);
 #ifdef TV_SINGLE_SAMPLE
 // The quad already contains neighboring luma. Keep high-contrast HUD strokes
 // without four more external texture reads or a separate edge texture.
 float hud=smoothstep(.18,.45,max(abs(dFdx(y)),abs(dFdy(y))));
 #else
 LUMA_PRECISION float mid=lum(center),l=lum(w),r=lum(e),u=lum(n),d=lum(s);
 float upper=max(max(l,r),max(u,d)),lower=min(min(l,r),min(u,d));
 float hi=max(upper,mid),lo=min(lower,mid);
 float span=hi-lo;
 // Subtract the change across each axis. A step gives zero, while a
 // narrow stroke gives twice its contrast against the nearer neighbor.
 // Bypassing the grade on both sides of a step would leave a bright rim.
 float thin=max(abs(l+r-2.*mid)-abs(l-r),abs(u+d-2.*mid)-abs(u-d));
 float hud=clamp(3.5*thin-1.12,0.,1.);
 #endif
#endif
 float envelope=y-y*y;
 #ifdef TV_VERTEX_SCENE
 // A rotated grid uses the same full-precision exposure as the axis-aligned
 // vertex program. Round only after weighting the scene, in both paths.
 #if defined(TV_PACKED_GRADE) && !defined(TV_AXIS_PEAK)
 highp vec3 scene=scene_params;
 #ifdef TV_SHARED_CINEMA
 scene*=vec3(mix(.25,.24,night),.28,.045);
 #else
 scene=vec3(.60*scene.g,.76*scene.b,1.-.48*scene.b);
 #endif
 #else
 vec3 scene=scene_params;
 #endif
 #else
 vec3 scene=use_scene?texture2D(scene_key,vec2(.5)).rgb:vec3(.45,0.,0.);
 #endif
 float film=min(cinema,1.);
 #ifndef TV_SHARED_CINEMA
 float night=max(cinema-1.,0.);
 #endif
 // At the aligned TV preset the vertex program already applied the
 // scene-wide factors. Keep per-pixel luma, hue and HUD protection live.
 #ifdef TV_PACKED_GRADE
 float shadowWeight=scene.r,highlightWeight=scene.g,chromaWeight=scene.b;
 #else
 float shadowWeight=0.;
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
  float toe=clamp(1.14-2.78*y,0.,1.);
  float shoulder=clamp(2.78*y-1.64,0.,1.);
  // Open lower midtones for a lit room. Keep a toe in Dark so black detail
  // survives, and compress the upper highlights in both modes.
  #if !defined(TV_AXIS_PEAK) || !defined(TV_SHARED_CINEMA)
  vec2 film_params=vec2(-.12,.592)-night*vec2(.478,.14);
  #endif
  // A steeper midtone slope separates low-contrast materials. The
  // matching toe and shoulder keep the pivot and both endpoints stable.
  curve=.806*y+film_params.x+film_params.y*toe-.5086*shoulder;
  #ifndef TV_PACKED_GRADE
  shadowWeight=mix(.25,.24,night)*dark;
  float highlightWeight=.28*bright;
  #endif
  curve+=shadowWeight*clamp(1.53-2.66*y,0.,1.)-highlightWeight*clamp(2.34*y-.90,0.,1.);
 }else{
  // HDR10+-inspired SDR grade. Restore separation where the scene has
  // many dark or bright pixels, without shifting the entire exposure.
  // A brighter upper midrange than the FSR preset, with a soft toe and
  // shoulder. Coverage controls how far each end can expand in this scene.
  curve=1.73*y-.625+.455*(1.-smoothstep(.045,.29,y))-.49*smoothstep(.69,1.,y);
  #ifndef TV_PACKED_GRADE
  shadowWeight=.60*scene.g;
  float highlightWeight=.76*scene.b;
  #endif
  curve+=shadowWeight*clamp(1.34-2.71*y,0.,1.)-highlightWeight*clamp(3.2*y-1.48,0.,1.);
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
 float seam=labSeam(upper-lower,abs(l-r),abs(u-d),fine);
 float textureWeight=clamp(min(32.*(upper-lower)-.66,2.21-5.8*span),0.,1.)*(1.-seam);
 float limit=min(.024,span*.14);
 change+=clamp(detail,-limit,limit)*textureWeight*min(1.,envelope*8.);

 #endif
 // A shared chroma scale maintains hue. Leave already saturated primaries alone.
 float high=max(max(rgb.r,rgb.g),rgb.b),low=min(min(rgb.r,rgb.g),rgb.b);
 float spread=high-low;
 float headroom=clamp(14.-14.*spread,0.,1.);
 // Keep saturated highlights colorful instead of lifting them toward white.
 if(cinema==0.) change*=1.-.72*clamp(3.36*spread-1.86,0.,1.);
 float margin=change<0.?low:1.-high;
 // The reserve clamp below also bounds the result to the unit interval.
 LUMA_PRECISION float target=y+change*headroom*min(1.,32.*margin);
 // Keep some margin even at the final 8-bit rounding step.
 vec2 room=vec2(low,1.-high);
 vec2 reserve=min(room,vec2(.25,.44)*room+vec2(.00125,.002));
 target=clamp(target,reserve.x,1.-reserve.y);
 vec3 pivot=vec3(target);
 float chromaGain;
 if(cinema>0.){
  // Warm neutral midtones. Ease off on blue-gray surfaces so steel and
  // snow stay cool. Fade the tint at both ends of the luma scale.
  float cool=clamp((rgb.b-rgb.r)*17.5-.18,0.,1.);
  // Keep lamps and white lettering neutral before the brightest channel clips.
  float whiteRoom=clamp(7.-7.*high,0.,1.);
  float warmth=clamp(1.2-3.4*spread,0.,1.)*(1.-.87*cool)*whiteRoom*(target-target*target);
  pivot+=vec3(.096,-.012,-.165)*warmth;
  #ifndef TV_PACKED_GRADE
  float chromaWeight=.045*scene.b;
  #endif
  // Avoid boosting unstable 4:2:0 color in near-neutrals. Concentrate
  // chroma in mid-saturation paint and scenery, then roll off for lights.
  // Reuse the smoothed scene exposure to recover muted colors in dim
  // scenes. Equal RGB channels remain on the warm pivot.
  chromaGain=min(4.5*spread-.44+1.125*shadowWeight,clamp(1.20-1.58*spread,-.02,.70))-chromaWeight;
 }else{
  // Boost moderately colorful surfaces, easing off near neutrals,
  // warm skin-like hues, luminous colors and scenes full of highlights.
  float body=clamp(min(13.*spread-.38,2.04-2.44*spread),0.,1.);
  float warmHue=smoothstep(0.,.088,min(rgb.r-rgb.g,rgb.g-rgb.b));
  #ifndef TV_PACKED_GRADE
  float chromaWeight=1.-.48*scene.b;
  #endif
  chromaGain=(.024+.594*body)*(1.-.82*warmHue)*
             (1.-.72*clamp(3.91*y-2.63,0.,1.))*chromaWeight;
 }
 float boost=1.+chromaGain*headroom*min(1.,envelope*6.);
 // The blue and red pivots are the lower and upper bounds respectively.
 // Use the same scale for all channels to avoid hue shifts at the gamut limit.
 // The divisor must remain a normal number on half-float ALUs.
 #ifdef TV_TABLE_WRITE
 // Reuse the same upper bound as the target clamp.
 vec2 available=vec2(pivot.b-reserve.x,(1.-reserve.y)-pivot.r);
 vec2 roomGain=available/max(vec2(y-low,high-y),vec2(.0001));
 #else
 vec2 roomGain=(vec2(pivot.b,1.-pivot.r)-reserve)/max(vec2(y-low,high-y),vec2(.0001));
 #endif
 float gain=min(boost,min(roomGain.x,roomGain.y));
 #ifdef TV_TABLE_WRITE
 return pivot-rgb+(rgb-y)*max(0.,gain);
 #else
 return rgb+(pivot-rgb+(rgb-y)*max(0.,gain))*(tone_amount*(1.-hud));
 #endif
}
#endif
#ifdef TV_VOLUME_WRITE
layout(local_size_x=8,local_size_y=4,local_size_z=2) in;
layout(rgba16f,binding=0) uniform writeonly highp image3D grade_volume;
uniform highp sampler2D scene_key;
void main(){
 highp vec3 scene=texelFetch(scene_key,ivec2(0),0).rgb;
 scene_params=scene;
 /* TV_VOLUME_EXPOSURE */
 highp ivec3 index=ivec3(gl_GlobalInvocationID);
 vec3 rgb=vec3(index)/63.;
 imageStore(grade_volume,index,vec4(tableCorrection(rgb),1.));
}
#else
#ifdef TV_NATIVE
highp vec3 tvSample(vec2 p,vec2 offset){
 #ifdef TV_AXIS_PEAK
 highp vec2 uv=tc+offset*vec2(step_x.x,step_y.y);
 #ifndef TV_EXTERNAL_EDGE
 uv=clamp(uv,vec2(0.),vec2(1.));
 #endif
 return sample(uv).rgb;
 #elif defined(TV_EXTERNAL_EDGE)
 // External OES requires CLAMP_TO_EDGE. Preserve the decoder transform and
 // linear filtering, including for a fractional crop.
 return sample(tc+offset.x*step_x+offset.y*step_y).rgb;
 #else
 return at(offset);
 #endif
}
#if defined(TV_AXIS_PEAK) && defined(TV_EXTERNAL_EDGE)
varying highp vec4 cross_uv;
#endif
/* TV_CROSS */
#endif
#ifdef LAB_FINISH
void labFinish(vec3 enhanced);
#endif
void main(){
 #ifdef TV_TABLE_WRITE
 // 64 adjacent blue slices. The fractional x within a slice selects red.
 vec3 rgb=floor(vec3(fract(tc.x*64.)*64.,tc.y*64.,tc.x*64.))/63.;
 gl_FragColor=vec4(tableCorrection(rgb),1.);
 #else
 #ifdef TV_GRADE_ONLY
 // Color before RCAS. Keep the HUD mask and the detail term of the original grade.
 vec3 c=at(vec2(0.));
 vec3 result=gradeSdr(c,c,at(vec2(-1.,0.)),at(vec2(1.,0.)),at(vec2(0.,1.)),at(vec2(0.,-1.)));
 #elif defined(TV_NATIVE)
 highp vec3 c=sample(tc).rgb,west,east,south,north;
 #if defined(TV_AXIS_PEAK) && defined(TV_EXTERNAL_EDGE)
 // External samplers clamp at the image edge, including the last column.
 west=sample(vec2(cross_uv.x,tc.y)).rgb;
 east=sample(vec2(cross_uv.z,tc.y)).rgb;
 south=sample(vec2(tc.x,cross_uv.y)).rgb;
 north=sample(vec2(tc.x,cross_uv.w)).rgb;
 #else
 tvCross(vec2(0.),c,west,east,south,north);
 #endif
 vec3 result=c;
 #if SDR_TONE && defined(TV_SIMPLE)
 result=profileFinish(c,west,east,north,south);
 #else
 result=adaptiveSharpen(c,west,east,north,south,sharpen_mode,sharpness);
 #if !defined(LIGHT_RCAS) || !defined(TV_FIXED_FINISH)
 if(simple_sharpness>0.)
 #endif
 {
  vec3 simple=adaptiveSharpen(c,west,east,north,south,0,simple_sharpness);
  result=mix(result,simple,SIMPLE_WEIGHT);
 }
 #if !defined(TV_ECONOMY) && !defined(TV_NO_AUTO)
 result=autoFinish(result,c,west,east,north,south);
 #endif
 #endif
 #if SDR_TONE && !defined(TV_TABLE_READ)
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
 float reversal=max(-lum(c-west)*lum(east-c),-lum(c-south)*lum(north-c));
 // Color extrema matter even on nearly isoluminant colored text and fine lines.
 if(selective){
  vec3 rx=max(-(c-west)*(east-c),-(c-south)*(north-c));
  reversal=max(reversal,max(max(rx.r,rx.g),rx.b));
 }
 // Both ramps are monotonic. Apply the common ramp only to the stronger reversal.
 float textureMask=smoothstep(.003,.015,sqrt(max(0.,reversal)));
 // A specialized advanced pass includes exactly the positive controls.
 // Generic and fallback programs still accept zero at draw time.
 // Detect a small step between smooth regions; do not assume a codec block grid.
 #if SPATIAL_CLEANUP
 #ifndef ADV_SHARPEN
 if(cleanup>0.)
 #endif
 for(int axis=0;axis<2;axis++){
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
 #ifndef ADV_SHARPEN
 if(deband>0.)
 #endif
 {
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
  vec3 adjustment=correction*(deband*.8*(1.-textureMask)/max(debandTaps,2.));
  #if SPATIAL_CLEANUP
  // Both stages estimate a correction relative to c. Where their
  // direction agrees, apply only the part not already deblocked.
  adjustment-=clamp(result-c,min(vec3(0.),adjustment),max(vec3(0.),adjustment));
  #endif
  result+=adjustment;
 }
 #endif
 #if SPATIAL_CHROMA
 #ifndef ADV_SHARPEN
 if(chroma>0.)
 #endif
 {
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
 #ifndef ADV_SHARPEN
 if(antialias>0.)
 #endif
 {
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
 #ifdef ADV_SHARPEN
 if(SPATIAL_DEBAND==1 || finish_dither)
 #else
 if(quantize&&(deband>0.||finish_dither))
 #endif
 result+=(fract(52.9829189*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715))))-.5)/255.;
 #if SDR_TONE && !defined(ADV_SHARPEN)
 if(finish_image && sharpness>0. && sharpen_mode==0 && simple_sharpness==0. && !finish_dither
    && cleanup==0. && deband==0. && chroma==0. && antialias==0.){
  result=profileFinish(c,west,east,north,south);
 }else
 #endif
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
  result=autoFinish(result,c,west,east,north,south);
 }
 #if SDR_TONE
 result=gradeSdr(result,c,west,east,north,south);
 #endif
 #endif
 #if !defined(TV_PEAK_PROFILE) && !defined(TV_SLIDER_PROFILE) && !defined(TV_GRADE_ONLY)
 #ifndef TV_FIXED_FINISH
 if(finish_image)
 #endif
 {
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
 #endif
}
#endif
