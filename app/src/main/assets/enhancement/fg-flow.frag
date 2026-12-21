// Original xCloudNative block matching, MIT. Image motion, not engine vectors.
precision highp float;
varying vec2 tc;
uniform sampler2D source,history_tex,scene_mask;
uniform int gate_scene;
#ifdef FG_FAST_SEARCH
const bool reduced_search=true;
#else
uniform bool reduced_search;
#endif
uniform vec2 frame_size;
float luma(vec3 c){return dot(c,vec3(.299,.587,.114));}
#ifdef FG_DISPLAY_LIMIT
// Both private RGBA textures use CLAMP_TO_EDGE and are no larger than
// frame_size. Hardware clamps at or inside the source half-texel bound.
float a(vec2 uv){return luma(texture2D(history_tex,uv).rgb);}
float b(vec2 uv){return luma(texture2D(source,uv).rgb);}
#else
float a(vec2 uv){return luma(texture2D(history_tex,clamp(uv,.5/frame_size,1.-.5/frame_size)).rgb);}
float b(vec2 uv){return luma(texture2D(source,clamp(uv,.5/frame_size,1.-.5/frame_size)).rgb);}
#endif
// The reference cross is invariant over the entire search.
float centerY;
vec4 crossY;
vec2 dx,dy;
float cost(vec2 v){
 vec2 p=tc+v/frame_size;
 vec4 delta=abs(crossY-vec4(b(p+dx),b(p-dx),b(p+dy),b(p-dy)));
 return (abs(centerY-b(p))+delta.x+delta.y+delta.z+delta.w)*.2;
}
void consider(vec2 v, inout vec2 best, inout float score, inout float bestCost){
 float c=cost(v),rank=c+length(v)*.000025;
 if(rank<score){score=rank;bestCost=c;best=v;}
}
void main(){
#ifndef FG_DISPLAY_LIMIT
 if(gate_scene!=0 && texture2D(scene_mask,vec2(.5)).r<.5){
  gl_FragColor=vec4(vec2(128./255.),0.,1.);return;
 }
#endif
 dx=vec2(2./frame_size.x,0.);dy=vec2(0.,2./frame_size.y);
 centerY=a(tc);crossY=vec4(a(tc+dx),a(tc-dx),a(tc+dy),a(tc-dy));
 vec2 best=vec2(0);float score=cost(best),bestCost=score;
 if(score==0.){gl_FragColor=vec4(vec2(128./255.),1.,1.);return;}
 // In the reduced grid only the three vertical/diagonal positions
 // survive in each outer row. Preserve row order and tie breaking.
 // A nonzero coarse candidate costs at least 8 *.000025 in distance alone.
 // Fine steps still run even if no coarse candidate can beat zero motion.
 if(score>8.*.000025){
  for(int y=-4;y<=4;y++){
   float yy=float(y)*8.;
   if(reduced_search && y!=0) {
    if(abs(yy)>16.) {
     consider(vec2(-abs(yy),yy),best,score,bestCost);
     consider(vec2(0.,yy),best,score,bestCost);
     consider(vec2(abs(yy),yy),best,score,bestCost);
    } else {
     for(int x=-2;x<=2;x++)consider(vec2(float(x)*8.,yy),best,score,bestCost);
    }
   } else {
    for(int x=-4;x<=4;x++)if(x!=0 || y!=0)consider(vec2(float(x)*8.,yy),best,score,bestCost);
   }
  }
 }
 for(int step=0;step<3;step++){
  float s=step==0?4.:step==1?2.:1.;vec2 center=best;
  for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++){
   if(x==0 && y==0)continue;
   vec2 v=clamp(center+vec2(float(x),float(y))*s,vec2(-32),vec2(32));
   float c=cost(v),rank=c+length(v)*.000025;
   if(rank<score){score=rank;bestCost=c;best=v;}
  }
 }
 gl_FragColor=vec4((vec2(128.)+best*(127./32.))/255.,1.-smoothstep(.025,.10,bestCost),1.);
}
