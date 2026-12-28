// Suppress isolated matches without smoothing across motion boundaries.
// Premultiply displacement by confidence so bilinear interpolation cannot
// pull a valid track toward a neighboring vector we just rejected.
precision highp float;
varying vec2 tc;
uniform sampler2D source;
uniform vec2 grid;
void main(){
 vec3 c=texture2D(source,tc).xyz;
 vec2 v=(c.xy*255.-128.)*.5;
 vec2 sum=v;
 float support=1.;
 for(int i=-1;i<=1;i++)for(int j=-1;j<=1;j++){
  if(i==0 && j==0)continue;
  vec2 uv=tc+vec2(float(j),float(i))/(grid*2.);
  vec2 z=(texture2D(source,uv).xy*255.-128.)*.5;
  vec2 d=v-z;
  float weight=1./(1.+dot(d,d)*.16);
  sum+=z*weight;
  support+=weight;
 }
 float confidence=smoothstep(1.14,3.5,support)*c.z;
 float trust=clamp((confidence-.16)*3.5,0.,1.)*smoothstep(.1,.7,dot(v,v));
 gl_FragColor=vec4((vec2(128.)+sum*(2.*confidence/support))/255.,trust,confidence);
}
