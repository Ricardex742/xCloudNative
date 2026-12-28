// Reconstruct from the two original frames only. Both private textures use
// CLAMP_TO_EDGE. Never feed generated pixels back into motion estimation.
precision highp float;
varying vec2 tc;
uniform sampler2D source,history_tex,flow_forward,scene_mask;
uniform int gate_scene,protection;
uniform vec2 frame_size;
float peak(vec3 a){return max(a.x,max(a.y,a.z));}
float box(vec2 p,vec2 lo,vec2 hi){
 vec2 a=smoothstep(lo-.015,lo+.015,p),b=1.-smoothstep(hi-.015,hi+.015,p);
 return a.x*a.y*b.x*b.y;
}
void main(){
#ifndef FG_DISPLAY_LIMIT
 if(gate_scene!=0 && texture2D(scene_mask,vec2(.5)).r<.5){
  gl_FragColor=vec4(texture2D(history_tex,tc).rgb,1.);return;
 }
#endif
 vec3 base=texture2D(source,tc).rgb;
 vec4 f=texture2D(flow_forward,tc);
 if(f.z<.415){gl_FragColor=vec4(base,1.);return;}
 if(protection==1){
  // Static text and reticles survive camera motion. High contrast changes
  // at the periphery include counters that change shape between frames.
  vec3 delta=abs(base-texture2D(history_tex,tc).rgb);
  float change=peak(delta);
  if(change<.033 || (change>.36 && min(abs(tc.y-.5)-.29,abs(tc.x-.5)-.23)>0.)){
   gl_FragColor=vec4(base,1.);return;
  }
 }
 // RG stores 128 + 2*v*confidence in bytes. Reaching this point
 // requires nonzero confidence, including after bilinear filtering.
 vec2 d=(f.xy*63.75-32.)/frame_size/f.w;
 vec3 a=texture2D(history_tex,tc-d).rgb,b=texture2D(source,tc+d).rgb;
 // Check all three channels, including isoluminant disocclusions.
 float gap=peak(abs(a-b));
 float weight=clamp(min((f.z-.415)*2.7,(.33-gap)*5.5),0.,1.);
 if(protection==2){
  float mask=max(max(box(tc,vec2(0,.74),vec2(.30,1)),box(tc,vec2(.70,.74),vec2(1))),
                 max(box(tc,vec2(0),vec2(.35,.25)),box(tc,vec2(.65,0),vec2(1,.25))));
  weight*=1.-mask;
 }
 gl_FragColor=vec4(mix(base,(a+b)*.5,weight),1.);
}
