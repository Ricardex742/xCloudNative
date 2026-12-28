#!/usr/bin/env python3
"""Validate the app FSR shaders against the pinned AMD reference in headless Mesa GLES.

This test reads pixels only in the standalone software test, never in the Android render loop.
Requires libegl1, libegl-mesa0 and libgl1-mesa-dri; no Python packages are needed.
"""
from lab_detail import expand_detail
import ctypes as C
import ctypes.util
import json
import os
import re
from pathlib import Path

os.environ.setdefault("EGL_PLATFORM", "surfaceless")
os.environ.setdefault("LIBGL_ALWAYS_SOFTWARE", "1")
os.environ.setdefault("MESA_SHADER_CACHE_DISABLE", "true")
root = Path(__file__).resolve().parent.parent
egl = C.CDLL(ctypes.util.find_library("EGL"))


def egl_function(name, result, *args):
    fn = getattr(egl, name)
    fn.restype, fn.argtypes = result, args
    return fn


ptr, integer, uint, boolean = C.c_void_p, C.c_int, C.c_uint, C.c_uint
get_display = egl_function("eglGetDisplay", ptr, ptr)
initialize = egl_function("eglInitialize", boolean, ptr, C.POINTER(integer), C.POINTER(integer))
choose_config = egl_function("eglChooseConfig", boolean, ptr, C.POINTER(integer), C.POINTER(ptr), integer, C.POINTER(integer))
bind_api = egl_function("eglBindAPI", boolean, uint)
create_surface = egl_function("eglCreatePbufferSurface", ptr, ptr, ptr, C.POINTER(integer))
create_context = egl_function("eglCreateContext", ptr, ptr, ptr, ptr, C.POINTER(integer))
make_current = egl_function("eglMakeCurrent", boolean, ptr, ptr, ptr, ptr)
get_proc = egl_function("eglGetProcAddress", ptr, C.c_char_p)
terminate = egl_function("eglTerminate", boolean, ptr)
display = get_display(None)
assert initialize(display, None, None), "Headless EGL initialization failed"
assert bind_api(0x30A0), "EGL OpenGL ES API unavailable"
attributes = (integer * 13)(0x3024, 8, 0x3023, 8, 0x3022, 8, 0x3021, 8, 0x3033, 1, 0x3040, 4, 0x3038)
config, count = ptr(), integer()
assert choose_config(display, attributes, C.byref(config), 1, C.byref(count)) and count.value, "No ES2 pbuffer configuration"
surface = create_surface(display, config, (integer * 5)(0x3057, 8, 0x3056, 8, 0x3038))
context = create_context(display, config, None, (integer * 3)(0x3098, 3, 0x3038))
assert surface and context and make_current(display, surface, surface, context), "Cannot create software ES context"


def gl(name, result, *args):
    address = get_proc(name.encode())
    assert address, f"Missing {name}"
    return C.CFUNCTYPE(result, *args)(address)


create_shader = gl("glCreateShader", uint, uint)
shader_source = gl("glShaderSource", None, uint, integer, C.POINTER(C.c_char_p), C.POINTER(integer))
compile_shader = gl("glCompileShader", None, uint)
shader_status = gl("glGetShaderiv", None, uint, uint, C.POINTER(integer))
shader_log = gl("glGetShaderInfoLog", None, uint, integer, C.POINTER(integer), ptr)
create_program = gl("glCreateProgram", uint)
attach_shader = gl("glAttachShader", None, uint, uint)
bind_attribute = gl("glBindAttribLocation", None, uint, uint, C.c_char_p)
link_program = gl("glLinkProgram", None, uint)
program_status = gl("glGetProgramiv", None, uint, uint, C.POINTER(integer))
program_log = gl("glGetProgramInfoLog", None, uint, integer, C.POINTER(integer), ptr)
use_program = gl("glUseProgram", None, uint)
uniform_location = gl("glGetUniformLocation", integer, uint, C.c_char_p)
uniform1f = gl("glUniform1f", None, integer, C.c_float)
uniform1i = gl("glUniform1i", None, integer, integer)
uniform2f = gl("glUniform2f", None, integer, C.c_float, C.c_float)
viewport = gl("glViewport", None, integer, integer, integer, integer)
gen_textures = gl("glGenTextures", None, integer, C.POINTER(uint))
bind_texture = gl("glBindTexture", None, uint, uint)
tex_parameter = gl("glTexParameteri", None, uint, uint, integer)
tex_image = gl("glTexImage2D", None, uint, integer, integer, integer, integer, integer, uint, uint, ptr)
vertex_pointer = gl("glVertexAttribPointer", None, uint, integer, uint, C.c_ubyte, integer, ptr)
enable_attribute = gl("glEnableVertexAttribArray", None, uint)
draw_arrays = gl("glDrawArrays", None, uint, integer, integer)
read_pixels = gl("glReadPixels", None, integer, integer, integer, integer, uint, uint, ptr)
get_string = gl("glGetString", C.c_char_p, uint)


def compile_source(kind, text):
    shader = create_shader(kind)
    encoded = C.c_char_p(text.encode())
    shader_source(shader, 1, C.byref(encoded), None)
    compile_shader(shader)
    status = integer()
    shader_status(shader, 0x8B81, C.byref(status))
    if not status.value:
        log = C.create_string_buffer(8192)
        shader_log(shader, len(log), None, log)
        raise AssertionError(log.value.decode())
    return shader


import hashlib
import math
import random

gen_framebuffers=gl("glGenFramebuffers",None,integer,C.POINTER(uint))
bind_framebuffer=gl("glBindFramebuffer",None,uint,uint)
framebuffer_texture=gl("glFramebufferTexture2D",None,uint,uint,uint,uint,integer)
framebuffer_status=gl("glCheckFramebufferStatus",uint,uint)
delete_textures=gl("glDeleteTextures",None,integer,C.POINTER(uint))
delete_framebuffers=gl("glDeleteFramebuffers",None,integer,C.POINTER(uint))
clear_color=gl("glClearColor",None,C.c_float,C.c_float,C.c_float,C.c_float)
clear=gl("glClear",None,uint)
uniform_matrix=gl("glUniformMatrix4fv",None,integer,integer,C.c_ubyte,C.POINTER(C.c_float))
get_error=gl("glGetError",uint)
active_texture=gl("glActiveTexture",None,uint)
assets=root/"app/src/main/assets/fsr1"
third=root/"third_party/amd-fsr1"
hashes={"ffx_fsr1.h":"93c3922362ea7fc99cbcc698ca30c98de4f8c246d1fbb0b09e015ddef38ce3a5",
        "ffx_a.h":"f60e2722fcd13989523b9164d776ab382b3692791767f3bf8bb19967f763f3fb",
        "LICENSE":"db089274ce766da70f5b7d791029c3486f9f9e27c8c79c652689603d3192e802"}
for name,digest in hashes.items():
    assert hashlib.sha256((third/name).read_bytes()).hexdigest()==digest,(name,"upstream changed")
assert (assets/"LICENSE.txt").read_bytes()==(third/"LICENSE").read_bytes()


def program(fragment,vertex=None):
    p=create_program()
    attach_shader(p,compile_source(0x8B31,vertex or (assets/"fullscreen.vert").read_text()))
    attach_shader(p,compile_source(0x8B30,fragment))
    bind_attribute(p,0,b"in_pos")
    bind_attribute(p,1,b"in_tc")
    link_program(p)
    status=integer();program_status(p,0x8B82,C.byref(status))
    if not status.value:
        log=C.create_string_buffer(8192);program_log(p,len(log),None,log)
        raise AssertionError(log.value.decode())
    return p


app_easu=program((assets/"easu.frag").read_text())
app_rcas=program(expand_detail((assets/"rcas.frag").read_text()))
reference_vertex="#version 310 es\nin vec2 in_pos; void main(){gl_Position=vec4(in_pos,0.,1.);}\n"


