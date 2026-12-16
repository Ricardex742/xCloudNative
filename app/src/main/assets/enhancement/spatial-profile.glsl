varying highp vec2 profile_uv;
uniform vec2 source_size;
uniform vec2 output_size;
uniform vec2 step_x;
uniform vec2 step_y;
uniform float strength;
uniform float simple_sharpness;
uniform float vivid;
uniform float saturation;
uniform float brightness;
uniform float contrast;

/* LAB_DETAIL */
const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

vec3 atPixel(vec2 pixel, vec2 position) {
    vec2 delta = clamp(pixel, vec2(0.0), source_size - 1.0) - position;
    return sample(tc + step_x * delta.x - step_y * delta.y).rgb;
}

#if TV_QHD_MODE == 1
// One row per subpixel phase. Each tap packs its source offset and its luma/chroma weights.
uniform vec4 weights[64];

vec3 phaseColor(vec2 pixel, out float detail) {
    vec2 phase = mod(pixel, 4.0);
    int start = int(phase.y * 4.0 + phase.x) * 4;
    vec2 position = (pixel + 0.5) * 0.75 - 0.5;
    vec3 rgb = vec3(0.0);
    vec3 lumaDelta = vec3(0.0);
    for (int i = 0; i < 4; i++) {
        vec4 tap = weights[start + i];
        vec3 color = atPixel(position + tap.xy, position);
        rgb += color * tap.w;
        lumaDelta += color * (tap.z - tap.w);
    }
    vec3 restored = rgb + vec3(dot(lumaDelta, LUMA));
    detail = 0.0;
    if (vivid > 0.0) detail = dot(restored - sample(tc).rgb, LUMA);
    return restored;
}
#elif PROFILE_PERIOD > 0
uniform vec4 weights[5 * PROFILE_PERIOD * PROFILE_PERIOD];

vec3 weighted(vec3 color, vec2 kernel) {
    return color * kernel.y + vec3(dot(color, LUMA) * (kernel.x - kernel.y));
}

vec3 phaseColor(vec2 output_pixel, out float detail) {
    const float n = float(PROFILE_PERIOD);
    vec2 phase = mod(output_pixel, n);
    int start = int(phase.y * n + phase.x) * 5;
    vec2 position = (output_pixel + 0.5) * (n - 1.0) / n - 0.5;
    vec2 center = floor(position + 0.501);
    vec2 outerLow = center - 1.0;
    vec2 outerHigh = center + 1.0;
    vec2 middle = center;
#if PROFILE_PERIOD == 3
    // Place the central read at the output position. Bilinear reads widen
    // the surrounding footprint using the same number of texture samples.
    outerLow = center - 2.0 + 0.5 * step(vec2(0.5), phase);
    outerHigh = center + 1.5 + 0.5 * step(vec2(1.5), phase);
    middle = position;
#endif
    vec2 upperLeft = outerLow;
    vec2 upperRight = vec2(outerHigh.x,outerLow.y);
    vec2 lowerLeft = vec2(outerLow.x,outerHigh.y);
    vec2 lowerRight = outerHigh;
#if PROFILE_PERIOD == 2
    // At 2x, mirror the wider samples around the source pixel per phase.
    vec2 direction = 1.0 - 2.0 * phase;
    upperLeft = center + direction * vec2(-1.2224131,-1.5474837);
    upperRight = center + direction * vec2(0.2005156,-2.3892561);
    lowerLeft = center + direction * vec2(-0.6094265,2.0360062);
    lowerRight = center + direction * vec2(0.2031930,2.4924853);
#endif
    vec3 a = atPixel(upperLeft,position);
    vec3 b = atPixel(vec2(middle.x,outerLow.y),position);
    vec3 c = atPixel(upperRight,position);
    vec3 d = atPixel(vec2(outerLow.x,middle.y),position);
    vec3 e = atPixel(middle,position);
    vec3 f = atPixel(vec2(outerHigh.x,middle.y),position);
    vec3 g = atPixel(lowerLeft,position);
    vec3 h = atPixel(vec2(middle.x,outerHigh.y),position);
    vec3 i = atPixel(lowerRight,position);
    vec4 k0 = weights[start];
    vec4 k1 = weights[start + 1];
    vec4 k2 = weights[start + 2];
    vec4 k3 = weights[start + 3];
    vec2 k4 = weights[start + 4].xy;
    vec3 restored = weighted(a,k0.xy) + weighted(b,k0.zw) + weighted(c,k1.xy)
        + weighted(d,k1.zw) + weighted(e,k2.xy) + weighted(f,k2.zw)
        + weighted(g,k3.xy) + weighted(h,k3.zw) + weighted(i,k4);
    detail = dot(restored - 0.25 * (b + d + f + h), LUMA);
    return restored;
}
#endif

