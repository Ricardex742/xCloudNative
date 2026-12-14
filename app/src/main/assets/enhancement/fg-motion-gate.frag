// Classify still frames and likely cuts using the luma thumbnails, entirely on GPU.
precision highp float;
uniform sampler2D source,history_tex;
void main(){
 float difference=0.,activeTiles=0.;
 for(int y=0;y<9;y++)for(int x=0;x<16;x++){
  vec2 p=(vec2(float(x),float(y))+.5)/vec2(16.,9.);
  float delta=abs(texture2D(history_tex,p).r-texture2D(source,p).r);
  difference+=delta;
  activeTiles+=step(3./255.,delta);
 }
 difference/=144.;
 // Slow pans in dark scenes can move several edges with very little mean
 // luma change. Require distributed changes to avoid animating codec noise.
 float slowMotion=step(12.,activeTiles)*step(.55/255.,difference);
 float moving=max(step(1./255.,difference),slowMotion)*(1.-step(45./255.,difference));
 gl_FragColor=vec4(moving,0.,0.,1.);
}
