// Estimate SDR scene brightness from the visible source, before grading or sharpening.
// A 1x1 target makes tc the transformed center. Ignore the outermost HUD margins.
uniform highp vec2 scene_x,scene_y;
uniform sampler2D previous_scene;
uniform float response;
#ifdef METER_COMPACT
const int count=34;
const highp float stride=21.;
#else
const int count=144;
const highp float stride=89.;
#endif
void main() {
    // R preserves the cinema key. G/B estimate shadow and highlight coverage
    // independently, so backlit shots differ from flat shots of the same mean.
    vec3 stats=vec3(0.);
    // Fibonacci lattice: each axis covers all strata exactly once.
    // Avoid sampling the same phase of passing fences or lane markings
    // in every row. Positions stay fixed across frames on the 1x1 target.
    for(int i=0;i<count;i++) {
        highp float index=float(i);
        highp vec2 offset=(vec2(index,mod(index*stride,float(count)))+.5)/float(count)-.5;
        // Leave half a texel on each side even for an eight-texel crop.
        vec3 rgb=sample(tc+.875*(scene_x*offset.x+scene_y*offset.y)).rgb;
        float luma=clamp(dot(rgb,vec3(.2126,.7152,.0722)),.04,.96);
        stats+=vec3(luma,1.-smoothstep(.07,.35,luma),smoothstep(.65,.93,luma));
    }
    stats/=float(count);
    if(response<1.) {
        vec3 old=texture2D(previous_scene,vec2(.5)).rgb;
        // Ignore very small changes, then ease into a new scene without pumping on flashes.
        vec3 delta=abs(stats-old);
        stats=mix(old,stats,response*smoothstep(vec3(.006),vec3(.03),delta));
    }
    gl_FragColor=vec4(stats,1.);
}
