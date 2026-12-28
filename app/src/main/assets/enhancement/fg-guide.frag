// Packed luma probes per descriptor. Bilinear filtering translates them
// together. Keep offsets in source pixels even on the compact working tier.
precision highp float;
varying vec2 tc;
uniform sampler2D source;
uniform vec2 frame_size,grid;
float probe(vec2 offset){
 return dot(texture2D(source,tc+offset/frame_size).rgb,vec3(.299,.587,.114));
}
void main(){
 vec2 top=vec2(probe(vec2(-3.,-3.)),probe(vec2(3.,-3.)));
 // On the compact tier the two lower samples are only a few working
 // pixels apart. Use a triangular pattern. Keep alpha constant on both
 // frames so it cannot bias the difference or depend on thermal state.
 if(grid.x<=32.)gl_FragColor=vec4(top,probe(vec2(0.,3.)),1.);
 else gl_FragColor=vec4(top,probe(vec2(-3.,3.)),probe(vec2(3.,3.)));
}
