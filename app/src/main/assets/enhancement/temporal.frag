// Original project code (MIT). Local motion search, history clipping and scene-change rejection.
precision highp float;
varying vec2 tc;
uniform sampler2D source,history_tex,motion_tex;
uniform bool use_motion;
uniform vec2 frame_size;
uniform float strength;
float Y(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
vec3 previous(vec2 p){return texture2D(history_tex,clamp(p,vec2(.5)/frame_size,1.-vec2(.5)/frame_size)).rgb;}
void main(){
 vec2 dx=vec2(1./frame_size.x,0.),dy=vec2(0.,1./frame_size.y);
 vec3 c=texture2D(source,tc).rgb,r=texture2D(source,clamp(tc+dx,0.,1.)).rgb;
 vec3 n=texture2D(source,clamp(tc+dy,0.,1.)).rgb;
 vec3 w=texture2D(source,clamp(tc-dx,0.,1.)).rgb,s=texture2D(source,clamp(tc-dy,0.,1.)).rgb;
 vec3 lo=min(c,min(min(r,n),min(w,s))),hi=max(c,max(max(r,n),max(w,s)));
 float motionConfidence=1.;
 vec2 aligned=tc;
 if(use_motion){
  vec4 motion=texture2D(motion_tex,tc);
  vec2 offset=(motion.xy*255.-vec2(128.))*(32./127.);
  aligned=tc+offset/frame_size;
  motionConfidence=motion.z;
  if(any(lessThan(aligned,vec2(.5)/frame_size))||any(greaterThan(aligned,1.-vec2(.5)/frame_size)))motionConfidence=0.;
 }
 // Share the nine history taps across all five matches. A displaced
 // candidate is checked on both sides perpendicular to its offset.
 // Opposite pans get the same evidence. A close tie favors alignment.
 vec3 mid=previous(aligned),east=previous(aligned+dx),west=previous(aligned-dx);
 vec3 north=previous(aligned+dy),south=previous(aligned-dy);
 float ne=Y(previous(aligned+dx+dy)),nw=Y(previous(aligned-dx+dy));
 float se=Y(previous(aligned+dx-dy)),sw=Y(previous(aligned-dx-dy));
 float l=Y(c),lr=Y(r),lw=Y(w),ln=Y(n),ls=Y(s);
 vec4 taps=vec4(Y(east),Y(west),Y(north),Y(south));
 vec4 match=abs(taps-l)+.35*(abs(vec4(ne,nw,ne,se)-vec4(ln,ln,lr,lr))+
                           abs(vec4(se,sw,nw,sw)-vec4(ls,ls,lw,lw)));
 float best=abs(Y(mid)-l)+.175*dot(abs(taps-vec4(lr,lw,ln,ls)),vec4(1.));
 vec3 old=mid;
 // Prefer the measured vector over a random one-pixel noise match.
 match+=vec4(.012);
 if(match.x<best){best=match.x;old=east;}
 if(match.y<best){best=match.y;old=west;}
 if(match.z<best){best=match.z;old=north;}
 if(match.w<best){best=match.w;old=south;}
 // Only reinforce the component of the history correction that the
 // current spatial neighborhood independently supports. A stationary
 // pixel and an exposure shift across a flat surface have zero prior.
 vec3 signal=(n+s+r+w)*.25-c;
 vec3 prior=clamp(signal,min(old-c,vec3(0.)),max(old-c,vec3(0.)));
 float edge=Y(hi)-Y(lo);
 float quiet=1.-smoothstep(.048,.109,edge);
 vec3 change=abs(old-c);float colorChange=max(max(change.r,change.g),change.b);
 float confidence=(1.-smoothstep(.017,.044,best))*(1.-smoothstep(.021,.058,colorChange))*motionConfidence;
 float weight=min(.35,strength)*confidence*(1.-smoothstep(.10,.30,edge));
 gl_FragColor=vec4(mix(c,clamp(old+.86*quiet*prior,lo,hi),weight),1.);
}
