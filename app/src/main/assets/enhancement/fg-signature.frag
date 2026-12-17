precision highp float;
varying vec2 tc;
uniform sampler2D source;
uniform vec2 frame_size;
float thumbnail(vec2 uv){
 vec2 d=.22/vec2(32.,18.);
 vec3 c=(texture2D(source,uv-d).rgb+texture2D(source,uv+d).rgb+
         texture2D(source,uv+vec2(-d.x,d.y)).rgb+texture2D(source,uv+vec2(d.x,-d.y)).rgb)*.25;
 return dot(c,vec3(.299,.587,.114));
}
void main(){
#ifdef FG_DISPLAY_LIMIT
 // Keep all 32x18 luma samples in row order. Four adjacent cells per
 // RGBA8 pixel allow one contiguous 576-byte read with no channel picks.
 vec2 p=vec2((4.*gl_FragCoord.x-1.5)/32.,tc.y);
 vec2 stepX=vec2(1./32.,0.);
 gl_FragColor=vec4(thumbnail(p),thumbnail(p+stepX),
                   thumbnail(p+2.*stepX),thumbnail(p+3.*stepX));
#else
 float y=thumbnail(tc);
 gl_FragColor=vec4(y,y,y,1.);
#endif
}