def reference(kind,exact):
    prefix="#version 310 es\nprecision highp float; precision highp int;\n#define A_GPU 1\n#define A_GLSL 1\n"
    prefix+=(third/"ffx_a.h").read_text()
    if exact:
        prefix+="\n#define APrxLoRcpF1(a) (1.0/max((a),1.0e-6))\n#define APrxLoRsqF1(a) inversesqrt(max((a),1.0e-6))\n#define APrxMedRcpF1(a) (1.0/max((a),1.0e-6))\n"
    prefix+="\n#define FSR_"+kind+"_F 1\n#define FSR_RCAS_DENOISE 1\n"
    # ES requires an explicit unsigned zero in these three setup assignments.
    # The vendored upstream file remains byte-for-byte unchanged.
    header=(third/"ffx_fsr1.h").read_text().replace("con3[2]=con3[3]=0;","con3[2]=con3[3]=0u;")
    header=header.replace("con[2]=0;","con[2]=0u;").replace("con[3]=0;","con[3]=0u;")
    prefix+=header
    prefix+="\nuniform sampler2D source_tex; uniform vec2 input_size; uniform vec2 output_size;\n"
    prefix+="uniform float rcas_strength; uniform float saturation; out vec4 result;\n"
    if kind=="EASU":
        prefix+="""
        AF4 FsrEasuRF(AF2 p){return textureGather(source_tex,p,0);}
        AF4 FsrEasuGF(AF2 p){return textureGather(source_tex,p,1);}
        AF4 FsrEasuBF(AF2 p){return textureGather(source_tex,p,2);}
        void main(){uvec4 a,b,c,d;FsrEasuCon(a,b,c,d,input_size.x,input_size.y,input_size.x,input_size.y,output_size.x,output_size.y);
          vec3 color;FsrEasuF(color,uvec2(gl_FragCoord.xy),a,b,c,d);result=vec4(color,1.);}
        """
    else:
        prefix+="""
        AF4 FsrRcasLoadF(ASU2 p){return texelFetch(source_tex,clamp(p,ivec2(0),ivec2(input_size)-1),0);}
        void FsrRcasInputF(inout AF1 r,inout AF1 g,inout AF1 b){}
        void main(){vec3 color;
          if(rcas_strength<=0.) color=FsrRcasLoadF(ivec2(gl_FragCoord.xy)).rgb;
          else {uvec4 c;FsrRcasCon(c,-log2(rcas_strength));FsrRcasF(color.r,color.g,color.b,uvec2(gl_FragCoord.xy),c);}
          float l=dot(color,vec3(.299,.587,.114));result=vec4(clamp(mix(vec3(l),color,saturation),0.,1.),1.);}
        """
    return program(prefix,reference_vertex)


exact_easu=reference("EASU",True)
exact_rcas=reference("RCAS",True)
stock_easu=reference("EASU",False)
stock_rcas=reference("RCAS",False)
vertices=(C.c_float*8)(-1,-1,1,-1,-1,1,1,1)
vertex_pointer(0,2,0x1406,0,0,vertices);enable_attribute(0)
texcoords=(C.c_float*8)(0,0,1,0,0,1,1,1)
vertex_pointer(1,2,0x1406,0,0,texcoords);enable_attribute(1)


def texture(w,h,data=None,linear=False):
    t=uint();gen_textures(1,C.byref(t));bind_texture(0x0DE1,t)
    for key,value in [(0x2801,0x2601 if linear else 0x2600),(0x2800,0x2601 if linear else 0x2600),(0x2802,0x812F),(0x2803,0x812F)]:
        tex_parameter(0x0DE1,key,value)
    pixels=(C.c_ubyte*len(data))(*data) if data is not None else None
    tex_image(0x0DE1,0,0x1908,w,h,0,0x1908,0x1401,pixels)
    assert get_error()==0,"Texture allocation failed"
    return t


def draw(p,source,iw,ih,ow,oh,strength=.5,saturation=1.,origin=(0,0),matrix=None,brightness=0.,contrast=0.,keep_texture=False,sample_points=None,source_target=0x0DE1,source_matrix=None,adaptive=False,simple_sharpness=0.,adaptive_amount=1.,profile_amount=0.,auto_filter=0.,dither=False,lab_residual=0.):
    x,y=origin;tw,th=(ow,oh) if keep_texture else (ow+x+2,oh+y+2)
    result=texture(tw,th)
    fbo=uint();gen_framebuffers(1,C.byref(fbo));bind_framebuffer(0x8D40,fbo)
    framebuffer_texture(0x8D40,0x8CE0,0x0DE1,result,0)
    assert framebuffer_status(0x8D40)==0x8CD5,"Incomplete render target"
    viewport(0,0,tw,th);clear_color(7/255,13/255,19/255,1);clear(0x4000)
    use_program(p);bind_texture(source_target,source)
    uniform1i(uniform_location(p,b"source_tex"),0)
    uniform1i(uniform_location(p,b"tex"),0)
    uniform1i(uniform_location(p,b"y_tex"),0)
    uniform1i(uniform_location(p,b"u_tex"),1)
    uniform1i(uniform_location(p,b"v_tex"),2)
    uniform2f(uniform_location(p,b"input_size"),iw,ih)
    uniform2f(uniform_location(p,b"output_size"),ow,oh)
    uniform2f(uniform_location(p,b"viewport_origin"),x,y)
    uniform1f(uniform_location(p,b"rcas_strength"),strength)
    uniform1i(uniform_location(p,b"finish_dither"),int(dither))
    uniform1i(uniform_location(p,b"sharpening_mode"),int(adaptive))
    uniform1f(uniform_location(p,b"adaptive_amount"),adaptive_amount if adaptive else 0.)
    uniform1f(uniform_location(p,b"simple_sharpness"),simple_sharpness)
    uniform1f(uniform_location(p,b"profile_amount"),profile_amount)
    uniform1f(uniform_location(p,b"auto_filter"),auto_filter)
    uniform1f(uniform_location(p,b"lab_residual"),lab_residual)
    if adaptive and adaptive_amount>0:
        manual=simple_sharpness/(adaptive_amount+simple_sharpness)
        uniform1f(uniform_location(p,b"manual_weight"),manual*(1.-.48*profile_amount))
    uniform1f(uniform_location(p,b"saturation"),saturation)
    uniform1f(uniform_location(p,b"brightness"),brightness)
    uniform1f(uniform_location(p,b"contrast_adjust"),contrast)
    if source_matrix is not None:
        m=source_matrix
        sx,sy=m[0]/iw,m[1]/iw;tx,ty=m[4]/ih,m[5]/ih
        uniform2f(uniform_location(p,b"source_origin"),m[12]+.5*(sx+tx),m[13]+.5*(sy+ty))
        uniform2f(uniform_location(p,b"source_step_x"),sx,sy)
        uniform2f(uniform_location(p,b"source_step_y"),tx,ty)
    if matrix is not None:uniform_matrix(uniform_location(p,b"tex_mat"),1,0,(C.c_float*16)(*matrix))
    viewport(x,y,ow,oh);draw_arrays(5,0,4)
    if keep_texture:
        pixels=[]
    elif sample_points is not None:
        pixels=[]
        for px,py in sample_points:
            pixel=(C.c_ubyte*4)();read_pixels(x+px,y+py,1,1,0x1908,0x1401,pixel)
            pixels.extend(pixel)
    else:
        pixels=(C.c_ubyte*(ow*oh*4))();read_pixels(x,y,ow,oh,0x1908,0x1401,pixels)
    assert get_error()==0,"GL draw/readback failed"
    # The padding outside the viewport must remain untouched.
    if not keep_texture:
        sentinel=(C.c_ubyte*4)();read_pixels(tw-1,th-1,1,1,0x1908,0x1401,sentinel)
        assert list(sentinel)==[7,13,19,255],list(sentinel)
    bind_framebuffer(0x8D40,0);delete_framebuffers(1,C.byref(fbo))
    if keep_texture:return result
    delete_textures(1,C.byref(result))
    return list(pixels)


