// AMD FSR 1.0.2 adaptation; see LICENSE.txt and third_party/amd-fsr1/SOURCE.md.
attribute vec2 in_pos;
// Derive pixel positions from the quad so window surfaces and FBOs share the same orientation.
varying highp vec2 quad_uv;
void main() {
    gl_Position=vec4(in_pos,0.0,1.0);
    quad_uv=in_pos*0.5+0.5;
}
