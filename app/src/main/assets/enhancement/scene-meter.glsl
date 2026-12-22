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
highp vec2 coordinate(highp float index) {
    highp vec2 offset=(vec2(index,mod(index*stride,float(count)))+.5)/float(count)-.5;
    return tc+.875*(scene_x*offset.x+scene_y*offset.y);
}
vec3 coverage(vec3 rgb) {
    float luma=clamp(dot(rgb,vec3(.2126,.7152,.0722)),.04,.96);
    return vec3(luma,1.-smoothstep(.07,.35,luma),smoothstep(.65,.93,luma));
}
void main() {
    // R preserves the cinema key. G/B estimate shadow and highlight coverage
    // independently, so backlit shots differ from flat shots of the same mean.
    vec3 stats=vec3(0.);
    // Fibonacci lattice: each axis covers all strata exactly once.
    // Avoid sampling the same phase of passing fences or lane markings
    // in every row. Positions stay fixed across frames on the 1x1 target.
    #if !defined(METER_GROUPED) || defined(METER_COMPACT)
    for(int i=0;i<count;i++) stats+=coverage(sample(coordinate(float(i))).rgb);
    #else
    // Issue independent reads together and preserve the original order of
    // accumulation. The same 144 points feed the 1x1 scene history.
    for(int i=0;i<count;i+=4) {
        highp float j=float(i);
        vec3 t0=sample(coordinate(j+0.)).rgb;
        vec3 t1=sample(coordinate(j+1.)).rgb;
        vec3 t2=sample(coordinate(j+2.)).rgb;
        vec3 t3=sample(coordinate(j+3.)).rgb;
        stats+=coverage(t0);
        stats+=coverage(t1);
        stats+=coverage(t2);
        stats+=coverage(t3);
    }
    #endif
    stats/=float(count);
    if(response<1.) {
        vec3 old=texture2D(previous_scene,vec2(.5)).rgb;
        // Ignore very small changes, then ease into a new scene without pumping on flashes.
        vec3 delta=abs(stats-old);
        stats=mix(old,stats,response*smoothstep(vec3(.006),vec3(.03),delta));
    }
    gl_FragColor=vec4(stats,1.);
}