vec3 adaptiveColor(vec3 base, vec2 position, out float detail, out float fine, out vec3 manual) {
    manual = vec3(0.0);
#ifdef PROFILE_FINE_DETAIL
#ifdef PROFILE_SHARED_CROSS
    // At 1:1, each 0.7 tap is the linear blend of center and the adjacent
    // texel. Share the four full texels with the user's sharpness control.
    float radius = simple_sharpness > 0.0 ? 1.0 : 0.7;
#else
    const float radius = 0.7;
#endif
    // Clamp the cross once in source pixels. The unchanged axis also needs a
    // clamped center near the half-pixel border of a scaled or cropped frame.
    vec2 low = max(-position, vec2(-radius));
    vec2 high = min(source_size - 1.0 - position, vec2(radius));
    vec2 offset = clamp(vec2(0.0), low, high);
    vec2 row = tc - step_y * offset.y;
    vec2 column = tc + step_x * offset.x;
    vec3 a = sample(row + step_x * low.x).rgb;
    vec3 b = sample(row + step_x * high.x).rgb;
    vec3 c = sample(column - step_y * low.y).rgb;
    vec3 d = sample(column - step_y * high.y).rgb;
#else
    vec3 a = atPixel(position + vec2(-0.7, 0.0),position);
    vec3 b = atPixel(position + vec2( 0.7, 0.0),position);
    vec3 c = atPixel(position + vec2(0.0,-0.7),position);
    vec3 d = atPixel(position + vec2(0.0, 0.7),position);
#endif
#ifdef PROFILE_SHARED_CROSS
    if (simple_sharpness > 0.0) {
        manual = labDetail(base,a,b,c,d,simple_sharpness);
        a=mix(base,a,.7); b=mix(base,b,.7); c=mix(base,c,.7); d=mix(base,d,.7);
    }
#endif
    vec3 residual = base - 0.25 * (a+b+c+d);
    detail = dot(residual, LUMA);
    float edge = max(abs(dot(a-b,LUMA)), abs(dot(c-d,LUMA)));
    float amount = smoothstep(2.0/255.0, 15.0/255.0, edge);
    fine = 0.0;
#ifdef PROFILE_FINE_DETAIL
    // A thin stroke can have a strong center residual but similar opposing neighbors.
    // Reject small fluctuations, asymmetric steps and high-contrast HUD strokes.
    // RGB energy also catches saturated boundaries with similar luminance.
    float band = min(abs(detail) - 4.0/255.0, 24.0/255.0 - 3.5 * dot(residual,residual));
    fine = clamp((band - 0.5 * edge) * (255.0/6.0), 0.0, 1.0);
#endif
    base = autoFinish(base,base,a,b,c,d);
    return base + vec3(clamp(detail,-12.0/255.0,12.0/255.0) * (0.2 * amount + 0.20 * fine));
}

