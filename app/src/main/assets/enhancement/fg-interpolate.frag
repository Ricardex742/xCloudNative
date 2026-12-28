// Reconstruct from the two original frames only. Both private textures use
// CLAMP_TO_EDGE. Never feed generated pixels back into motion estimation.
precision highp float;
// Both originals have the output texture size and origin (0,0).
// Exact, unfiltered reads preserve static pixels. The vector field and
// displaced samples still need linear filtering at fractional coordinates.
#if __VERSION__ >= 300
in vec2 tc;
out vec4 pixelColor;
#define FILTERED texture
#define OUT pixelColor
#define AT_PIXEL(tex) texelFetch(tex,ivec2(tc*vec2(textureSize(tex,0))),0)
#else
varying vec2 tc;
#define FILTERED texture2D
#define OUT gl_FragColor
#define AT_PIXEL(tex) FILTERED(tex,tc)
#endif
uniform sampler2D source,history_tex,flow_forward,scene_mask;
uniform int gate_scene,protection;
uniform vec2 frame_size;
float peak(vec3 a){return max(a.x,max(a.y,a.z));}
void main(){
#ifndef FG_DISPLAY_LIMIT
 if(gate_scene!=0 && FILTERED(scene_mask,vec2(.5)).r<.5){
  OUT=vec4(AT_PIXEL(history_tex).rgb,1.);return;
 }
#endif
 vec3 base=AT_PIXEL(source).rgb;
 vec4 f=FILTERED(flow_forward,tc);
 if(f.z<.24){OUT=vec4(base,1.);return;}
 if(protection==1){
  // Static text and reticles survive camera motion. High contrast changes
  // at the periphery include counters that change shape between frames.
  vec3 delta=abs(base-AT_PIXEL(history_tex).rgb);
  float change=peak(delta);
  if(change<.02 || (change>.36 && min(abs(tc.y-.5)-.29,abs(tc.x-.5)-.23)>0.)){
   OUT=vec4(base,1.);return;
  }
 }
 // RG stores 128 + 2*v*confidence in bytes. Reaching this point
 // requires nonzero confidence, including after bilinear filtering.
 vec2 d=(f.xy*63.75-32.)/(frame_size*f.w);
 vec3 a=FILTERED(history_tex,tc-d).rgb,b=FILTERED(source,tc+d).rgb;
 // Check all three channels, including isoluminant disocclusions.
 float gap=peak(abs(a-b));
 float weight=clamp(min((f.z-.24)*5.,(.56-gap)*3.6),0.,1.);
 if(protection==2){
  // Mirror the left and right masks instead of recomputing four boxes.
  vec2 edge=min(tc,1.-tc);
  vec2 outer=smoothstep(vec2(-.015),vec2(.015),edge);
  vec2 horizontal=1.-smoothstep(vec2(.285,.335),vec2(.315,.365),edge.xx);
  vec2 vertical=smoothstep(vec2(.725,.735),vec2(.755,.765),vec2(tc.y,1.-tc.y));
  float mask=outer.x*outer.y*max(horizontal.x*vertical.x,horizontal.y*vertical.y);
  weight*=1.-mask;
 }
 OUT=vec4(mix(base,(a+b)*.5,weight),1.);
}
