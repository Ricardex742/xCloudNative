// Re-score proposals at the actual midpoint, not at either endpoint.
// The four nearest coarse samples propagate camera motion into ambiguous blocks.
// The local score can still choose independent object motion or a static HUD.
precision highp float;
varying vec2 tc;
uniform sampler2D source,history_tex,flow_forward,scene_mask;
uniform int gate_scene;
uniform vec2 frame_size,grid;
vec2 pixel,axis;
vec4 difference(vec2 p,vec2 q){
 return abs(texture2D(history_tex,p)-texture2D(source,q));
}
float cost(vec2 v){
 vec2 d=v*pixel*.5;
 vec4 error=difference(tc-d,tc+d)+difference(tc-d+axis,tc+d+axis)+difference(tc-d-axis,tc+d-axis);
 return dot(error,vec4(1./12.))+length(v)*.000115;
}
void consider(vec2 v,inout vec2 best,inout float score){
 float c=cost(v);
 if(c<score){best=v;score=c;}
}
void main(){
 if(gate_scene!=0 && texture2D(scene_mask,vec2(.5)).r<.5){
  gl_FragColor=vec4(vec2(128./255.),0.,1.);return;
 }
 pixel=1./frame_size;
 axis=vec2(6.,-6.)*pixel;
 vec2 best=vec2(0.);
 float score=cost(best);
 if(score>.003){
  vec2 center=floor(tc*grid-.5)+.5;
  for(int i=0;i<=1;i++)for(int j=0;j<=1;j++){
   vec2 uv=(center+vec2(float(j),float(i)))/grid;
   vec2 v=(texture2D(flow_forward,uv).xy*255.-128.)*.5;
   if(dot(v,v)>.05)consider(v,best,score);
  }
  // Stop near one luma code. A single half-pixel-aligned correction
  // avoids chasing codec noise after a good neighborhood match.
  if(score>=.005){
   vec2 origin=best;
   float r=1.5;
   consider(origin+vec2(r,0.),best,score);
   consider(origin-vec2(r,0.),best,score);
   consider(origin+vec2(0.,r),best,score);
   consider(origin-vec2(0.,r),best,score);
  }
 }
 gl_FragColor=vec4((vec2(128.)+best*2.)/255.,1.-smoothstep(.085,.23,score),1.);
}