void main() {
    vec2 uv = vec2(profile_uv.x, 1.0-profile_uv.y);
    vec2 position = uv * source_size - 0.5;
    float detail;
    float fine = 0.0;
    vec3 color;
#if TV_QHD_MODE == 3
    vec3 center = sample(tc).rgb;
    vec3 w = atPixel(position - vec2(1.0,0.0),position);
    vec3 e = atPixel(position + vec2(1.0,0.0),position);
    vec3 n = atPixel(position + vec2(0.0,1.0),position);
    vec3 s = atPixel(position - vec2(0.0,1.0),position);
    vec3 residual = center - .25*(w+e+n+s);
    // Do not add the profile's own boost back onto an unsupported speck.
    float support=max(labSpan(w,e,n,s),.31*abs(dot(residual,LUMA)));
    detail = dot(residual, LUMA)*smoothstep(4./255.,16./255.,support);
    // Suppress quantization noise and limit overshoot on HUD text.
    float crisp = sign(detail) * max(abs(detail) - 1.5/255.0, 0.0);
    color = center + vec3(clamp(crisp * 0.38, -4.0/255.0, 4.0/255.0));
#elif TV_QHD_MODE == 2
    // Sharpen bilinear interpolation slightly with a bounded, subpixel coordinate shift.
    vec2 f = fract(position);
    vec2 offset = f * (1.0 - f) * (2.0 * f - 1.0) * strength;
    color = atPixel(position + offset, position);
    detail = 0.0;
#elif PROFILE_PERIOD > 0
    color = phaseColor(floor(uv*output_size), detail);
#else
    vec3 center = sample(tc).rgb;
    vec3 manual;
    color = adaptiveColor(center, position, detail, fine, manual);
#endif
    if (vivid > 0.0) {
        float y = dot(color,LUMA);
        float low = min(min(color.r,color.g),color.b);
        float high = max(max(color.r,color.g),color.b);
        float headroom = clamp(min(low,1.0-high) * (255.0/45.0),0.0,1.0);
        float tone = clamp((y-0.5)*0.045,-4.5/255.0,4.5/255.0)*headroom;
        float crisp = clamp(detail,-9.0/255.0,9.0/255.0)*0.13;
        vec3 finish = vec3(tone+crisp) + (0.085 + 0.03*fine)*headroom*(color-vec3(y));
#if TV_QHD_MODE == 1
        color += 0.92 * finish;
#elif TV_QHD_MODE == 2
        color += strength * finish;
#else
        color += finish;
#endif
    }
#if TV_QHD_MODE == 3
    color = autoFinish(mix(center,color,strength),center,w,e,n,s);
    if (simple_sharpness > 0.0) color += labDetail(center,w,e,n,s,simple_sharpness);
#else
#if TV_QHD_MODE == 0 && PROFILE_PERIOD == 0
    color = mix(center, color, strength);
#elif TV_QHD_MODE != 2
    if (strength < 1.0) color = mix(sample(tc).rgb,color,strength);
#endif
#ifdef PROFILE_SHARED_CROSS
    color = clamp(color + manual, 0.0, 1.0);
#else
    if (simple_sharpness > 0.0) {
        // Add the decoded image's local contrast in the existing scaling pass.
#if TV_QHD_MODE != 0 || PROFILE_PERIOD > 0
        vec3 center = sample(tc).rgb;
#endif
        vec3 w = atPixel(position - vec2(1.0,0.0),position);
        vec3 e = atPixel(position + vec2(1.0,0.0),position);
        vec3 n = atPixel(position + vec2(0.0,1.0),position);
        vec3 s = atPixel(position - vec2(0.0,1.0),position);
#if TV_QHD_MODE != 0 || PROFILE_PERIOD > 0
        color = autoFinish(color,center,w,e,n,s);
#endif
        color = clamp(color + labDetail(center,w,e,n,s,simple_sharpness), 0.0, 1.0);
    }
#endif
#endif
    color = mix(vec3(dot(color,LUMA)),color,saturation);
    color = (color-0.5)*contrast + 0.5 + brightness;
    gl_FragColor = vec4(clamp(color,0.0,1.0),1.0);
}
