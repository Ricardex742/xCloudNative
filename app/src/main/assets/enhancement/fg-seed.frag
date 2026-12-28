// Sparse bidirectional search. Alternate direction in 2x2 tiles so adjacent
// candidates cover both directions without evaluating two whole grids.
precision highp float;
varying vec2 tc;
uniform sampler2D source,history_tex,scene_mask;
uniform int gate_scene;
uniform vec2 frame_size;
uniform bool reduced_search;
vec2 pixel,axis;
vec4 center,plus,minus;
bool reverse;
vec4 reference(vec2 p){return reverse?texture2D(source,p):texture2D(history_tex,p);}
vec4 candidate(vec2 p){return reverse?texture2D(history_tex,p):texture2D(source,p);}
float cost(vec2 v){
 vec2 p=tc+v*pixel;
 vec4 error=abs(center-candidate(p))+abs(plus-candidate(p+axis))+abs(minus-candidate(p-axis));
 return dot(error,vec4(1./12.))+length(v)*.00023;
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
 axis=vec2(10.,4.)*pixel;
 reverse=mod(floor(gl_FragCoord.x*.5)+floor(gl_FragCoord.y*.5),2.)<1.;
 center=reference(tc);plus=reference(tc+axis);minus=reference(tc-axis);
 vec2 best=vec2(0.);
 float score=cost(best);
 if(score>.006){
  // Near an edge one direction loses support. Keep the extra candidates
  // there so the reduced search can still recover an incoming surface.
  vec2 border=min(tc,1.-tc)*frame_size;
  bool sparse=reduced_search && min(border.x,border.y)>48.;
  // Share diagonal coverage with the neighboring reverse proposals.
  // Keep the long axial search, then refine on a cross after the first ring.
  for(int i=-2;i<=2;i++)for(int j=-2;j<=2;j++){
   if(i==0 || j==0)continue;
   if(abs(float(i))+abs(float(j))>(sparse?2.:3.))continue;
   consider(vec2(float(j),float(i))*10.,best,score);
  }
  // Preserve long pans even when thermally limited. The last two
  // refinement steps recover movements between the axial samples.
  for(int i=1;i<=8;i++){
   if(sparse && i>2 && mod(float(i),2.)!=0.)continue;
   float t=float(i)*4.;
   consider(vec2(t,0.),best,score);consider(vec2(-t,0.),best,score);
   consider(vec2(0.,t),best,score);consider(vec2(0.,-t),best,score);
  }
  if(!sparse){
   consider(vec2(48.,0.),best,score);consider(vec2(-48.,0.),best,score);
   consider(vec2(0.,48.),best,score);consider(vec2(0.,-48.),best,score);
  }
  for(int step=0;step<3;step++){
   // Refinement on the denser grid still runs for near-exact seeds.
   if(score<.006)break;
   vec2 origin=best;
   float r=step==0?5.:step==1?2.5:1.;
   for(int i=-1;i<=1;i++)for(int j=-1;j<=1;j++)
    if((i!=0||j!=0)&&(step==0||i==0||j==0))consider(origin+vec2(float(j),float(i))*r,best,score);
  }
 }
 if(reverse)best=-best;
 gl_FragColor=vec4((vec2(128.)+best*2.)/255.,0.,1.);
}
