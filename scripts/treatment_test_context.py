"""Common offscreen EGL program, texture and rendering helpers for image tests."""
from lab_detail import expand_detail
from gles_test_context import *

ASSETS = root / "app/src/main/assets/enhancement"
VERTEX = "attribute vec2 pos;varying highp vec2 tc;uniform mat4 tex_mat;void main(){gl_Position=vec4(pos,0.,1.);tc=(tex_mat*vec4(pos*.5+.5,0.,1.)).xy;}"
SAMPLER = "uniform sampler2D rgb_tex;vec4 sample(vec2 p){return texture2D(rgb_tex,p);}"
uniform_matrix = gl("glUniformMatrix4fv", None, integer, integer, C.c_ubyte, C.POINTER(C.c_float))
active_texture = gl("glActiveTexture", None, uint)
gen_fbo = gl("glGenFramebuffers", None, integer, C.POINTER(uint))
bind_fbo = gl("glBindFramebuffer", None, uint, uint)
attach_texture = gl("glFramebufferTexture2D", None, uint, uint, uint, uint, integer)
fbo_status = gl("glCheckFramebufferStatus", uint, uint)
get_error = gl("glGetError", uint)
IDENTITY = [1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.]
vertices = (C.c_float * 8)(-1,-1,1,-1,-1,1,1,1)


coords = (C.c_float * 8)(0,0,1,0,0,1,1,1)


def program(fragment, adapter=False, kind="RGB", vertex=VERTEX):
    if adapter:
        sampler = SAMPLER
        prefix = "precision highp float;varying highp vec2 tc;\n"
        if kind == "OES":
            prefix = "#extension GL_OES_EGL_image_external : require\n" + prefix
            sampler = "uniform samplerExternalOES oes_tex;vec4 sample(vec2 p){return texture2D(oes_tex,p);}"
        elif kind == "YUV":
            sampler = "uniform sampler2D y_tex,u_tex,v_tex;vec4 sample(vec2 p){float y=texture2D(y_tex,p).r,u=texture2D(u_tex,p).r-.5,v=texture2D(v_tex,p).r-.5;return vec4(y+1.4*v,y-.34*u-.71*v,y+1.77*u,1.);}"
        fragment = prefix + sampler + fragment.replace("/* ADAPTIVE_SHARPEN */", expand_detail((ASSETS / "adaptive.glsl").read_text()))
    else:
        fragment = fragment.replace("varying vec2 tc;", "varying highp vec2 tc;")
    p = create_program()
    attach_shader(p, compile_source(0x8B31, vertex));attach_shader(p, compile_source(0x8B30, fragment))
    bind_attribute(p, 0, b"pos" if vertex==VERTEX else b"in_pos")
    bind_attribute(p, 1, b"in_tc")
    link_program(p)
    status = integer();program_status(p, 0x8B82, C.byref(status))
    if not status.value:
        log = C.create_string_buffer(8192);program_log(p, len(log), None, log)
        raise AssertionError(log.value.decode())
    return p


def texture(data, w, h, half=False):
    t=uint();gen_textures(1,C.byref(t));active_texture(0x84C0);bind_texture(0x0DE1,t)
    for k,v in [(0x2801,0x2600 if half else 0x2601),(0x2800,0x2600 if half else 0x2601),(0x2802,0x812F),(0x2803,0x812F)]:tex_parameter(0x0DE1,k,v)
    pixels=(C.c_ubyte*len(data))(*data) if data is not None else None
    tex_image(0x0DE1,0,0x1908,w,h,0,0x1908,0x8D61 if half else 0x1401,pixels)
    return t.value


def framebuffer(t):
    f=uint();gen_fbo(1,C.byref(f));bind_fbo(0x8D40,f)
    attach_texture(0x8D40,0x8CE0,0x0DE1,t,0)
    assert fbo_status(0x8D40)==0x8CD5,"Half-float/reference framebuffer unavailable"
    return f.value


def draw(p, textures, w, h, params=None, target=0, matrix=IDENTITY, origin=(0,0), read=True):
    params=params or {};bind_fbo(0x8D40,target);use_program(p);viewport(origin[0],origin[1],w,h)
    uniform_matrix(uniform_location(p,b"tex_mat"),1,0,(C.c_float*16)(*matrix))
    defaults={"auto_filter":0.,"use_scene":0,"sharpness":0.,"simple_sharpness":0.,"saturation":1.,"brightness":0.,"contrast_adjust":0.,"deband":0.,"cleanup":0.,"chroma":0.,"antialias":0.,"detail":0.,"debandTaps":4.,"strength":0.}
    for name,value in (defaults|params).items():
        if isinstance(value,tuple):uniform2f(uniform_location(p,name.encode()),*value)
        elif isinstance(value,(bool,int)):uniform1i(uniform_location(p,name.encode()),value)
        else:uniform1f(uniform_location(p,name.encode()),value)
    source_w,source_h=params.get("input_w",w),params.get("input_h",h)
    for name,a,b in [("scene_x",matrix[0],matrix[1]),("scene_y",matrix[4],matrix[5]),
                     ("step_x",matrix[0]/source_w,matrix[1]/source_w),("step_y",matrix[4]/source_h,matrix[5]/source_h),
                     ("source_origin",matrix[12]+.5*(matrix[0]/source_w+matrix[4]/source_h),matrix[13]+.5*(matrix[1]/source_w+matrix[5]/source_h)),
                     ("input_size",source_w,source_h),("source_size",source_w,source_h),("frame_size",source_w,source_h),("output_size",w,h),("viewport_origin",*origin)]:
        uniform2f(uniform_location(p,name.encode()),a,b)
    half_x=.5*(abs(matrix[0])/source_w+abs(matrix[4])/source_h)
    half_y=.5*(abs(matrix[1])/source_w+abs(matrix[5])/source_h)
    uniform2f(uniform_location(p,b"bounds_min"),matrix[12]+min(0,matrix[0])+min(0,matrix[4])+half_x,
              matrix[13]+min(0,matrix[1])+min(0,matrix[5])+half_y)
    uniform2f(uniform_location(p,b"bounds_max"),matrix[12]+max(0,matrix[0])+max(0,matrix[4])-half_x,
              matrix[13]+max(0,matrix[1])+max(0,matrix[5])-half_y)
    for unit,(name,t) in enumerate(textures.items()):
        if name in ("scene_key","previous_scene"): unit=3
        target_type,handle=t if isinstance(t,tuple) else (0x0DE1,t)
        active_texture(0x84C0+unit);bind_texture(target_type,handle);uniform1i(uniform_location(p,name.encode()),unit)
    vertex_pointer(1,2,0x1406,0,0,coords);enable_attribute(1)
    vertex_pointer(0,2,0x1406,0,0,vertices);enable_attribute(0);draw_arrays(5,0,4)
    error=get_error();assert error==0,hex(error)
    if not read:
        return None
    result=(C.c_ubyte*(w*h*4))();read_pixels(*origin,w,h,0x1908,0x1401,result)
    return list(result)
