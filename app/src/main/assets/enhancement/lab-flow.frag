// Backward motion from two decoded frames on a small grid. RGBA8 stores
// signed source pixels at 1/16 precision and a local correspondence score.
precision highp float;
varying vec2 tc;
uniform sampler2D source,history_tex;
uniform vec2 frame_size;
float luminance(vec3 rgb){return dot(rgb,vec3(.2126,.7152,.0722));}
vec4 patchLuma(sampler2D tex,vec2 p){
 vec2 d=vec2(2.5,0.)/frame_size, e=vec2(0.,2.5)/frame_size;
 return vec4(luminance(texture2D(tex,p-d).rgb),luminance(texture2D(tex,p+d).rgb),
             luminance(texture2D(tex,p-e).rgb),luminance(texture2D(tex,p+e).rgb));
}
float errorAt(vec4 current,vec2 v){
 vec4 difference=abs(current-patchLuma(history_tex,tc+v/frame_size));
 return dot(difference,vec4(.25));
}
void main(){
 vec4 current=patchLuma(source,tc);
 vec2 best=vec2(0.);
 float initial=errorAt(current,best),score=initial;
 // Prefer zero displacement in flat areas. Refine the best location to
 // quarter-pixel accuracy without scanning a full search window.
 if(initial>1./255.){
  for(int level=0;level<5;level++){
   if(initial<.030 && level<2)continue;
   float radius=level==0?4.:level==1?2.:level==2?1.:level==3?.5:.25;
   for(int axis=0;axis<2;axis++){
    vec2 center=best,stepDir=axis==0?vec2(radius,0.):vec2(0.,radius);
    for(int dir=0;dir<2;dir++){
     vec2 v=center+(dir==0?stepDir:-stepDir);
     float rank=errorAt(current,v)+.0025*dot(abs(v),vec2(1.));
     if(rank<score){score=rank;best=v;}
    }
   }
  }
 }
 float confidence=(1.-smoothstep(.016,.064,score))*(1.-smoothstep(.14,.32,initial));
 // Bilinear interpolation of both moments exposes conflicting vectors
 // at object boundaries, where averaging two displacements is unreliable.
 gl_FragColor=vec4((vec2(128.)+16.*best)/255.,confidence,dot(best,best)/128.);
}
