#!/usr/bin/env python3
"""Check the shipped single-pass image profiles on the software GLES renderer."""
from gles_test_context import *

ASSET = root / 'app/src/main/assets/enhancement'
TABLES = json.loads((ASSET / 'spatial-profile-weights.json').read_text())
SHADER = (ASSET / 'spatial-profile.glsl').read_text()
VERTEX = ('attribute vec2 pos; uniform mat4 tex_mat; varying highp vec2 tc; '
          'varying highp vec2 profile_uv; void main(){gl_Position=vec4(pos,0.,1.); '
          'profile_uv=vec2(pos*.5+.5);tc=(tex_mat*vec4(profile_uv,0.,1.)).xy;}')
LUMA = (.2126, .7152, .0722)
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


def program(calibrated, kind='RGB'):
    sampler = 'uniform sampler2D video; vec4 sample(vec2 uv){return texture2D(video,uv);}'
    extension = ''
    if kind == 'OES':
        extension = '#extension GL_OES_EGL_image_external : require\n'
        sampler = sampler.replace('sampler2D', 'samplerExternalOES')
    elif kind == 'YUV':
        sampler = ('uniform sampler2D y_tex,u_tex,v_tex; vec4 sample(vec2 p){'
                   'float y=texture2D(y_tex,p).r,u=texture2D(u_tex,p).r-.5,v=texture2D(v_tex,p).r-.5;'
                   'return vec4(y+1.4*v,y-.34*u-.71*v,y+1.77*u,1.);}')
    fragment = f'{extension}precision highp float; varying highp vec2 tc;\n#define PROFILE_PHASES {int(calibrated)}\n{sampler}\n{SHADER}'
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


def draw(shader, pixels, iw, ih, ow, oh, period=0, vivid=0):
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
    uniform1i(loc('period'), period)
    if period:
        rows = TABLES[period - 2]
        weights = [v for row in rows for v in (*row, 0, 0)]
        array_uniform(loc('weights[0]'), len(weights) // 4, (C.c_float * len(weights))(*weights))
    for name, value in [('strength', 1), ('vivid', vivid), ('saturation', 1), ('brightness', 0), ('contrast', 1)]:
        uniform1f(loc(name), value)
    bind_texture(0x0DE1, source)
    vertex_pointer(0, 2, 0x1406, 0, 0, VERTICES)
    enable_attribute(0)
    draw_arrays(5, 0, 4)
    result = (C.c_ubyte * (ow * oh * 4))()
    read_pixels(0, 0, ow, oh, 0x1908, 0x1401, result)
    status = get_error()
    assert status == 0, hex(status)
    delete_fbo(1, C.byref(framebuffer))
    delete_tex(2, (uint * 2)(source, target))
    raw = bytes(result)
    return b''.join(raw[y * ow * 4:(y + 1) * ow * 4] for y in range(oh - 1, -1, -1))


def expected_pixel(pixels, iw, ih, x, y, period):
    ox = ((2 * x + 1) * (period - 1)) // (period * 2)
    oy = ((2 * y + 1) * (period - 1)) // (period * 2)
    weights = TABLES[period - 2][(y % period) * period + x % period]
    out = [0., 0., 0.]
    for i in range(9):
        sx = max(0, min(iw - 1, ox + i % 3 - 1))
        sy = max(0, min(ih - 1, oy + i // 3 - 1))
        index = 4 * (sy * iw + sx)
        color = pixels[index:index + 3]
        y = sum(a * b for a, b in zip(color, LUMA))
        weight_y, weight_c = weights[2 * i:2 * i + 2]
        for channel in range(3):
            out[channel] += weight_c * color[channel] + y * (weight_y - weight_c)
    return [round(max(0., min(255., channel))) for channel in out]


if __name__ == '__main__':
    calibrated, adaptive = program(True), program(False)
    program(True, 'YUV')
    if b'GL_OES_EGL_image_external ' in (get_string(0x1F03) or b'') + b' ':
        program(True, 'OES')
    w, h = 24, 18
    pixels = bytes(value for y in range(h) for x in range(w)
                   for value in ((x * 61 + y * 19) % 256, (x * 23 + y * 71) % 256,
                                 (x * 11 + y * 8) % 256, 255))
    for period in (2, 3, 4):
        ow, oh = w * period // (period - 1), h * period // (period - 1)
        image = draw(calibrated, pixels, w, h, ow, oh, period)
        for y in range(oh):
            for x in range(ow):
                i = (y * ow + x) * 4
                expected = expected_pixel(pixels, w, h, x, y, period)
                assert max(abs(a - b) for a, b in zip(image[i:i + 3], expected)) <= 2, (period, x, y, expected, image[i:i+3])
    patch = bytes((75, 115, 155, 255)) * (w * h)
    original = draw(adaptive, patch, w, h, 35, 27)
    enhanced = draw(adaptive, patch, w, h, 35, 27, vivid=1)
    assert original[:4] == patch[:4]
    assert enhanced[2] - enhanced[0] > original[2] - original[0]
    print('Spatial profiles: GPU kernel parity, RGB/YUV shaders and bounded color finishing passed.')
