// Estimate SDR scene brightness from the visible source, before grading or sharpening.
// A 1x1 target makes tc the transformed center. Ignore the outermost HUD margins.
uniform highp vec2 scene_x,scene_y;
uniform sampler2D previous_scene;
uniform float response;
void main() {
    float key=0.;
    for(int y=0;y<6;y++) for(int x=0;x<8;x++) {
        highp vec2 offset=(vec2(float(x),float(y))+.5)/vec2(8.,6.)-.5;
        vec3 rgb=sample(tc+.9*(scene_x*offset.x+scene_y*offset.y)).rgb;
        key+=clamp(dot(rgb,vec3(.2126,.7152,.0722)),.04,.96);
    }
    key/=48.;
    if(response<1.) {
        float old=texture2D(previous_scene,vec2(.5)).r;
        // Ignore very small changes, then ease into a new scene without pumping on flashes.
        float delta=abs(key-old);
        key=mix(old,key,response*smoothstep(.006,.03,delta));
    }
    gl_FragColor=vec4(key,key,key,1.);
}
