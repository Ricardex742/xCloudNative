varying highp vec2 profile_uv;
uniform vec2 source_size;
uniform vec2 output_size;
uniform vec2 step_x;
uniform vec2 step_y;
uniform float strength;
uniform float vivid;
uniform float saturation;
uniform float brightness;
uniform float contrast;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

vec3 atPixel(vec2 pixel, vec2 position) {
    vec2 delta = clamp(pixel, vec2(0.0), source_size - 1.0) - position;
    return sample(tc + step_x * delta.x - step_y * delta.y).rgb;
}

#if PROFILE_PHASES
uniform int period;
uniform vec4 weights[80];

vec3 weighted(vec3 color, vec2 kernel) {
    return color * kernel.y + vec3(dot(color, LUMA) * (kernel.x - kernel.y));
}

vec3 phaseColor(vec2 output_pixel, out float detail) {
    float n = float(period);
    vec2 phase = mod(output_pixel, n);
    int start = int(phase.y * n + phase.x) * 5;
    vec2 position = (output_pixel + 0.5) * (n - 1.0) / n - 0.5;
    vec2 center = floor(position + 0.501);
    vec2 outerLow = center - 1.0;
    vec2 outerHigh = center + 1.0;
    vec2 middle = center;
    if (period == 3) {
        // Place the central read at the output position. Bilinear reads widen
        // the surrounding footprint using the same number of texture samples.
        outerLow = center - 2.0 + 0.5 * step(vec2(0.5), phase);
        outerHigh = center + 1.5 + 0.5 * step(vec2(1.5), phase);
        middle = position;
    }
    vec2 upperLeft = outerLow;
    vec2 upperRight = vec2(outerHigh.x,outerLow.y);
    vec2 lowerLeft = vec2(outerLow.x,outerHigh.y);
    vec2 lowerRight = outerHigh;
    if (period == 2) {
        // At 2x, mirror the wider samples around the source pixel per phase.
        vec2 direction = 1.0 - 2.0 * phase;
        upperLeft = center + direction * vec2(-1.2224131,-1.5474837);
        upperRight = center + direction * vec2(0.2005156,-2.3892561);
        lowerLeft = center + direction * vec2(-0.6094265,2.0360062);
        lowerRight = center + direction * vec2(0.2031930,2.4924853);
    }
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

vec3 adaptiveColor(vec3 base, vec2 position, out float detail) {
    vec3 a = atPixel(position + vec2(-0.7, 0.0),position);
    vec3 b = atPixel(position + vec2( 0.7, 0.0),position);
    vec3 c = atPixel(position + vec2(0.0,-0.7),position);
    vec3 d = atPixel(position + vec2(0.0, 0.7),position);
    detail = dot(base - 0.25 * (a+b+c+d), LUMA);
    float edge = max(abs(dot(a-b,LUMA)), abs(dot(c-d,LUMA)));
    float amount = smoothstep(2.0/255.0, 15.0/255.0, edge);
    return base + vec3(clamp(detail,-12.0/255.0,12.0/255.0) * (0.2 * amount));
}

void main() {
    vec2 uv = vec2(profile_uv.x, 1.0-profile_uv.y);
    float detail;
    vec3 color;
#if PROFILE_PHASES
    if (period > 0) {
        color = phaseColor(floor(uv*output_size), detail);
    } else
#endif
    {
        color = adaptiveColor(sample(tc).rgb, uv*source_size-0.5, detail);
    }
    if (vivid > 0.0) {
        float y = dot(color,LUMA);
        float low = min(min(color.r,color.g),color.b);
        float high = max(max(color.r,color.g),color.b);
        float headroom = clamp(min(low,1.0-high) * (255.0/45.0),0.0,1.0);
        float tone = clamp((y-0.5)*0.045,-4.5/255.0,4.5/255.0)*headroom;
        float crisp = clamp(detail,-9.0/255.0,9.0/255.0)*0.13;
        color += vec3(tone+crisp) + 0.085*headroom*(color-vec3(y));
    }
    if (strength < 1.0) color = mix(sample(tc).rgb,color,strength);
    color = mix(vec3(dot(color,LUMA)),color,saturation);
    color = (color-0.5)*contrast + 0.5 + brightness;
    gl_FragColor = vec4(clamp(color,0.0,1.0),1.0);
}
