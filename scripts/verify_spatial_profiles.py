#!/usr/bin/env python3
"""Check the shipped single-pass image profiles on the software GLES renderer."""
from lab_detail import expand_detail
import math
import random
import statistics

from gles_test_context import *

ASSET = root / 'app/src/main/assets/enhancement'
TABLES = json.loads((ASSET / 'spatial-profile-weights.json').read_text())
TV_TAPS = json.loads((ASSET / 'spatial-tv-qhd.json').read_text())
SHADER = expand_detail((ASSET / 'spatial-profile.glsl').read_text())
VERTEX = ('attribute vec2 pos; uniform mat4 tex_mat; varying highp vec2 tc; '
          'varying highp vec2 profile_uv; void main(){gl_Position=vec4(pos,0.,1.); '
          'profile_uv=vec2(pos*.5+.5);tc=(tex_mat*vec4(profile_uv,0.,1.)).xy;}')
LUMA = (.2126, .7152, .0722)
WIDE_2X = ((-1.2224131, -1.5474837), (0.2005156, -2.3892561),
           (-0.6094265, 2.0360062), (0.2031930, 2.4924853))
VERTICES = (C.c_float * 8)(-1, -1, 1, -1, -1, 1, 1, 1)
FLIP = (C.c_float * 16)(1, 0, 0, 0, 0, -1, 0, 0, 0, 0, 1, 0, 0, 1, 0, 1)
matrix_uniform = gl('glUniformMatrix4fv', None, integer, integer, C.c_ubyte, C.POINTER(C.c_float))
array_uniform = gl('glUniform4fv', None, integer, integer, C.POINTER(C.c_float))
gen_fbo = gl('glGenFramebuffers', None, integer, C.POINTER(uint))
bind_fbo = gl('glBindFramebuffer', None, uint, uint)
attach_texture = gl('glFramebufferTexture2D', None, uint, uint, uint, uint, integer)
check_fbo = gl('glCheckFramebufferStatus', uint, uint)
delete_fbo = gl('glDeleteFramebuffers', None, integer, C.POINTER(uint))
delete_tex = gl('glDeleteTextures', None, integer, C.POINTER(uint))
get_error = gl('glGetError', uint)


def program(period, kind='RGB', tv_mode=0, fine_detail=False, shared=False):
    sampler = 'uniform sampler2D video; vec4 sample(vec2 uv){return texture2D(video,uv);}'
    extension = ''
    if kind == 'OES':
        extension = '#extension GL_OES_EGL_image_external : require\n'
        sampler = sampler.replace('sampler2D', 'samplerExternalOES')
    elif kind == 'YUV':
        sampler = ('uniform sampler2D y_tex,u_tex,v_tex; vec4 sample(vec2 p){'
                   'float y=texture2D(y_tex,p).r,u=texture2D(u_tex,p).r-.5,v=texture2D(v_tex,p).r-.5;'
                   'return vec4(y+1.4*v,y-.34*u-.71*v,y+1.77*u,1.);}')
    if shared:
        extension += '#define PROFILE_SHARED_CROSS 1\n'
    if fine_detail:
        extension += '#define PROFILE_FINE_DETAIL 1\n'
    fragment = f'{extension}precision highp float; varying highp vec2 tc;\n#define PROFILE_PERIOD {period}\n#define TV_QHD_MODE {tv_mode}\n{sampler}\n{SHADER}'
    result = create_program()
    attach_shader(result, compile_source(0x8B31, VERTEX))
    attach_shader(result, compile_source(0x8B30, fragment))
    bind_attribute(result, 0, b'pos')
    link_program(result)
    status = integer()
    program_status(result, 0x8B82, C.byref(status))
    if not status.value:
        message = C.create_string_buffer(4096)
        program_log(result, len(message), None, message)
        raise AssertionError(message.value.decode())
    return result