def run(easu,rcas,data,iw,ih,ow,oh,strength=.5,saturation=1.,origin=(0,0)):
    source=texture(iw,ih,data)
    enlarged=draw(easu,source,iw,ih,ow,oh)
    delete_textures(1,C.byref(source))
    intermediate=texture(ow,oh,enlarged)
    result=draw(rcas,intermediate,ow,oh,ow,oh,strength,saturation,origin)
    delete_textures(1,C.byref(intermediate))
    return enlarged,result


checks=0;comparisons=[]
for flat in ([0,0,0],[255,255,255],[64,64,64],[80,140,210]):
    for strength in (0.,.5,1.):
        enlarged,result=run(app_easu,app_rcas,(flat+[255])*35,7,5,17,13,strength)
        assert all(abs(v-flat[i%4])<=1 for i,v in enumerate(result) if i%4!=3),(flat,strength)
        assert all(v==255 for v in result[3::4])
        checks+=1

rng=random.Random(31)
for iw,ih,ow,oh in [(8,6,16,12),(8,6,12,9),(7,5,17,11),(5,7,9,15)]:
    patterns={
        "noise":[rng.randrange(24,232) if i%4!=3 else 255 for i in range(iw*ih*4)],
        "diagonal":[v for y in range(ih) for x in range(iw) for v in ([220,180,60,255] if x*ih>y*iw else [35,65,185,255])],
        "gradient":[v for y in range(ih) for x in range(iw) for v in [int(30+180*x/(iw-1)),int(30+180*y/(ih-1)),120,255]],
    }
    for name,data in patterns.items():
        a,actual=run(app_easu,app_rcas,data,iw,ih,ow,oh)
        b,expected=run(exact_easu,exact_rcas,data,iw,ih,ow,oh)
        _,stock=run(stock_easu,stock_rcas,data,iw,ih,ow,oh)
        easu_error=max(abs(x-y) for x,y in zip(a,b))
        exact_error=max(abs(x-y) for x,y in zip(actual,expected))
        stock_mean=sum(abs(x-y) for x,y in zip(actual,stock))/len(actual)
        assert easu_error<=2 and exact_error<=4,(name,(iw,ih,ow,oh),easu_error,exact_error)
        comparisons.append(dict(pattern=name,input=[iw,ih],output=[ow,oh],easu_max_error=easu_error,
                                exact_max_error=exact_error,stock_mean_error=round(stock_mean,4)))
        _,shifted=run(app_easu,app_rcas,data,iw,ih,ow,oh,origin=(3,5))
        assert shifted==actual,"RCAS viewport origin was applied incorrectly"
        checks+=2