def texture(w, h, pixels=None):
    tex = uint()
    gen_textures(1, C.byref(tex))
    bind_texture(0x0DE1, tex)
    for name, value in [(0x2800, 0x2601), (0x2801, 0x2601), (0x2802, 0x812F), (0x2803, 0x812F)]:
        tex_parameter(0x0DE1, name, value)
    data = None if pixels is None else (C.c_ubyte * len(pixels)).from_buffer_copy(pixels)
    tex_image(0x0DE1, 0, 0x1908, w, h, 0, 0x1908, 0x1401, data)
    return tex.value


def draw(shader, pixels, iw, ih, ow, oh, period=0, vivid=0, tv_mode=0, strength=1, external=False, simple_sharpness=0):
    source = texture(iw, ih, pixels)
    target = texture(ow, oh)
    framebuffer = uint()
    gen_fbo(1, C.byref(framebuffer))
    bind_fbo(0x8D40, framebuffer)
    attach_texture(0x8D40, 0x8CE0, 0x0DE1, target, 0)
    assert check_fbo(0x8D40) == 0x8CD5
    use_program(shader)
    viewport(0, 0, ow, oh)

    def loc(name):
        return uniform_location(shader, name.encode())

    matrix_uniform(loc('tex_mat'), 1, 0, FLIP)
    uniform2f(loc('source_size'), iw, ih)
    uniform2f(loc('output_size'), ow, oh)
    uniform2f(loc('step_x'), 1 / iw, 0)
    uniform2f(loc('step_y'), 0, -1 / ih)
    uniform1i(loc('video'), 0)
    if tv_mode == 1 or (period and tv_mode == 0):
        weights = ([v for row in TV_TAPS for v in row] if tv_mode == 1 else
                   [v for row in TABLES[period - 2] for v in (*row, 0, 0)])
        array_uniform(loc('weights[0]'), len(weights) // 4, (C.c_float * len(weights))(*weights))
    for name, value in [('strength', strength), ('vivid', vivid), ('saturation', 1), ('simple_sharpness', simple_sharpness), ('brightness', 0), ('contrast', 1)]:
        uniform1f(loc(name), value)
    if external:
        create_image = gl('eglCreateImageKHR', ptr, ptr, ptr, uint, ptr, C.POINTER(integer))
        image = create_image(display, context, 0x30B1, ptr(source), (integer*3)(0x30BC, 0, 0x3038))
        assert image
        oes = uint()
        gen_textures(1, C.byref(oes))
        bind_texture(0x8D65, oes)
        gl('glEGLImageTargetTexture2DOES', None, uint, ptr)(0x8D65, image)
        for key, value in [(0x2800, 0x2601), (0x2801, 0x2601), (0x2802, 0x812F), (0x2803, 0x812F)]:
            tex_parameter(0x8D65, key, value)
    else:
        bind_texture(0x0DE1, source)
    vertex_pointer(0, 2, 0x1406, 0, 0, VERTICES)
    enable_attribute(0)
    draw_arrays(5, 0, 4)
    result = (C.c_ubyte * (ow * oh * 4))()
    read_pixels(0, 0, ow, oh, 0x1908, 0x1401, result)
    status = get_error()
    assert status == 0, hex(status)
    delete_fbo(1, C.byref(framebuffer))
    if external:
        delete_tex(1, C.byref(oes))
        assert gl('eglDestroyImageKHR', boolean, ptr, ptr)(display, image)
    delete_tex(2, (uint * 2)(source, target))
    raw = bytes(result)
    return b''.join(raw[y * ow * 4:(y + 1) * ow * 4] for y in range(oh - 1, -1, -1))


def axis_locations(pixel, period):
    source = (pixel + .5) * (period - 1) / period - .5
    center = math.floor(source + .501)
    if period == 3:
        phase = pixel % period
        return (center - (2. if phase == 0 else 1.5), source, center + (2. if phase == 2 else 1.5))
    return (center - 1, center, center + 1)


def bilinear_pixel(pixels, width, height, x, y):
    x = max(0., min(width - 1., x))
    y = max(0., min(height - 1., y))
    sx, sy = math.floor(x), math.floor(y)
    dx, dy = x - sx, y - sy
    right, bottom = min(sx + 1, width - 1), min(sy + 1, height - 1)
    tl, tr = 4 * (sy * width + sx), 4 * (sy * width + right)
    bl, br = 4 * (bottom * width + sx), 4 * (bottom * width + right)
    return [
        (pixels[tl + channel] * (1. - dx) + pixels[tr + channel] * dx) * (1. - dy)
        + (pixels[bl + channel] * (1. - dx) + pixels[br + channel] * dx) * dy
        for channel in range(3)
    ]


def expected_pixel(pixels, iw, ih, x, y, period):
    xs, ys = axis_locations(x, period), axis_locations(y, period)
    sample_points = [(sx, sy) for sy in ys for sx in xs]
    if period == 2:
        ox, oy = xs[1], ys[1]
        dx, dy = 1 - 2 * (x % 2), 1 - 2 * (y % 2)
        for i, (offset_x, offset_y) in zip((0, 2, 6, 8), WIDE_2X):
            sample_points[i] = (ox + dx * offset_x, oy + dy * offset_y)
    weights = TABLES[period - 2][(y % period) * period + x % period]
    out = [0., 0., 0.]
    for i, (sx, sy) in enumerate(sample_points):
        color = bilinear_pixel(pixels, iw, ih, sx, sy)
        luma = sum(a * b for a, b in zip(color, LUMA))
        weight_y, weight_c = weights[2 * i:2 * i + 2]
        for channel in range(3):
            out[channel] += weight_c * color[channel] + luma * (weight_y - weight_c)
    return [round(max(0., min(255., channel))) for channel in out]


def verify_fine_detail(reference, oes_available):
    fine = program(0, fine_detail=True)
    program(0, 'YUV', fine_detail=True)
    if oes_available:
        external = program(0, 'OES', fine_detail=True)
    width, height = 48, 32
    rng = random.Random(84)

    def gray(level):
        return (level, level, level)

    def pattern(pixel):
        return bytes(c for y in range(height) for x in range(width) for c in (*pixel(x, y), 255))

    strokes = pattern(lambda x, y: (129, 119, 105) if x % 8 == 4 else (97, 87, 73))
    texture = pattern(lambda x, y: gray(128 + 10 * (-1)**(x+y)))
    protected = [
        pattern(lambda x, y: gray(235 if x % 9 == 3 or y % 17 == 9 else 12)),
        pattern(lambda x, y: gray(28 if x < width//2 else 212)),
        pattern(lambda x, y: (255, 0, 0) if x % 8 == 4 else (0, 0, 255)),
        pattern(lambda x, y: (69, 102, 176)),
        pattern(lambda x, y: gray(128 + rng.randint(-3, 3))),
    ]
    noise = pattern(lambda x, y: gray(128 + rng.randint(-6, 6)))
    for vivid in (0, 1):
        def render(shader, image, **options):
            return draw(shader, image, width, height, width, height, vivid=vivid, **options)

        before, after = (render(shader, strokes) for shader in (reference, fine))
        assert 1 <= after[16] - before[16] <= 3
        if vivid:
            assert after[16] - after[18] > before[16] - before[18]
        assert render(fine, strokes, strength=0) == strokes
        if oes_available:
            assert render(external, strokes, external=True) == after
        assert statistics.pstdev(render(fine, texture)[::4]) > statistics.pstdev(render(reference, texture)[::4])
        for image in protected:
            assert render(fine, image) == render(reference, image)
        a, b = render(reference, noise), render(fine, noise)
        assert max(abs(x-y) for x, y in zip(a, b)) <= 1


if __name__ == '__main__':
    adaptive = program(0)
    oes_available = b'GL_OES_EGL_image_external ' in (get_string(0x1F03) or b'') + b' '
    verify_fine_detail(adaptive, oes_available)
    w, h = 24, 18
    pixels = bytes(value for y in range(h) for x in range(w)
                   for value in ((x * 61 + y * 19) % 256, (x * 23 + y * 71) % 256,
                                 (x * 11 + y * 8) % 256, 255))
    for period in (2, 3, 4):
        calibrated = program(period)
        program(period, 'YUV')
        if oes_available:
            program(period, 'OES')
        for weights in TABLES[period - 2]:
            assert abs(sum(weights[::2]) - 1.) < 1e-6
            assert abs(sum(weights[1::2]) - 1.) < 1e-6
        ow, oh = w * period // (period - 1), h * period // (period - 1)
        image = draw(calibrated, pixels, w, h, ow, oh, period)
        for y in range(oh):
            for x in range(ow):
                i = (y * ow + x) * 4
                expected = expected_pixel(pixels, w, h, x, y, period)
                assert max(abs(a - b) for a, b in zip(image[i:i + 3], expected)) <= 2, (period, x, y, expected, image[i:i+3])
    # Exercise all 16 phases, texture boundaries, both TV tiers and partial strength.
    assert len(TV_TAPS) == 16 and all(len(row) == 16 for row in TV_TAPS)
    for row in TV_TAPS:
        assert abs(sum(row[2::4]) - 1.) < 1e-6 and abs(sum(row[3::4]) - 1.) < 1e-6
    ow, oh = w * 4 // 3, h * 4 // 3
    for mode in (1, 2):
        pid = program(4 if mode == 1 else 0, tv_mode=mode)
        program(4 if mode == 1 else 0, 'YUV', mode)
        if oes_available:
            oes_pid = program(4 if mode == 1 else 0, 'OES', mode)
            for vivid in (0, 1):
                rgb = draw(pid, pixels, w, h, ow, oh, 4, vivid, mode, strength=.5)
                external = draw(oes_pid, pixels, w, h, ow, oh, 4, vivid, mode, strength=.5, external=True)
                assert rgb == external
        for strength in (0., .5, 1.):
            image = draw(pid, pixels, w, h, ow, oh, 4, tv_mode=mode, strength=strength)
            for y in range(oh):
                for x in range(ow):
                    sx, sy = (x + .5) * .75 - .5, (y + .5) * .75 - .5
                    base = bilinear_pixel(pixels, w, h, sx, sy)
                    if mode == 1:
                        row = TV_TAPS[(y % 4) * 4 + x % 4]
                        out = [0., 0., 0.]
                        for k in range(0, 16, 4):
                            dx, dy, wy, wc = row[k:k+4]
                            color = bilinear_pixel(pixels, w, h, sx + dx, sy + dy)
                            luma = sum(a*b for a,b in zip(color, LUMA))
                            for ch in range(3):
                                out[ch] += wc * color[ch] + (wy-wc) * luma
                        expected = [v + strength * (new-v) for v,new in zip(base, out)]
                    else:
                        def warp(s):
                            f = s - math.floor(s)
                            return s + f * (1.-f) * (2.*f-1.) * strength
                        expected = bilinear_pixel(pixels, w, h, warp(sx), warp(sy))
                    actual = image[4*(y*ow+x):4*(y*ow+x)+3]
                    # Hardware bilinear interpolation may quantize its fractional weights.
                    assert max(abs(a - min(255,max(0,b))) for a,b in zip(actual,expected)) < 5, (mode,x,y,actual,expected)
        patch = bytes((75, 115, 155, 255)) * (w * h)
        plain = draw(pid, patch, w, h, ow, oh, 4, tv_mode=mode)
        vivid = draw(pid, patch, w, h, ow, oh, 4, vivid=1, tv_mode=mode)
        assert plain == patch[:4] * (ow*oh) and vivid[2]-vivid[0] > plain[2]-plain[0]
    patch = bytes((75, 115, 155, 255)) * (w * h)
    original = draw(adaptive, patch, w, h, 35, 27)
    enhanced = draw(adaptive, patch, w, h, 35, 27, vivid=1)
    assert original[:4] == patch[:4]
    assert enhanced[2] - enhanced[0] > original[2] - original[0]
    # Opt-in sharpening increases an edge without changing flat regions, in both TV tiers
    # and in the adaptive path used when the stream already fills its output buffer.
    edge = bytes(value for y in range(h) for x in range(w)
                 for value in ((100,100,100,255) if x < w//2 else (156,156,156,255)))
    # A phase-only displacement used to leave a native-resolution TV image unchanged.
    native = program(0,tv_mode=3)
    program(0,'YUV',3)
    if oes_available:
        program(0,'OES',3)
    for uniform in ('source_size','step_x','step_y','strength','simple_sharpness','vivid'):
        assert uniform_location(native,uniform.encode()) >= 0, uniform
    for ow,oh in [(w,h),(20,15),(16,12)]:
        for vivid in (0,1):
            filtered = [draw(native,edge,w,h,ow,oh,vivid=vivid,tv_mode=3,strength=level)
                        for level in (0,.5,1)]
            row = 4*ow*(oh//2)
            before,half,full = (frame[row:row+4*ow:4] for frame in filtered)
            if not vivid:
                assert before[0]==full[0] and before[-1]==full[-1]
            else:
                assert before[0]>full[0] and before[-1]<full[-1]
            assert max(abs(a-b) for a,b in zip(before,full)) >= 2, (ow,vivid,before,full)
            assert max(abs(a+b-2*c) for a,b,c in zip(before,full,half)) <= 2
    for period, mode in [(0,0),(3,0),(4,1),(0,2),(0,3)]:
        shader = program(period, tv_mode=mode)
        test_w, test_h = (36,27) if period == 3 else (32,24) if mode in (1,2) else (w,h)
        # A common sharpness setting must not hide the color profile, even at native size.
        neutral, vivid_color = (draw(shader,patch,w,h,test_w,test_h,period,v,mode,simple_sharpness=1)
                                for v in (0,1))
        assert neutral[:4] == patch[:4] and vivid_color[2]-vivid_color[0] > neutral[2]-neutral[0]
        for vivid in (0,1):
            baseline = draw(shader,edge,w,h,test_w,test_h,period,vivid,mode)
            sharpened = draw(shader,edge,w,h,test_w,test_h,period,vivid,mode,simple_sharpness=1)
            row = test_h//2*test_w*4
            extra = max(abs(a-b) for a,b in zip(baseline[row:row+test_w*4],sharpened[row:row+test_w*4]))
            assert extra >= 7, (period,mode,vivid,extra)
            assert baseline[row:row+4] == sharpened[row:row+4]
            assert baseline[row+(test_w-1)*4:row+test_w*4] == sharpened[row+(test_w-1)*4:row+test_w*4]
    # Native phone output uses five samples even with manual sharpness.
    fine = program(0,fine_detail=True)
    shared = program(0,fine_detail=True,shared=True)
    program(0,'YUV',fine_detail=True,shared=True)
    if oes_available:
        program(0,'OES',fine_detail=True,shared=True)
    point=(h//2*w+w//2)*4
    speck=bytearray((176,176,176,255)*(w*h))
    speck[point:point+3]=bytes([188]*3)
    for vivid in (0,1):
        for pixels in (edge,patch,bytes(speck)):
            for level in (0.,.5,1.):
                ref=draw(fine,pixels,w,h,w,h,vivid=vivid,simple_sharpness=level)
                actual=draw(shared,pixels,w,h,w,h,vivid=vivid,simple_sharpness=level)
                assert max(abs(a-b) for a,b in zip(actual,ref))<=1, (level,vivid)
        for shader in (shared, native):
            actual=draw(shader,bytes(speck),w,h,w,h,vivid=vivid,simple_sharpness=1.)
            assert actual[point]-actual[0]<=13, "Manual control boosted an isolated speck"
    print('Spatial profiles: GPU kernel parity, RGB/YUV shaders and bounded color finishing passed.')