# Color transforms/rotation are resolved in RGB preparation using the original WebRTC matrix.
generated=root/"app/build/reports/dashboard"
assert (generated/"fsr1-copy.vert").exists(),"Run FsrCopyShaderTest before the GPU validation"
copy_vertex=(generated/"fsr1-copy.vert").read_text()
copy_programs={kind:program((generated/f"fsr1-copy-{kind}.frag").read_text(),copy_vertex) for kind in ("rgb","oes","yuv")}
copy_program=copy_programs["rgb"]
colors=[[40,60,180,255],[80,200,60,255],[210,90,100,255],[190,170,40,255]]
iw,ih=8,6
data=[v for y in range(ih) for x in range(iw) for v in colors[(2 if y>=ih//2 else 0)+(1 if x>=iw//2 else 0)]]
transforms=[([1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],iw,ih,[0,1,2,3]),
            ([1,0,0,0,0,-1,0,0,0,0,1,0,0,1,0,1],iw,ih,[2,3,0,1]),
            ([-1,0,0,0,0,1,0,0,0,0,1,0,1,0,0,1],iw,ih,[1,0,3,2]),
            ([0,-1,0,0,1,0,0,0,0,0,1,0,0,1,0,1],ih,iw,[2,0,3,1])]
source=texture(iw,ih,data)
for matrix,cw,ch,indices in transforms:
    copied=draw(copy_program,source,iw,ih,cw,ch,matrix=matrix)
    _,result=run(app_easu,app_rcas,copied,cw,ch,cw*2,ch*2)
    for x,y,index in [(0,0,indices[0]),(cw*2-1,0,indices[1]),(0,ch*2-1,indices[2]),(cw*2-1,ch*2-1,indices[3])]:
        pixel=result[(y*cw*2+x)*4:][:4]
        assert all(abs(a-b)<=1 for a,b in zip(pixel,colors[index])),(matrix,pixel,colors[index])
    checks+=1
delete_textures(1,C.byref(source))


# Import an actual EGLImage as an external OES texture. Merely compiling the OES
# shader would miss sampler/transform/driver mistakes in the hardware input path.
def extension(name,result,*arguments):
    address=get_proc(name.encode());assert address,f"Missing {name}"
    return C.CFUNCTYPE(result,*arguments)(address)
create_image=extension("eglCreateImageKHR",ptr,ptr,ptr,uint,ptr,C.POINTER(integer))
destroy_image=extension("eglDestroyImageKHR",boolean,ptr,ptr)
image_target=extension("glEGLImageTargetTexture2DOES",None,uint,ptr)

def external_texture(source):
    image=create_image(display,context,0x30B1,ptr(source.value),(integer*3)(0x30BC,0,0x3038))
    assert image,"Could not import RGB texture as EGLImage"
    t=uint();gen_textures(1,C.byref(t));bind_texture(0x8D65,t);image_target(0x8D65,image)
    for key,value in [(0x2801,0x2601),(0x2800,0x2601),(0x2802,0x812F),(0x2803,0x812F)]:
        tex_parameter(0x8D65,key,value)
    assert get_error()==0,"Could not sample external OES image"
    return t,image


def compare_direct(kind,source,target,data,iw,ih,cw,ch,matrix):
    global checks
    prepared=draw(copy_programs[kind],source,iw,ih,cw,ch,matrix=matrix,keep_texture=True,source_target=target)
    errors=[]
    # Rotated, mirrored, cropped, nonzero viewport origin, native RCAS and enlargement.
    for ow,oh in [(cw,ch),(cw*2,ch*2)]:
        for strength in (0.,.5,1.):
            origin=(3,5)
            if (ow,oh)==(cw,ch):
                expected=draw(app_rcas,prepared,cw,ch,ow,oh,strength=strength,origin=origin)
                actual=draw(direct_programs[kind]["rcas"],source,cw,ch,ow,oh,strength=strength,
                            origin=origin,source_target=target,source_matrix=matrix)
            else:
                enlarged=draw(app_easu,prepared,cw,ch,ow,oh,keep_texture=True)
                expected=draw(app_rcas,enlarged,ow,oh,ow,oh,strength=strength,origin=origin)
                delete_textures(1,C.byref(enlarged))
                if strength==0.:
                    assert draw(app_easu,prepared,cw,ch,ow,oh,origin=origin)==expected
                    actual=draw(direct_programs[kind]["easu"],source,cw,ch,ow,oh,origin=origin,
                                source_target=target,source_matrix=matrix)
                else:
                    enlarged=draw(direct_programs[kind]["easu"],source,cw,ch,ow,oh,keep_texture=True,
                                  source_target=target,source_matrix=matrix)
                    actual=draw(app_rcas,enlarged,ow,oh,ow,oh,strength=strength,origin=origin)
                    delete_textures(1,C.byref(enlarged))
            error=max(abs(a-b) for a,b in zip(actual,expected))
            # The removed RGBA8 preparation rounded cropped/interpolated colors;
            # direct sampling intentionally avoids that quantization, within 6/255 here.
            assert error<=6,(kind,(cw,ch,ow,oh),strength,matrix,error)
            assert all(a==255 for a in actual[3::4])
            errors.append(error);checks+=1
    delete_textures(1,C.byref(prepared))
    return max(errors)


direct_programs={}
for kind in ("rgb","oes"):
    direct_programs[kind]={}
    for stage in ("easu","rcas"):
        path=generated/f"fsr1-direct-{kind}-{stage}.frag"
        source=path.read_text()
        assert source.endswith(expand_detail((assets/f"{stage}.frag").read_text())),f"Run FsrCopyShaderTest to refresh {path.name}"
        direct_programs[kind][stage]=program(source)
# Native-grid luma RCAS must match the direct reference for all four samples
# around each pixel, including when derivatives are absent or coarse.
tv_programs={}
compact_programs={}
peak_programs={}
paused_programs={}
for kind in ("rgb","oes"):
    code=(generated/f"fsr1-tv-{kind}.frag").read_text()
    mobile=(generated/f"fsr1-mobile-{kind}.frag").read_text()
    compact=(generated/f"fsr1-compact-{kind}.frag").read_text()
    quad=(generated/f"fsr1-quad-{kind}.frag").read_text()
    assert "#define TV_QUAD 1" in quad and "#define TV_QUAD 1" not in compact
    compact_programs[kind]=[program(compact),program(quad)]
    paused_programs[kind]=program((generated/f"fsr1-paused-{kind}.frag").read_text())
    for name in ("auto_filter","manual_weight","simple_sharpness"):
        assert uniform_location(paused_programs[kind],name.encode())<0
    assert uniform_location(paused_programs[kind],b"lab_residual")>=0
    peak_programs[kind]=program((generated/f"fsr1-peak-{kind}.frag").read_text())
    for name in ("manual_weight","simple_sharpness"):
        assert uniform_location(peak_programs[kind],name.encode())<0
    for name in ("lab_residual","auto_filter","source_tex","source_origin","source_step_x","source_step_y"):
        assert uniform_location(peak_programs[kind],name.encode())>=0,(kind,name)
    for uniform in ("source_tex input_size viewport_origin rcas_strength saturation brightness contrast_adjust "
                    "lab_residual auto_filter profile_amount manual_weight adaptive_amount simple_sharpness finish_dither "
                    "source_origin source_step_x source_step_y").split():
        assert uniform_location(compact_programs[kind][0],uniform.encode())>=0,(kind,uniform)
    tv_programs[kind]=[program(shader) for shader in
        (code,mobile,code.replace("#define TV_QUAD 1",""),code.replace("dy.w == 2. * side.x","false"))]
direct_checks=[]
identity=transforms[0][0]
matrices=[(m,cw,ch) for m,cw,ch,_ in transforms]+[
    ([.75,0,0,0,0,.65,0,0,0,0,1,0,.13,.19,0,1],8,6),
    ([0,-.8,0,0,-.6,0,0,0,0,0,1,0,.8,.9,0,1],6,8)]
for pattern in ("quadrants","noise","flat-black","flat-white"):
    data=([v for y in range(6) for x in range(8) for v in colors[(2 if y>=3 else 0)+(1 if x>=4 else 0)]] if pattern=="quadrants"
          else [rng.randrange(24,232) if i%4!=3 else 255 for i in range(8*6*4)] if pattern=="noise"
          else ([0,0,0,255] if pattern=="flat-black" else [255,255,255,255])*48)
    rgb=texture(8,6,data,linear=True);oes,image=external_texture(rgb)
    for kind,source,target in [("rgb",rgb,0x0DE1),("oes",oes,0x8D65)]:
        if pattern=="noise":
            # Check the actual Full HD constants and both edges of the decoder crop.
            for matrix in (identity,[-.81,0,0,0,0,-.94,0,0,0,0,1,0,.92,.97,0,1]):
                for auto in (0.,.2,.5):
                    coords=[(x,y) for x in (0,1,239,959,960,1500,1918,1919) for y in (0,1,539,540,1078,1079)]
                    pair=[draw(shader,source,1920,1080,1920,1080,strength=1.,adaptive=True,adaptive_amount=1.,
                               simple_sharpness=1.,profile_amount=1.,auto_filter=auto,source_target=target,
                               source_matrix=matrix,sample_points=coords)
                          for shader in (compact_programs[kind][0],peak_programs[kind])]
                    assert pair[0]==pair[1],(kind,matrix,auto)
                    if auto==0.:
                        for residual in (0.,.12,.34,.72,.76):
                            paused,normal=(draw(shader,source,1920,1080,1920,1080,strength=1.,adaptive=True,
                                adaptive_amount=1.,simple_sharpness=1.,profile_amount=1.,source_target=target,
                                source_matrix=matrix,sample_points=coords,lab_residual=residual)
                                for shader in (paused_programs[kind],peak_programs[kind]))
                            assert max(abs(a-b) for a,b in zip(paused,normal))<=1,(kind,matrix,residual)
                            checks+=1
                    checks+=1
        for amount,manual,automatic in ((.01,0.,0.),(.5,.35,0.),(1.,1.,0.),(1.,1.,.2),(.75,0.,.4)):
            for matrix,cw,ch in matrices:
                args=dict(strength=2**(-2*(1-amount)),adaptive=True,adaptive_amount=amount,
                          simple_sharpness=manual,profile_amount=amount,auto_filter=automatic,
                          source_target=target,source_matrix=matrix)
                ref=draw(direct_programs[kind]["rcas"],source,cw,ch,cw,ch,**args)
                # The fused TV finish has its own bounded luma response. Verify
                # the production cross against the derivative implementation.
                fused,reused=(draw(shader,source,cw,ch,cw,ch,**args) for shader in compact_programs[kind])
                assert max(abs(a-b) for a,b in zip(fused,reused))<=1,(kind,pattern,amount,matrix)
                if pattern.startswith("flat"):
                    assert fused==ref,(kind,pattern)
                checks+=1
                for shader in tv_programs[kind]:
                    actual=draw(shader,source,cw,ch,cw,ch,**args)
                    error=max(abs(a-b) for a,b in zip(actual,ref))
                    assert error<=1,(kind,pattern,amount,manual,matrix,error)
                    checks+=1
        for matrix,cw,ch in matrices:
            error=compare_direct(kind,source,target,data,8,6,cw,ch,matrix)
            direct_checks.append(dict(kind=kind,pattern=pattern,prepared=[cw,ch],max_error=error))
    delete_textures(1,C.byref(oes));assert destroy_image(display,image);delete_textures(1,C.byref(rgb))
# A moving edge at different subpixel positions already has the right
# coverage in the intermediate pixel. Keeping just the endpoints is not enough.
for coverage in (72,112,164,196):
    levels=[28,28,28,coverage,226,226,226,226]
    data=[v for _ in range(6) for value in levels for v in (value,value,value,255)]
    rgb=texture(8,6,data,linear=True)
    oes,image=external_texture(rgb)
    for kind,source,target in (("rgb",rgb,0x0DE1),("oes",oes,0x8D65)):
        actual=draw(compact_programs[kind][0],source,8,6,8,6,strength=1.,adaptive=True,
                    simple_sharpness=1.,profile_amount=1.,auto_filter=.2,lab_residual=.72,
                    source_target=target,source_matrix=identity)
        # Keep the preset's tone curve in both draws. Isolate the effect
        # of sharpening on coverage rather than comparing graded and raw RGB.
        graded=draw(compact_programs[kind][0],source,8,6,8,6,strength=0.,profile_amount=1.,
                    source_target=target,source_matrix=identity)
        assert max(abs(a-b) for a,b in zip(actual,graded))<=1,(kind,coverage,actual[:32:4],graded[:32:4])
        checks+=1
    delete_textures(1,C.byref(oes))
    assert destroy_image(display,image)
    delete_textures(1,C.byref(rgb))

# A nontrivial native-size edge must visibly change with RCAS, without inventing detail
# in flat patches. Brightness/contrast/saturation are verified in the same direct pass.
data=[v for y in range(6) for x in range(8) for v in ([90,120,150,255] if x<4 else [150,170,210,255])]
source=texture(8,6,data)
plain=draw(direct_programs["rgb"]["rcas"],source,8,6,8,6,strength=0.,source_matrix=identity)
sharp=draw(direct_programs["rgb"]["rcas"],source,8,6,8,6,strength=1.,source_matrix=identity)
assert max(abs(a-b) for a,b in zip(plain,sharp))>=4,"Native RCAS had no effect on the edge"
simple = draw(app_rcas,source,8,6,8,6,strength=0.,simple_sharpness=1.)
for variant in (app_rcas,direct_programs["rgb"]["rcas"]):
    actual = draw(variant,source,8,6,8,6,strength=.5,adaptive=True,adaptive_amount=.5,source_matrix=identity,simple_sharpness=1.)
    adaptive_only = draw(variant,source,8,6,8,6,strength=.5,adaptive=True,adaptive_amount=.5,source_matrix=identity)
    assert actual != simple and actual != adaptive_only, "Manual sharpening replaced the FSR finish"
    assert actual[:4] == simple[:4] == plain[:4]
    assert max(abs(3*c-2*a-b) for a,b,c in zip(simple,adaptive_only,actual)) <= 3
    # The simple finish limits the whole RGB residual together. At this step
    # the 60/50/60 change gives a Rec.709 span of 52.848 codes. Derive the
    # expected outward bound independently of the sampled implementation.
    span = (.2126 * 60 + .7152 * 50 + .0722 * 60) / 255
    # Only one tap differs here, so the gradient equals the full span.
    hard = max(0., min(1., 23 * span - 1.81))
    limit = .058 * 255 * (1 - hard) + 2.8 * hard
    for column, direction in [(3, -1), (4, 1)]:
        for channel, ratio in enumerate((1., 5/6, 1.)):
            index = column*4 + channel
            expected = data[index] + direction * limit * ratio
            assert abs(simple[index]-expected) <= 1, (column, channel, simple[index], expected)
    checks += 1
for brightness,contrast,saturation in [(.1,.25,.8),(-.1,-.25,0.)]:
    expected=draw(app_rcas,source,8,6,8,6,brightness=brightness,contrast=contrast,saturation=saturation)
    actual=draw(direct_programs["rgb"]["rcas"],source,8,6,8,6,brightness=brightness,contrast=contrast,
                saturation=saturation,source_matrix=identity)
    assert max(abs(a-b) for a,b in zip(actual,expected))<=1
    checks+=1
delete_textures(1,C.byref(source));checks+=1

# Execute the actual highp WebRTC YUV adapter before EASU/RCAS too.
def plane(w,h,value):
    t=texture(w,h)
    pixels=(C.c_ubyte*(w*h))(*([value]*(w*h)))
    tex_image(0x0DE1,0,0x1909,w,h,0,0x1909,0x1401,pixels)
    return t
ytex=plane(8,6,126);utex=plane(4,3,110);vtex=plane(4,3,160)
active_texture(0x84C1);bind_texture(0x0DE1,utex)
active_texture(0x84C2);bind_texture(0x0DE1,vtex)
active_texture(0x84C0)
copied=draw(copy_programs["yuv"],ytex,8,6,8,6,matrix=transforms[0][0])
yy=126/255*1.16438;u=110/255;v=160/255
expected=[round(c*255) for c in (yy+1.59603*v-.874202,yy-.391762*u-.812968*v+.531668,yy+2.01723*u-1.08563)]
_,result=run(app_easu,app_rcas,copied,8,6,16,12)
assert all(abs(value-expected[i%4])<=2 for i,value in enumerate(result) if i%4!=3)
for t in (ytex,utex,vtex):delete_textures(1,C.byref(t))
checks+=1

# Saturation and RCAS zero strength are tested after enlargement, without a second unsharp pass.
_,gray=run(app_easu,app_rcas,[80,140,210,255]*24,6,4,12,8,saturation=0.)
assert all(abs(gray[i]-gray[i+1])<=1 and abs(gray[i]-gray[i+2])<=1 for i in range(0,len(gray),4))
checks+=1
# Color adjustments share the existing RCAS pass; the neutral FSR reference checks remain above.
source=texture(4,4,[80,140,210,255]*16)
for brightness,contrast in [(.1,0.),(0.,.25),(-.2,-.25)]:
    pixels=draw(app_rcas,source,4,4,4,4,strength=0.,brightness=brightness,contrast=contrast)
    expected=[round(max(0.,min(1.,(v/255.-.5)*(1.+contrast)+.5+brightness))*255) for v in [80,140,210]]
    assert all(abs(a-b)<=2 for a,b in zip(pixels[:3],expected)),(pixels[:3],expected)
    checks+=1
delete_textures(1,C.byref(source))
# The luma finish rejects faint variations and preserves channel differences at real edges.
for step in (1,32):
    patch=[channel for y in range(8) for x in range(8)
           for channel in (90+step*(x>=4),110+step*(x>=4),130+step*(x>=4),255)]
    source=texture(8,8,patch)
    pixels=draw(app_rcas,source,8,8,8,8,adaptive=True)
    if step==1:
        assert pixels==patch,"Low-contrast noise was sharpened"
    else:
        assert pixels!=patch,"The adaptive finish failed to enhance the edge"
        for i in range(0,len(pixels),4):
            rgb=pixels[i:i+3]
            assert abs(rgb[1]-rgb[0]-20)<=1 and abs(rgb[2]-rgb[1]-20)<=1,"Colored sharpening fringe"
            assert abs(rgb[0]-patch[i])<=6,"Sharpening halo exceeded the local bound"
    delete_textures(1,C.byref(source));checks+=1
# The app's FSR preset must separate large areas even without scaling, while retaining
# neutral colors and smooth gradations. Test the exact path with both sliders at 100%.
ramp = [v for _ in range(4) for x in range(256) for v in (x,x,x,255)]
source = texture(256,4,ramp)
for variant in (app_rcas,direct_programs["rgb"]["rcas"]):
    def native_profile(amount,manual):
        return draw(variant,source,256,4,256,4,strength=2**(-2*(1-amount)) if amount else 0.,
                    adaptive=True,adaptive_amount=amount,simple_sharpness=manual,
                    profile_amount=amount,source_matrix=identity)
    assert native_profile(0.,0.) == ramp
    for manual in (0.,1.):
        half = native_profile(.5,manual)[0:1024:4]
        pixels = native_profile(1.,manual)
        row = pixels[0:1024:4]
        assert row==pixels[1:1024:4]==pixels[2:1024:4], "FSR introduced a color cast"
        assert row[0]==0 and row[-1]==255 and all(0<=b-a<=2 for a,b in zip(row,row[1:]))
        assert row[64] <= 55 and row[192] >= 204, "Missing contrast on broad areas at native size"
        assert row[64] < half[64] < 64 and row[192] > half[192] > 192
        checks += 1
delete_textures(1,C.byref(source))
# At native size the preset can expand mid-chroma while leaving the AMD
# reference unchanged. A single gain must preserve hue and channel headroom.
for rgb in ((92,129,165), (230,26,56), (4,140,249)):
    source=texture(8,8,[*rgb,255]*64)
    for variant in (app_rcas,direct_programs["rgb"]["rcas"],compact_programs["rgb"][0]):
        def patch(amount):
            return draw(variant,source,8,8,8,8,strength=1.,adaptive=True,adaptive_amount=1.,
                        simple_sharpness=1.,profile_amount=amount,auto_filter=.2,source_matrix=identity)[:3]
        assert tuple(patch(0.))==rgb
        full=patch(1.)
        assert min(full)>0 and max(full)<255,(rgb,full)
        assert sorted(range(3),key=rgb.__getitem__)==sorted(range(3),key=full.__getitem__)
        if rgb[0]==92:
            half=patch(.5)
            assert 73<half[2]-half[0]<full[2]-full[0] and full[2]-full[0]>=82
        checks+=1
    delete_textures(1,C.byref(source))
# Profile strength and manual sharpness at maximum must not compound the
# contrast of isolated compression noise in either native or prepared RCAS.
for gray in (42,176):
    pixels=[v for y in range(8) for x in range(8)
            for v in (gray+(12 if (x,y)==(4,4) else 0),)*3+(255,)]
    source=texture(8,8,pixels)
    for variant in (app_rcas,direct_programs["rgb"]["rcas"],tv_programs["rgb"][0],compact_programs["rgb"][0]):
        out=draw(variant,source,8,8,8,8,strength=1.,adaptive=True,adaptive_amount=1.,
                 simple_sharpness=1.,profile_amount=1.,source_matrix=identity)
        assert 0 < out[4*(4*8+4)]-out[0] <= 16, "FSR amplified an isolated error"
        checks+=1
    delete_textures(1,C.byref(source))
# Slanted steps at maximum TV settings must not gain a second bright rim.
for direction in (-1,1):
    for offset in (-1,0,1):
        data=[v for y in range(16) for x in range(16)
              for v in (64+32*(x-8+direction*(y-8)>=offset),)*3+(255,)]
        source=texture(16,16,data)
        for residual in (.12,.34,.72,.76):
            out=draw(compact_programs["rgb"][0],source,16,16,16,16,strength=1.,adaptive=True,
                     simple_sharpness=1.,profile_amount=1.,lab_residual=residual,source_matrix=identity)
            row=out[8*64:9*64:4]
            assert min(out[::4])>=row[0]-2 and max(out[::4])<=row[-1]+2 and row[-1]-row[0]>=28
            checks+=1
        delete_textures(1,C.byref(source))
# Moderate steps in a compressed scene must not grow a second outline at
# the maximum profile, manual sharpness and integrated TV detail settings.
for lo in (44,112,164):
    source=texture(8,8,[v for y in range(8) for x in range(8)
                        for v in (lo+40*(x>=4),)*3+(255,)])
    for residual in (.12,.34,.72,.76):
        out=draw(compact_programs["rgb"][0],source,8,8,8,8,strength=1.,adaptive=True,
                 simple_sharpness=1.,profile_amount=1.,lab_residual=residual,source_matrix=identity)
        assert max(abs(out[3*4]-out[4]),abs(out[4*4]-out[6*4]))<=4, "FSR outlined a broad step"
        assert out[4*4]-out[3*4]>=38, "FSR blurred the transition"
        checks+=2
    delete_textures(1,C.byref(source))
# A moving stroke crossing quad boundaries should retain the same local
# contrast. Do not sharpen a weak codec step into a visible contour.
for value in (42,176):
    for delta in (6,28):
        for residual in (0.,.72,.76):
            samples=[]
            for pos in (3,4,5):
                source=texture(8,8,[v for y in range(8) for x in range(8)
                                    for v in (value+(delta if (x==pos if delta>6 else x>=pos) else 0),)*3+(255,)])
                oes,image=external_texture(source)
                out=draw(compact_programs["oes"][0],oes,8,8,8,8,strength=1.,adaptive=True,adaptive_amount=1.,
                         simple_sharpness=1.,profile_amount=1.,auto_filter=.3,lab_residual=residual,
                         source_matrix=identity,source_target=0x8D65)
                row=out[4*32:5*32:4]
                if delta==6:
                    assert row[pos-1]>=row[0]-1 and row[pos]<=row[-1]+1,row
                else:
                    assert row[pos]-row[0]>=delta,row
                samples.append(row[pos-1:pos+2])
                delete_textures(1,C.byref(oes));assert destroy_image(display,image)
                delete_textures(1,C.byref(source))
                checks+=1
            assert samples[0]==samples[1]==samples[2],samples
# Automatic EASU reuses the original footprint even if RCAS is off.
# Verify both external and RGB inputs and keep reference mode exact.
for delta in (16,112):
    pixels=[c for y in range(8) for x in range(8) for c in (100+delta*(x>=4),)*3+(255,)]
    rgb=texture(8,8,pixels,linear=True)
    oes,image=external_texture(rgb)
    reference=draw(app_easu,rgb,8,8,16,16)
    expected=draw(app_easu,rgb,8,8,16,16,auto_filter=.3)
    if delta==16:
        assert expected[7*4]>reference[7*4] and expected[8*4]<reference[8*4]
    else:
        assert expected==reference,"Automatic EASU softened a hard edge"
    for kind,handle,target in (("rgb",rgb,0x0DE1),("oes",oes,0x8D65)):
        shader=direct_programs[kind]["easu"]
        assert uniform_location(shader,b"auto_filter")>=0
        actual=draw(shader,handle,8,8,16,16,auto_filter=.3,source_target=target,source_matrix=identity)
        assert max(abs(a-b) for a,b in zip(actual,expected))<=1
        assert draw(shader,handle,8,8,16,16,source_target=target,source_matrix=identity)==reference
        if delta==16:
            stock=draw(direct_programs[kind]["rcas"],handle,8,8,8,8,strength=1.,
                       auto_filter=.3,source_target=target,source_matrix=identity)
            unfiltered=draw(direct_programs[kind]["rcas"],handle,8,8,8,8,strength=1.,
                            source_target=target,source_matrix=identity)
            assert 0 < stock[16]-stock[12] < unfiltered[16]-unfiltered[12],kind
            checks+=1
        for variant in (compact_programs[kind][0],direct_programs[kind]["rcas"]):
            out=draw(variant,handle,8,8,8,8,strength=1.,adaptive=True,adaptive_amount=1.,
                     simple_sharpness=1.,profile_amount=1.,auto_filter=.3,source_target=target,source_matrix=identity)
            guarded=draw(variant,handle,8,8,8,8,strength=1.,adaptive=True,adaptive_amount=1.,
                         simple_sharpness=1.,profile_amount=1.,auto_filter=.3,source_target=target,
                         source_matrix=identity,lab_residual=.18)
            if delta==16:
                assert max(abs(a-b) for a,b in zip(guarded,out))<=1,(kind,guarded[:32:4])
                assert out[0]<out[12]<=out[16]<out[28], (kind,out[:32:4])
            else:
                assert out[16]-out[12]>=delta,(kind,out[:32:4])
            checks+=1
        checks+=2
    delete_textures(1,C.byref(oes));assert destroy_image(display,image)
    delete_textures(1,C.byref(rgb))
# At 4:3, 3:2 and 2:1 enlargement, a faint jump between flat runs
# should be distributed across the edge without moving its midpoint.
for side,limit in ((32,9),(36,7),(48,5)):
    for sign in (-1,1):
        for axis in (0,1):
            src=texture(24,24,[c for y in range(24) for x in range(24)
                               for c in (112+sign*12*((x,y)[axis]>=12),)*3+(255,)],linear=True)
            result=draw(app_easu,src,24,24,side,side,auto_filter=.3)
            row=result[:4*side:4] if axis==0 else result[::4*side]
            mid=side//2
            assert 0<(row[mid]-row[mid-1])*sign<=limit, (side,axis,sign,row)
            assert abs(row[mid]+row[mid-1]-224-sign*12)<=1, "Shifted low-contrast transition"
            assert row[mid-2]==112 and row[mid+1]==112+sign*12, "Neighboring plateaus changed"
            checks+=3
            delete_textures(1,C.byref(src))

# Prepared post-EASU texture. The specialization keeps the five exact taps,
# calculates the manual weight once, and must work with odd viewport origins.
combined_source=(generated/"fsr1-combined.frag").read_text()
assert "#define TV_NATIVE 1" in combined_source and "#define FSR_DIRECT_INPUT" not in combined_source
assert "#define TV_QUAD" not in combined_source and "#define TV_RCAS" not in combined_source
combined=program(combined_source)
for uniform in ("source_tex input_size viewport_origin rcas_strength saturation brightness contrast_adjust "
                "lab_residual auto_filter profile_amount manual_weight adaptive_amount simple_sharpness finish_dither").split():
    assert uniform_location(combined,uniform.encode())>=0,uniform
for pattern in ("noise","bands","edges"):
    iw,ih=13,11
    if pattern=="noise":
        values=[rng.randrange(256) if i%4!=3 else 255 for i in range(iw*ih*4)]
    elif pattern=="bands":
        values=[v for y in range(ih) for x in range(iw) for v in (80+4*x,140+3*y,210-6*x,255)]
    else:
        values=[v for y in range(ih) for x in range(iw) for v in ((255,255,255) if x==y else
                (0,0,0) if x<6 else (45,90,215))+(255,)]
    base=texture(iw,ih,values)
    w,h=25,19
    prepared=draw(app_easu,base,iw,ih,w,h,auto_filter=.5,keep_texture=True)
    for adaptive in (.25,.5,.75,1.):
        for simple in (.25,.5,.75,1.):
            for graded in (False,True):
                args=dict(strength=2**(-2*(1-adaptive)),adaptive=True,adaptive_amount=adaptive,
                          simple_sharpness=simple,profile_amount=0. if graded else adaptive,
                          auto_filter=.5 if graded else 0.,origin=(3,5) if graded else (0,0),
                          brightness=.1 if graded else 0.,contrast=-.25 if graded else 0.,
                          saturation=1.25 if graded else 1.,dither=graded)
                expected=draw(app_rcas,prepared,w,h,w,h,**args)
                actual=draw(combined,prepared,w,h,w,h,**args)
                assert max(abs(a-b) for a,b in zip(expected,actual))<=1,(pattern,adaptive,simple,graded)
                checks+=1
    delete_textures(1,C.byref(base));delete_textures(1,C.byref(prepared))

# A tone pass already rendered the decoder transform to a private RGBA8 target.
# On the TV grid RCAS must sample pixel centers, including the last row/column.
# Exercise both the specialized and the regular finish on a high-contrast pattern.
pattern=bytes(channel for v in (0,255,24,188,94,220,32) for channel in (v,255-v,v//2,255))
size=1920*1080*4
graded=texture(1920,1080,(pattern*(size//len(pattern)+1))[:size])
probes=[(x,y) for y in (0,1,539,540,1078,1079) for x in (0,1,959,960,1918,1919)]
for shader in (compact_programs["rgb"][0],direct_programs["rgb"]["rcas"]):
    results=[]
    for sampling in (0x2601,0x2600):  # LINEAR, NEAREST
        bind_texture(0x0DE1,graded)
        for key in (0x2800,0x2801):
            tex_parameter(0x0DE1,key,sampling)
        results.append(draw(shader,graded,1920,1080,1920,1080,source_matrix=identity,sample_points=probes,
                            strength=1.,adaptive=True,simple_sharpness=1.))
    assert len(set(results[0][::4]))>1 and results[0]==results[1], "TV RCAS sample centers moved"
    checks+=1
# Full-frame decoder transforms may use the vertex cross. Probe all borders
# after both flips with the same OES image as the full pixel-space formula.
grid=program((generated/"fsr1-grid-oes.frag").read_text(),(generated/"fsr1-grid.vert").read_text())
paused_grid=program((generated/"fsr1-grid-paused-oes.frag").read_text(),(generated/"fsr1-grid.vert").read_text())
assert uniform_location(paused_grid,b"auto_filter")<0
assert uniform_location(paused_grid,b"lab_residual")>=0
external,grid_image=external_texture(graded)
for flip_x in (False,True):
    for flip_y in (False,True):
        matrix=list(identity)
        matrix[0],matrix[12]=(-1.,1.) if flip_x else (1.,0.)
        matrix[5],matrix[13]=(-1.,1.) if flip_y else (1.,0.)
        for auto,residual in ((.2,.72),(.5,.12),(0.,0.),(0.,.72)):
            values=[draw(shader,external,1920,1080,1920,1080,strength=1.,adaptive=True,
                         adaptive_amount=1.,simple_sharpness=1.,profile_amount=1.,auto_filter=auto,
                         lab_residual=residual,source_matrix=matrix,source_target=0x8D65,sample_points=probes)
                    for shader in (compact_programs["oes"][0],grid if auto else paused_grid)]
            assert len(set(values[0][::4]))>1 and values[0]==values[1], (flip_x,flip_y,auto,residual)
            checks+=1
delete_textures(1,C.byref(external))
assert destroy_image(display,grid_image)
# Automatic TV presentation uses the Android copy shader after a single
# source-size finish. A non-symmetric pattern catches a second Y flip,
# a half-texel offset, point sampling and reduced precision near the edges.
bind_texture(0x0DE1,graded)
for key in (0x2800,0x2801):
    tex_parameter(0x0DE1,key,0x2601)
for ow,oh in [(2560,1440),(3840,2160)]:
    points=[(x,y) for x in (0,1,ow//2-1,ow//2,ow-2,ow-1) for y in (0,1,oh//2-1,oh//2,oh-2,oh-1)]
    points.extend(((173*i)%ow,(83*i)%oh) for i in range(113))
    doubled=ow==3840
    shader=program((generated/"fsr1-double-hd.frag").read_text(),(generated/"fsr1-double-hd.vert").read_text()) if doubled else copy_program
    values=draw(shader,graded,1920,1080,ow,oh,matrix=identity,sample_points=points)
    if doubled:
        legacy=program((generated/"fsr1-double-fallback.frag").read_text(),copy_vertex)
        old=draw(legacy,graded,1920,1080,ow,oh,matrix=identity,sample_points=points)
        assert old==values, "Vertex phase changed the 2x expansion"
        window_programs=(shader,legacy)
        checks+=1
    for index,(x,y) in enumerate(points):
        # At 2x the two samples sit symmetrically at +/-3/16 of a source pixel.
        u=x//2+(1 if x%2 else -1)*3/16 if doubled else (x+.5)*1920/ow-.5
        v=y//2+(1 if y%2 else -1)*3/16 if doubled else (y+.5)*1080/oh-.5
        u=max(0.,min(1919.,u))
        v=max(0.,min(1079.,v))
        expected=sum(wx*wy*pattern[4*((i+j*1920)%7)]
                     for i,wx in ((int(u),1-(u%1)),(int(u)+1,u%1))
                     for j,wy in ((int(v),1-(v%1)),(int(v)+1,v%1)))
        assert abs(values[4*index]-expected)<=1.5,(ow,oh,x,y,expected,values[4*index])
    checks+=1

# Exercise the two distinct discard targets in TvScalePass. Reuse one
# immutable texture across alternating frames and check the actual window
# (framebuffer zero), including corners, against the previous 2x path.
def check_tv_window(graded,shader,legacy):
    triangle=program((generated/"fsr1-triangle.frag").read_text(),(generated/"fsr1-triangle.vert").read_text())
    use_program(triangle)
    uniform1i(uniform_location(triangle,b"tex"),0)
    window=create_surface(display,config,(integer*5)(0x3057,3840,0x3056,2160,0x3038))
    assert window and make_current(display,window,window,context)
    storage=gl("glTexStorage2D",None,uint,integer,uint,integer,integer)
    invalidate=gl("glInvalidateFramebuffer",None,uint,integer,C.POINTER(uint))
    destroy=egl_function("eglDestroySurface",boolean,ptr,ptr)
    color,attachment=uint(0x1800),uint(0x8CE0)
    target=uint();fbo=uint()
    gen_textures(1,C.byref(target));bind_texture(0x0DE1,target)
    for key,value in [(0x2801,0x2601),(0x2800,0x2601),(0x2802,0x812F),(0x2803,0x812F)]:
        tex_parameter(0x0DE1,key,value)
    storage(0x0DE1,1,0x8058,1920,1080)
    gen_framebuffers(1,C.byref(fbo));bind_framebuffer(0x8D40,fbo)
    framebuffer_texture(0x8D40,0x8CE0,0x0DE1,target,0)
    assert framebuffer_status(0x8D40)==0x8CD5
    def blit(p,t,w,h):
        use_program(p);bind_texture(0x0DE1,t)
        uniform1i(uniform_location(p,b"tex"),0)
        uniform_matrix(uniform_location(p,b"tex_mat"),1,0,(C.c_float*16)(*identity))
        viewport(0,0,w,h);draw_arrays(5,0,4)
    bind_framebuffer(0x8D40,0)
    black=texture(1,1,bytes([0,0,0,255]),linear=True)
    for source in (graded,black,graded):
        clear_color(1.,0.,1.,1.);clear(0x4000)
        invalidate(0x8D40,1,C.byref(color))
        bind_framebuffer(0x8D40,fbo)
        invalidate(0x8D40,1,C.byref(attachment))
        blit(copy_program,source,1920,1080)
        bind_framebuffer(0x8D40,0)
        invalidate(0x8D40,1,C.byref(color))
        blit(shader,target,3840,2160)
        frame=(C.c_ubyte*(4*3840*2160))()
        read_pixels(0,0,3840,2160,0x1908,0x1401,frame)
        assert get_error()==0
        blit(legacy,source,3840,2160)
        reference=(C.c_ubyte*len(frame))()
        read_pixels(0,0,3840,2160,0x1908,0x1401,reference)
        assert get_error()==0 and bytes(frame)==bytes(reference), "TV window reload or stale 4K frame"
        # No attribute pointers, matrix or interpolated coordinates in
        # the GLES3 presenter. Poison the window to catch uncovered pixels.
        clear_color(1.,0.,1.,1.);clear(0x4000)
        use_program(triangle);bind_texture(0x0DE1,target)
        draw_arrays(4,0,3)
        read_pixels(0,0,3840,2160,0x1908,0x1401,frame)
        assert get_error()==0 and bytes(frame)==bytes(reference), "UHD triangle changed 2x samples"
        if source is black:
            assert frame[0:4]==[0,0,0,255]
        else:
            assert len(set(frame[0:1024:4]))>1
    delete_textures(1,C.byref(black))
    delete_framebuffers(1,C.byref(fbo));delete_textures(1,C.byref(target))
    assert make_current(display,surface,surface,context) and destroy(display,window)

check_tv_window(graded,*window_programs)
checks+=3
delete_textures(1,C.byref(graded))

# Full-size targets: keep EASU output on the GPU and probe pixels after RCAS.
# Small-pattern tests above compare the kernel to AMD; these also check real 1440p/4K allocation.
full_resolution=[]
source=texture(1920,1080,bytes([80,140,210,255])*(1920*1080))
oes,image=external_texture(source)
for ow,oh in [(2560,1440),(3840,2160)]:
    enlarged=draw(app_easu,source,1920,1080,ow,oh,keep_texture=True)
    points=[(0,0),(ow-1,0),(0,oh-1),(ow-1,oh-1),(ow//2,oh//2)]
    pixels=draw(app_rcas,enlarged,ow,oh,ow,oh,sample_points=points)
    assert all(abs(value-[80,140,210,255][i%4])<=1 for i,value in enumerate(pixels)),(ow,oh,pixels)
    delete_textures(1,C.byref(enlarged))
    for kind,source_texture,target in [("rgb",source,0x0DE1),("oes",oes,0x8D65)]:
        enlarged=draw(direct_programs[kind]["easu"],source_texture,1920,1080,ow,oh,keep_texture=True,
                      source_target=target,source_matrix=identity)
        actual=draw(app_rcas,enlarged,ow,oh,ow,oh,sample_points=points)
        assert actual==pixels,(kind,ow,oh,actual,pixels)
        delete_textures(1,C.byref(enlarged));checks+=1
    full_resolution.append(dict(input=[1920,1080],output=[ow,oh],probed_pixels=len(points),paths=["prepared","direct-rgb","direct-oes"]))
    checks+=1
delete_textures(1,C.byref(oes));assert destroy_image(display,image)
delete_textures(1,C.byref(source))

# A constant frame cannot distinguish reversed rows. Exercise the real OES
# texture and both final passes with an asymmetric grid at the QHD window size.
# Check all four corners, the center seam, and an offset viewport as well.
rows=bytes(channel for y in range(1080) for x in range(2)
           for channel in (30+170*x, 25+200*y//1080, 180-120*x, 255))
source=texture(1920,1080,b"".join(rows[i:i+4]*960 for i in range(0,len(rows),4)))
oes,image=external_texture(source)
enlarged=draw(direct_programs["oes"]["easu"],oes,1920,1080,2560,1440,keep_texture=True,
              source_target=0x8D65,source_matrix=identity)
points=[(x,y) for y in (0,1,212,719,720,1031,1438,1439) for x in (0,1279,1280,2559)]
for name,regular,amount in [("rcas",app_rcas,0.),("combined",combined,1.)]:
    flipped=program((generated/f"fsr1-window-{name}.frag").read_text())
    args=dict(origin=(3,5),adaptive=True,adaptive_amount=.5,simple_sharpness=amount)
    normal=draw(regular,enlarged,2560,1440,2560,1440,sample_points=points,**args)
    assert normal[1]+180<normal[-3] and normal[0]+130<normal[-4]
    inverse=draw(flipped,enlarged,2560,1440,2560,1440,
                 sample_points=[(x,1439-y) for x,y in points],**args)
    assert max(abs(a-b) for a,b in zip(normal,inverse))<=1,(name,normal,inverse)
    checks+=1
delete_textures(1,C.byref(enlarged))
delete_textures(1,C.byref(oes));assert destroy_image(display,image)
delete_textures(1,C.byref(source))

report=dict(renderer=get_string(0x1F01).decode(),version=get_string(0x1F02).decode(),checks=checks,
            upstream_commit="a21ffb8f6c13233ba336352bdff293894c706575",comparisons=comparisons,full_resolution=full_resolution,direct_comparisons=direct_checks,
            note="Readback is test-only. Software timings do not measure Android GPU or streaming latency.")
output=root/"app/build/reports/dashboard";output.mkdir(parents=True,exist_ok=True)
(output/"fsr1-validation.json").write_text(json.dumps(report,indent=2)+"\n")
summary=f"{report['version']} / {report['renderer']}\nFSR EASU/RCAS, direct OES/RGB variants and actual WebRTC highp OES/RGB/YUV copy shaders executed; pinned AMD stock/exact reference shaders compiled.\n{checks} pixel-output/reference/rotation/border/viewport/color checks passed, including native RCAS, actual external OES sampling and 1080p to 1440p and 4K targets.\n"
(output/"fsr1-validation.txt").write_text(summary)
print(summary,end="")
make_current(display,None,None,None);terminate(display)
