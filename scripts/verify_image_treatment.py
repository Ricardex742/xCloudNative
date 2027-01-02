#!/usr/bin/env python3
"""Run the shipped GLES2 treatment, temporal and neural shaders on Mesa.

Pixel readback is confined to this offline test; the Android render loop never reads pixels.
"""
from treatment_test_context import *
import math
import itertools
import struct
import json
import random

checks = 0


def verify(condition, message):
    global checks
    assert condition,message
    checks+=1


spatial_source=(ASSETS/"spatial.glsl").read_text()
for kind in ("RGB","OES","YUV"):
    program(spatial_source,True,kind);checks+=1
spatial=program(spatial_source,True)
temporal=program((ASSETS/"temporal.frag").read_text())
features=[program((ASSETS/f"neural-{i}.frag").read_text()) for i in (0,1)]
neural=program((ASSETS/"neural-apply.frag").read_text())
flat=[80,100,120,255]*256;flat_tex=texture(flat,16,16)
for mode in (0,1,2):
    out=draw(spatial,{"rgb_tex":flat_tex},16,16,{"finish_image":1,"selective":1,"quantize":1,"sharpen_mode":mode,"sharpness":1.,"deband":.5,"cleanup":.5,"chroma":.75})
    verify(max(abs(a-b) for a,b in zip(out,flat))<=1,"Flat color must remain stable with sharpening/cleanup/deband")

pattern=[]
for y in range(16):
    for x in range(16):
        v=20 if x<8 else 230;pattern += [v,v,v,255]
edge_tex=texture(pattern,16,16)
for mode in (0,1,2):
    out=draw(spatial,{"rgb_tex":edge_tex},16,16,{"finish_image":1,"selective":1,"quantize":1,"sharpen_mode":mode,"sharpness":.5,"cleanup":1.,"deband":1.,"chroma":1.})
    difference=max(abs(a-b) for a,b in zip(out,pattern))
    verify(difference<=3,f"Sharpening must protect HUD edges (mode={mode}, max error={difference})")
# The lightweight preset must keep its edge response when simple sharpening is active.
for mode in (1,2):
    profile={"finish_image":1,"sharpen_mode":mode,"sharpness":.25}
    adaptive=draw(spatial,{"rgb_tex":edge_tex},16,16,profile)
    simple=draw(spatial,{"rgb_tex":edge_tex},16,16,{"finish_image":1,"sharpen_mode":0,"sharpness":1.})
    both=draw(spatial,{"rgb_tex":edge_tex},16,16,profile|{"simple_sharpness":1.})
    verify(both!=simple and both!=adaptive, "One sharpening control replaced the other")
    verify(max(abs((a+4*b)/5-c) for a,b,c in zip(adaptive,simple,both))<=1,
           "Combined sharpness must stay between both edge estimates")
# Use the real RGBA8 intermediate as the reference for both native Lab paths.
# Lab protection always compares against the raw capture, including after a grade.
def verify_native_lab():
    lab = (ASSETS / "lab-composite.frag").read_text()
    recon = "\n#define RECON_LEVEL 1\n" + (ASSETS / "reconstruction.glsl").read_text()
    restore = program(recon, True)
    direct = program("precision highp float;\n#define LAB_RESTORE 1\n" + recon + "\n" + lab)
    normal = program(lab)
    w,h=32,24
    fixture = [(3*x+5*y+v)%256 if x!=13 else 238
               for y in range(h) for x in range(w) for v in (16,44,87,0)]
    fixture[3::4]=[255]*(w*h)
    raw = texture(fixture,w,h)
    stage = texture(None,w,h)
    target = framebuffer(stage)
    uniform = {"reconstruction_strength":.35}
    draw(restore,{"rgb_tex":raw},w,h,uniform,target=target,read=False)
    for mask in (0,1,2):
        for comparison in (0,2):
            opts = uniform | {"protection":mask,"comparison":comparison}
            ref = draw(normal,{"source":raw,"processed":stage},w,h,opts)
            out = draw(direct,{"source":raw},w,h,opts)
            verify(max(abs(a-b) for a,b in zip(ref,out))<=2, "Native Lab restoration changed edges or HUD")
            if comparison==2:
                verify(all(ref[i]==out[i] for i in range(len(ref)) if i//4%w<w//2),
                       "Native restoration touched the reference half")

    # Exercise all three grades and the transition from priming to aligned history.
    grade = "\n#define SDR_TONE 1\n" + spatial_source
    finishing = program(grade, True)
    history = texture([max(0,v-1) if i%4!=3 else 255 for i,v in enumerate(fixture)],w,h)
    field = texture([128,128,255,0]*4,2,2)
    meter = texture([128,8,25,255],1,1)
    # Use an input distinct from the raw texture and the output stage.
    src = texture([min(255,v+4) for v in fixture],w,h)
    for temporal in (False,True):
        prefix = "#define LAB_TEMPORAL 1\n" if temporal else ""
        merged = program("\n" + prefix + "#define LAB_FINISH 1\n" + grade + "\n" + lab,True)
        separate = program(prefix + lab)
        for tone, dither in ((0.,0),(1.,0),(2.,0),(0.,1)):
            opts = {"cinema":tone,"tone_amount":1.,"use_scene":1,"graded_sdr":1,"comparison":0,
                    "finish_image":1,"sharpness":1.,"auto_filter":.30,"protection":1,
                    "quantize":1,"finish_dither":dither}
            draw(finishing,{"rgb_tex":src,"scene_key":meter},w,h,opts,target=target,read=False)
            for ready in range(1+int(temporal)):
                mix = {"history_tex":history,"flow_tex":field} if ready else {}
                ref = draw(separate if ready else normal,{"source":raw,"processed":stage}|mix,w,h,opts)
                textures = {"rgb_tex":src,"source":raw,"history_tex":history,"scene_key":meter,"flow_tex":field}
                out = draw(merged,textures,w,h,opts|{"history_ready":ready})
                error = max(abs(a-b) for a,b in zip(ref,out))
                verify(error<=2, f"Native Lab difference {error} (tone={tone}, dither={dither}, history={ready})")


verify_native_lab()

# True bypass and transformed input at zero sharpening.
plain=draw(spatial,{"rgb_tex":edge_tex},16,16,{"finish_image":1,"sharpen_mode":0,"quantize":0})
verify(plain==pattern,"Zero treatment must preserve all pixels")
flip=[-1.,0.,0.,0.,0.,1.,0.,0.,0.,0.,1.,0.,1.,0.,0.,1.]
out=draw(spatial,{"rgb_tex":edge_tex},16,16,{"finish_image":1,"quantize":0},matrix=flip)
verify(all(abs(out[(y*16+x)*4]-pattern[(y*16+15-x)*4])<=1 for y in range(16) for x in range(16)),"Spatial treatment must honor the decoder transform")

# The fused corrections must affect a weak codec step, but neither a flat field nor a HUD edge.
step_data = [c for y in range(16) for x in range(16) for c in ([120 if x<8 else 130]*3+[255])]
step_tex = texture(step_data,16,16)
def fused_filter(tex,level):
    return draw(spatial,{"rgb_tex":tex},16,16,{"finish_image":1,"auto_filter":level})
verify(fused_filter(flat_tex,.4)==fused_filter(flat_tex,0.),"Automatic cleanup changed flat pixels")
verify(fused_filter(edge_tex,.4)==fused_filter(edge_tex,0.),"Automatic cleanup smeared a sharp edge")
verify(fused_filter(step_tex,.4)!=fused_filter(step_tex,0.),"Automatic cleanup skipped compression steps")

# Validate the exact shader variants exported by the Java runtime's unit test.
# Disabled effects must preserve output while disappearing from the compiled variant.
for mask in range(16):
    emitted=root / "app/build/reports/treatment-shaders" / f"spatial-{mask}.glsl"
    if not emitted.exists():
        raise AssertionError("Run TreatmentShaderSpecializationTest before validating runtime variants")
    variant=program(emitted.read_text(),True)
    params={"finish_image":1,"sharpen_mode":2,"sharpness":.25,"quantize":1,"selective":1,
            "cleanup":.25 if mask&1 else 0.,"deband":.25 if mask&2 else 0.,
            "chroma":.25 if mask&4 else 0.,"antialias":.25 if mask&8 else 0.}
    for source_texture in (flat_tex,edge_tex):
        reference=draw(spatial,{"rgb_tex":source_texture},16,16,params)
        actual=draw(variant,{"rgb_tex":source_texture},16,16,params)
        verify(max(abs(a-b) for a,b in zip(reference,actual))<=1,f"Runtime spatial variant {mask} changed enabled-filter output")
    for kind in ("OES","YUV"):
        program(emitted.read_text(),True,kind);checks+=1
# Grade on the actual compact/full variants, using a full-range neutral ramp in an RGBA target.
# The 16 possible filter combinations remain available both with and without wider local contrast.
ramp=[v for x in range(256) for v in (x,x,x,255)]*4
ramp_tex=texture(ramp,256,4)
ramp_target=framebuffer(texture(None,256,4))
grade_programs=[]
for mask in (16,48,31,63,80):
    folder=root / "app/build/reports/treatment-shaders"
    if mask==80:
        # Compile the exact runtime adapter, including extension order and fallback
        # on drivers without derivatives. Only the TV tone-only variant skips taps.
        for kind in ("oes","yuv","rgb"):
            code=(folder / f"tv-{kind}.frag").read_text()
            program(code.replace("#ifdef GL_OES_standard_derivatives","#if 0"))
            grade=program(code)
            checks+=2
        verify(uniform_location(grade,b"step_x")==-1 and uniform_location(grade,b"step_y")==-1,
               "Single-sample TV grade must not request neighbor coordinates")
    else:
        code=(folder / f"spatial-{mask}.glsl").read_text()
        for kind in ("OES","YUV"):
            program(code,True,kind);checks+=1
        grade=program(code,True)
    grade_programs.append(grade)
    for cinema in (0.,1.,2.):
        settings={"finish_image":1,"cinema":cinema,"tone_amount":1.}
        pixels=draw(grade,{"rgb_tex":ramp_tex},256,4,settings,target=ramp_target)
        if mask==80:
            reference=draw(grade_programs[0],{"rgb_tex":ramp_tex},256,4,settings,target=ramp_target)
            verify(max(abs(a-b) for a,b in zip(pixels,reference))<=1,"TV must retain all SDR curves")
        values=pixels[:1024:4]
        for channel in range(3):
            row=pixels[channel:1024:4]
            verify(row[0]==0 and row[-1]==255 and all(0<=b-a<=2 for a,b in zip(row,row[1:])),
                   "Black/white endpoints, ordering or smoothness lost")
        if cinema:
            r,g,b=pixels[512:515]
            verify(r>g>b and 15<=r-b<=17,"Cinema should retain warm neutral midtones without tinting white")
            verify(all(0<=r-b<=17 for r,b in zip(values,pixels[2:1024:4])),
                   "Warm grade must fade toward both endpoints")
            # Warm middle gray should not give near-white lamps a yellow cast.
            for i in (240, 246, 250):
                white=pixels[i*4:i*4+3]
                verify(max(white)-min(white)<=2, f"Tint on neutral highlight at {i}: {white}")
            if cinema==1.:
                bright_room=values
                def luma(index):
                    r,g,b=pixels[4*index:4*index+3]
                    return .2126*r+.7152*g+.0722*b
                verify(luma(32)>35 and 192<luma(192)<205,"Bright must lift shadows and soften highlights")
            else:
                verify(all(bright_room[v]-values[v]>=8 for v in (32,64,128,192)),
                       "Dark must have deeper shadows and midtones than Bright")
                verify(bright_room[128]-values[128]>=24 and bright_room[64]-values[64]>=20,
                       "Bright and Dark must remain distinct across broad tonal regions")
        else:
            verify(pixels[0::4]==pixels[1::4]==pixels[2::4],"HDR must keep the neutral axis")
            verify(values[70]<65 and values[192]>205,"Vivid grade must increase contrast")
            verify(values[128]>=139 and values[192]>=217,"HDR must lift broad midtones and highlights")
        verify(draw(grade,{"rgb_tex":ramp_tex},256,4,settings|{"tone_amount":0.},target=ramp_target)==ramp,
               "Zero SDR strength must be a pixel-exact bypass")
        halfway=draw(grade,{"rgb_tex":ramp_tex},256,4,settings|{"tone_amount":.5},target=ramp_target)
        verify(max(abs(a+b-2*c) for a,b,c in zip(ramp,pixels,halfway))<=2,"Tone strength is nonlinear")
        actual=draw(grade,{"rgb_tex":flat_tex},16,16,settings)
        if cinema:
            verify(actual[2]>actual[1]>actual[0] and actual[2]-actual[0]>=30,
                   "Warming should keep a cool swatch visibly cool")
        else:
            verify(actual[2]-actual[0]>flat[2]-flat[0],"Moderate colors should get a selective boost")
        verify(draw(grade,{"rgb_tex":flat_tex},16,16,settings|{"finish_image":0})==actual,
               "Pre-scaler grade must match the final grade with neutral controls")
        verify(draw(grade,{"rgb_tex":edge_tex},16,16,settings)==
               draw(grade,{"rgb_tex":edge_tex},16,16,settings),"A stationary picture must not flicker")
        hud=[v for _ in range(16) for x in range(16) for v in ([205]*3+[255] if x==8 else [40]*3+[255])]
        hud_result=draw(grade,{"rgb_tex":texture(hud,16,16)},16,16,settings)
        verify(hud_result[32:36]==hud[32:36],"A thin HUD line must retain its brightness")
        if mask!=80:
            # A broad surface ending at a high-contrast step is not a reticle.
            # Its boundary must receive the same grade as the surface itself.
            for vertical in (True, False):
                for reverse in (True, False):
                    step=[v for y in range(16) for x in range(16)
                          for v in (([205]*3 if ((x if vertical else y)<8) != reverse else [40]*3)+[255])]
                    samples=draw(grade,{"rgb_tex":texture(step,16,16)},16,16,settings)
                    stride=4 if vertical else 64
                    for rim,inside in ((7,4),(8,11)):
                        verify(max(abs(samples[rim*stride+c]-samples[inside*stride+c]) for c in range(3))<=1,
                               f"A scenery edge bypassed the grade at {rim} (mode={cinema}, mask={mask})")
        primaries=[255,0,0,255,0,255,0,255,0,0,255,255,255,255,0,255]*64
        verify(draw(grade,{"rgb_tex":texture(primaries,16,16)},16,16,settings)==primaries,
               "Saturated primary colors must survive the grade")
        if mask==48:
            print("SDR",("HDR","Bright","Dark")[int(cinema)], {i:values[i] for i in (0,32,70,128,192,240,255)})
# A slightly cool surface should remain cool even while neutral grays warm up.
for cinema in (1.,2.):
    for r,g,b in ((105,116,129),(96,127,160),(120,125,138)):
        swatch=texture([r,g,b,255]*256,16,16)
        out=draw(grade_programs[0],{"rgb_tex":swatch},16,16,
                 dict(finish_image=1,tone_amount=1.,sharpness=1.,cinema=cinema))
        verify(out[2]-out[0]>=(b-r)*.65 and out[2]>out[1]>out[0],
               f"Cool surface lost its blue tint at {cinema}: {out[:3]}")
# High-chroma signage must stay distinct from a dark background without
# driving individual channels into clipping or swapping the hue order.
for color in ((230,26,56),(18,52,208),(7,196,201)):
    swatch=texture([*color,255]*256,16,16)
    for cinema in (1.,2.):
        neon=draw(grade_programs[0],{"rgb_tex":swatch},16,16,
                  dict(finish_image=1,tone_amount=1.,sharpness=1.,cinema=cinema))[:3]
        verify(0<min(neon) and max(neon)<255 and max(neon)-min(neon)>=.92*(max(color)-min(color)),
               f"Color lost on neon swatch {color} at {cinema}: {neon}")
        verify(sorted(range(3),key=color.__getitem__)==sorted(range(3),key=neon.__getitem__),
               f"Hue order changed on {color} at {cinema}: {neon}")
# Use exactly the same saturated input for each profile. A chroma guard must not
# inadvertently turn off the luminance curves, even with simple sharpening at 100%.
for color in ((244, 140, 12), (245, 18, 140), (32, 125, 242)):
    swatch = texture([*color, 255]*256,16,16)
    for grade in grade_programs[:2]:
        for finish in (0, 1):
            settings = {"finish_image":finish, "sharpness":1., "tone_amount":.75}
            vivid, film, dim = (draw(grade,{"rgb_tex":swatch},16,16,settings|{"cinema":mode})[:3]
                           for mode in (0.,1.,2.))
            if grade==grade_programs[0] and finish:
                print("Saturated SDR",color,"vivid",vivid,"cinema",film)
            verify(max(abs(a-b) for a,b in zip(vivid,film)) >= 6,
                   f"Profiles collapsed at {color}: {vivid} and {film}")
            verify(all(0 < c < 255 for c in film+dim), "Film profile clipped a saturated channel")
            verify(max(abs(a-b) for a,b in zip(film,dim))>=6,"Room modes collapsed on a saturated color")
# Compare the exact TV program pair against the original five samples, including
# the scene meter, irregular high-frequency features, borders and the decoder flip.
def verify_native_tv():
    create_image=gl("eglCreateImageKHR",ptr,ptr,ptr,uint,ptr,C.POINTER(integer))
    destroy_image=gl("eglDestroyImageKHR",boolean,ptr,ptr)
    image_target=gl("glEGLImageTargetTexture2DOES",None,uint,ptr)
    rng=random.Random(3717)
    pixels=[rng.randrange(256) if i%4!=3 else 255 for i in range(16*16*4)]
    pixels[16*8*4:16*9*4]=[255,255,255,255]*16
    rgb=texture(pixels,16,16)
    image=create_image(display,context,0x30B1,ptr(rgb),(integer*3)(0x30BC,0,0x3038))
    assert image
    oes=uint();gen_textures(1,C.byref(oes));bind_texture(0x8D65,oes);image_target(0x8D65,image)
    for k,v in [(0x2801,0x2601),(0x2800,0x2601),(0x2802,0x812F),(0x2803,0x812F)]:tex_parameter(0x8D65,k,v)
    keys=[texture(data,1,1) for data in ([40,171,19,255],[192,9,148,255])]
    # Compare the direct TV Lab against the previous RGBA8 source capture
    # for every mirror and protection mode, including borders and HUD strokes.
    lab_source="#define LAB_RESTORE 1\n#define RECON_LEVEL 1\n"+(ASSETS/"reconstruction.glsl").read_text()+"\n"+(ASSETS/"lab-composite.frag").read_text()
    restored=program("precision highp float;\n"+lab_source)
    direct=program("#extension GL_OES_EGL_image_external : require\nprecision highp float;\n#define LAB_EXTERNAL 1\n"+lab_source)
    for mx,my in itertools.product((0,1),repeat=2):
        captured=texture([pixels[4*((15-y if my else y)*16+(15-x if mx else x))+ch]
                          for y in range(16) for x in range(16) for ch in range(4)],16,16)
        use_program(direct)
        uniform2f(uniform_location(direct,b"mirror_axis"),mx,my)
        for strength,guard in itertools.product((.15,.35,1.),(0,1,2)):
            options=dict(reconstruction_strength=strength,protection=guard,comparison=0)
            expected=draw(restored,{"source":captured},16,16,options)
            actual=draw(direct,{"source":(0x8D65,oes)},16,16,options)
            verify(max(abs(a-b) for a,b in zip(expected,actual))<=1,
                   f"External lab changed pixels, mirror={mx}/{my}, guard={guard}, strength={strength}")

    # Compile the exact Android mask for source, simple, RCAS, USM and
    # mixed sharpening. Slider changes must keep the same math and taps.
    for mask in (1,2,4,8,15,31,63):
        generic=program((folder/f"spatial-{mask}.glsl").read_text(),True)
        for mode,blend in [(-1,0),(0,0),(1,0),(1,1),(2,0),(2,1)]:
            shader=program((folder/f"advanced-{mask}-{mode}-{blend}.glsl").read_text(),True)
            for amount in (.25,1.):
                params=dict(finish_image=int(mode>=0),sharpen_mode=max(mode,0),sharpness=amount,
                            simple_sharpness=amount*blend,auto_filter=.2,quantize=1,selective=1,
                            saturation=1.10,brightness=.05,contrast_adjust=-.1,cinema=1.,tone_amount=.75,
                            cleanup=amount if mask&1 else 0.,deband=amount if mask&2 else 0.,
                            chroma=amount if mask&4 else 0.,antialias=amount if mask&8 else 0.,
                            debandTaps=2. if amount<.5 else 4.)
                expected=draw(generic,{"rgb_tex":rgb},16,16,params)
                actual=draw(shader,{"rgb_tex":rgb},16,16,params)
                verify(max(abs(a-b) for a,b in zip(expected,actual))<=1,
                       f"Advanced spatial output changed, mask={mask}, mode={mode}, blend={blend}")
    plain=program((folder/"spatial-0.glsl").read_text(),True)
    for kind,source in (("rgb",rgb),("oes",(0x8D65,oes))):
        # The color pass preceding RCAS must keep the scene and HUD terms,
        # leaving the actual sharpening to the final pass.
        for mode,cinema in enumerate((0.,1.,2.),1):
            grade_only=program((folder/f"grade-{kind}-{mode}.frag").read_text(),
                               vertex=(folder/f"grade-{mode}.vert").read_text())
            for mat,key,amount in itertools.product((IDENTITY,flip),keys,(0.,.25,.5,1.)):
                params=dict(finish_image=0,use_scene=1,sharpness=amount,tone_amount=amount,cinema=cinema)
                expected=draw(grade_programs[0],{"rgb_tex":rgb,"scene_key":key},16,16,params,matrix=mat)
                actual=draw(grade_only,{"tex":source,"scene_key":key},16,16,params,matrix=mat)
                verify(max(abs(a-b) for a,b in zip(actual,expected))<=1,
                       f"Color pass before RCAS changed for {kind} cinema {cinema} strength {amount}")
        for mode in range(4):
            vertex=(folder/f"native-{mode}.vert").read_text()
            if mode:
                peak=program((folder/f"combo-{kind}-{mode}.frag").read_text(),vertex=vertex)
                aligned=program((folder/f"axis-{kind}-{mode}.frag").read_text(),
                                vertex=(folder/f"axis-{mode}.vert").read_text())
                writer=program((folder/f"table-{mode}.frag").read_text(),
                               vertex=(folder/f"table-{mode}.vert").read_text())
                lookup=program((folder/f"lookup-{kind}-{mode}.frag").read_text(),
                               vertex=(folder/f"axis-{mode}.vert").read_text())
                verify(uniform_location(lookup,b"grade_table")>=0,"UHD table was optimized away")
                table=texture(None,4096,64,half=True)
                for name in (0x2800,0x2801):
                    tex_parameter(0x0DE1,name,0x2601)
                target_table=framebuffer(table)
                paused=program((folder/f"paused-{kind}-{mode}.frag").read_text(),vertex=vertex)
                verify(uniform_location(paused,b"auto_filter")<0,"Paused cleanup still uses automatic strength")
                for name in ("sharpness","tone_amount","saturation","brightness","contrast_adjust"):
                    verify(uniform_location(peak,name.encode())<0, f"Peak preset retained {name}")
                for mat,key in zip((IDENTITY,flip),keys):
                    draw(writer,{"scene_key":key},4096,64,dict(use_scene=1,night=float(mode==3)),
                         target=target_table,read=False)
                    for auto in (0.,.2,.6):
                        params=dict(finish_image=1,use_scene=1,sharpness=1.,auto_filter=auto,
                                    cinema=float(mode-1),night=float(mode==3),tone_amount=1.,sharpen_mode=0)
                        expected=draw(grade_programs[0],{"rgb_tex":rgb,"scene_key":key},16,16,params,matrix=mat)
                        actual=draw(peak,{"tex":source,"scene_key":key},16,16,params,matrix=mat)
                        exact=draw(aligned,{"tex":source,"scene_key":key},16,16,params,matrix=mat)
                        for residual in ((.15,.42,.81,.84) if mode==1 else (.12,.36,.76,.80)):
                            lab_params=params|{"lab_residual":residual}
                            lab=draw(peak,{"tex":source,"scene_key":key},16,16,lab_params,matrix=mat)
                            lab_ref=draw(grade_programs[0],{"rgb_tex":rgb,"scene_key":key},16,16,lab_params,matrix=mat)
                            verify(max(abs(a-b) for a,b in zip(lab,lab_ref))<=1, "Inline restoration diverged on TV")
                            verify(lab!=actual,"Inline restoration missing on supported texture")
                            tv_lab=draw(aligned,{"tex":source,"scene_key":key},16,16,lab_params,matrix=mat)
                            verify(max(abs(a-b) for a,b in zip(tv_lab,lab_ref))<=1,
                                   f"TV peak automatic lab mismatch {kind} tone {mode} auto {auto}")
                            verify(tv_lab!=exact,"Aligned TV finish lost inline restoration")
                            mapped=draw(lookup,{"tex":source,"grade_table":table},16,16,lab_params,matrix=mat)
                            errors=[abs(a-b) for a,b in zip(mapped,tv_lab)]
                            verify(max(errors)<=3 and sum(errors)/len(errors)<.35,
                                   f"UHD grade {kind}/{mode} max {max(errors)} mean {sum(errors)/len(errors)}")
                        draw(aligned,{"tex":source,"scene_key":key},16,16,params|{"lab_residual":0.},matrix=mat)
                        # Clear both programs before other tests reuse the uniform state.
                        draw(peak,{"tex":source,"scene_key":key},16,16,params|{"lab_residual":0.},matrix=mat)
                        draw(grade_programs[0],{"rgb_tex":rgb,"scene_key":key},16,16,params|{"lab_residual":0.},matrix=mat)
                        verify(exact==actual,f"Aligned full preset mismatch for {kind} tone {mode} auto {auto}")
                        if auto==0.:
                            disabled=draw(paused,{"tex":source,"scene_key":key},16,16,params,matrix=mat)
                            verify(disabled==actual,f"Disabled cleanup changed pixels for {kind} tone {mode}")
                        verify(max(abs(a-b) for a,b in zip(actual,expected))<=1,
                               f"Full preset mismatch for {kind} tone {mode} auto {auto}")
            cases=[(50,16),(100,16),(50,48),(100,48),(0,80)] if mode else [(50,0),(100,0)]
            for amount,base in cases:
                code=(folder/f"native-{kind}-{mode}-{amount}-{base}.frag").read_text()
                reference={0:plain,16:grade_programs[0],48:grade_programs[1],80:grade_programs[4]}[base]
                if mode and amount:
                    # At fractional phone scaling, all taps must stay on the input
                    # grid. Compare the actual optimized pair, including external OES.
                    mobile=(folder/f"mobile-{kind}-{mode}-{amount}-{base}.frag").read_text()
                    phone=program(mobile,vertex=vertex)
                    for mat,key in zip((IDENTITY,flip),keys):
                        params=dict(finish_image=1,use_scene=1,sharpen_mode=0,sharpness=amount/100.,
                                    input_w=16,input_h=16,cinema=float(mode-1),night=float(mode==3),tone_amount=1.)
                        expected=draw(reference,{"rgb_tex":rgb,"scene_key":key},23,13,params,matrix=mat)
                        actual=draw(phone,{"tex":source,"scene_key":key},23,13,params,matrix=mat)
                        error=max(abs(a-b) for a,b in zip(actual,expected))
                        verify(error<=1,f"Mobile {kind} {mode}/{base} at {amount}% differs by {error}")
                # Non-maximal presets keep live intensity and scene/cleanup inputs,
                # including 100% sharpness with the intensity slider at 25%.
                if base==16:
                    for tag in ("axis","rotated"):
                        vert=(folder/f"axis-{mode}.vert").read_text() if tag=="axis" else vertex
                        adjustable=program((folder/f"slider-{kind}-{mode}-{amount}-{tag}.frag").read_text(),
                                           vertex=vert)
                        verify(uniform_location(adjustable,b"tone_amount")>=0,"Lost live tone intensity")
                        verify(uniform_location(adjustable,b"saturation")<0,"Neutral saturation still active")
                        rotate=[0.,1.,0.,0.,-1.,0.,0.,0.,0.,0.,1.,0.,1.,0.,0.,1.]
                        for intensity in (.01,.25,.5,.99):
                            for mat,key in zip((IDENTITY,flip if tag=="axis" else rotate),keys):
                                params=dict(finish_image=1,use_scene=1,sharpness=amount/100.,tone_amount=intensity,
                                            night=float(mode==3),cinema=float(mode-1),auto_filter=.2,lab_residual=.12)
                                expected=draw(reference,{"rgb_tex":rgb,"scene_key":key},16,16,params,matrix=mat)
                                actual=draw(adjustable,{"tex":source,"scene_key":key},16,16,params,matrix=mat)
                                verify(max(abs(a-b) for a,b in zip(expected,actual))<=1,
                                       f"TV slider mismatch {mode}/{amount}/{kind}/{tag}/{intensity}")
                        # The reference program is shared with the following cases.
                        draw(reference,{"rgb_tex":rgb,"scene_key":key},16,16,params|{"lab_residual":0.})
                versions=[code]
                if base==16:
                    versions.append((folder/f"economy-{kind}-{mode}-{amount}.frag").read_text())
                for version in versions:
                    shader=program(version,vertex=vertex)
                    if base==16 and version!=code and kind=="rgb":
                        # Check every code value during a change of TV budget. The
                        # profile, including color temperature, must stay in place.
                        params=dict(finish_image=1,sharpness=amount/100.,tone_amount=1.,cinema=float(mode-1),night=float(mode==3))
                        ref=draw(reference,{"rgb_tex":ramp_tex},256,4,params,target=ramp_target)
                        low=draw(shader,{"tex":ramp_tex},256,4,params,target=ramp_target)
                        verify(max(abs(a-b) for a,b in zip(ref,low))<=1,"TV budget shifted the tonal curve")
                        for c in range(3):
                            row=low[c:1024:4]
                            verify(row[0]==0 and row[-1]==255 and all(0<=b-a<=2 for a,b in zip(row,row[1:])),
                                   f"TV gradient discontinuity {mode}/{amount}/{c}")
                    for mat,key in zip((IDENTITY,flip),keys):
                        params=dict(finish_image=1,use_scene=1,sharpen_mode=0,sharpness=amount/100.,tone_amount=.91,
                                    cinema=float(mode-1),night=float(mode==3),saturation=1.12,brightness=.03,contrast_adjust=-.07)
                        expected=draw(reference,{"rgb_tex":rgb,"scene_key":key},16,16,params,matrix=mat)
                        actual=draw(shader,{"tex":source,"scene_key":key},16,16,params,matrix=mat)
                        error=max(abs(a-b) for a,b in zip(actual,expected))
                        verify(error<=1,f"TV {kind} tone {mode}/{base} sharpness {amount} changed by {error}")
                        if base==16 and version==code:
                            live=params|{"auto_filter":.3}
                            automatic=draw(shader,{"tex":source,"scene_key":key},16,16,live,matrix=mat)
                            corrected=draw(reference,{"rgb_tex":rgb,"scene_key":key},16,16,live,matrix=mat)
                            verify(max(abs(a-b) for a,b in zip(automatic,corrected))<=1,
                                   f"Automatic finish mismatch for {kind} tone {mode}")
        light=program((folder/f"light-{kind}.frag").read_text(),vertex=(folder/"native-0.vert").read_text())
        if kind=="oes":
            light_axis=program((folder/"light-axis.frag").read_text(),vertex=(folder/"light-axis.vert").read_text())
        light_peak=program((folder/f"light-full-{kind}.frag").read_text(),vertex=(folder/"native-0.vert").read_text())
        light_paused=program((folder/f"light-paused-{kind}.frag").read_text(),vertex=(folder/"native-0.vert").read_text())
        for amount,manual,auto in ((1.,1.,.2),(.25,0.,.2),(.5,.75,0.),(1.,1.,0.)):
            params=dict(finish_image=1,sharpness=amount,sharpen_mode=1,simple_sharpness=manual,auto_filter=auto)
            use_program(light)
            uniform2f(uniform_location(light,b"light_params"),2**(-2*(1-amount)),manual/(amount+manual))
            expected=draw(plain,{"rgb_tex":rgb},16,16,params,matrix=flip)
            actual=draw(light,{"tex":source},16,16,params,matrix=flip)
            verify(max(abs(a-b) for a,b in zip(actual,expected))<=1,f"Light RCAS mismatch {kind} {amount}/{manual}")
            if amount==manual==1.:
                full=draw(light_peak,{"tex":source},16,16,params,matrix=flip)
                verify(max(abs(a-b) for a,b in zip(full,actual))<=1,f"Light peak mismatch {kind} auto {auto}")
                if kind=="oes":
                    for transform in (IDENTITY,flip):
                        baseline=draw(light_peak,{"tex":source},16,16,params,matrix=transform)
                        aligned=draw(light_axis,{"tex":source},16,16,params,matrix=transform)
                        verify(aligned==baseline,f"UHD light sampling moved, auto {auto}")
            if auto==0.:
                use_program(light_paused)
                assert uniform_location(light_paused,b"auto_filter") < 0
                uniform2f(uniform_location(light_paused,b"light_params"),2**(-2*(1-amount)),manual/(amount+manual))
                paused=draw(light_paused,{"tex":source},16,16,params,matrix=flip)
                verify(max(abs(a-b) for a,b in zip(paused,actual))<=1,f"Light paused mismatch {kind} {amount}/{manual}")
        adaptive=program((folder/f"native-{kind}-adaptive.frag").read_text(),vertex=(folder/"native-0.vert").read_text())
        for method in (1,2):
            params=dict(finish_image=1,sharpness=.6,sharpen_mode=method,simple_sharpness=.75)
            expected=draw(plain,{"rgb_tex":rgb},16,16,params)
            actual=draw(adaptive,{"tex":source},16,16,params)
            verify(max(abs(a-b) for a,b in zip(actual,expected))<=1,"TV adaptive sharpness changed")
    assert destroy_image(display,image)


verify_native_tv()


def verify_uhd_profiles():
    # Run the real 1080p finish and the two-times window sampler back to back.
    # The pattern moves by a non-tile-aligned distance across compression steps,
    # colorful gradients, thin HUD strokes, hard edges and near-flat areas.
    import statistics
    import time
    finish=gl("glFinish",None)
    source=texture(None,1920,1080)
    source_fbo=framebuffer(source)
    stage=texture(None,1920,1080)
    stage_fbo=framebuffer(stage)
    screen=framebuffer(texture(None,3840,2160))
    pattern=program("""
        precision highp float;
        uniform float position;
        void main(){
          vec2 p=floor(gl_FragCoord.xy)+vec2(position,0.);
          float x=mod(p.x,256.);
          float slope=mod(floor(p.y/32.),12.)/255.;
          float block=mod(floor(p.x/8.)+floor(p.y/8.),2.);
          vec3 c=vec3(.14+x/380.,.46,.61-x/640.)+block*slope;
          if(p.y>540.) c=vec3(.50,.16,.27)+slope*mod(p.x+2.*p.y,3.);
          if(x>190.) c=vec3(.028);
          if(x==205. || mod(p.y,137.)==0.) c=vec3(.99);
          gl_FragColor=vec4(c,1.);
        }
    """)
    folder=root/"app/build/reports/treatment-shaders"
    dash=root/"app/build/reports/dashboard"
    present=program((dash/"fsr1-double-hd.frag").read_text(),vertex=(dash/"fsr1-double-hd.vert").read_text())
    previous=program((dash/"fsr1-double-fallback.frag").read_text(),vertex=(dash/"fsr1-copy.vert").read_text())
    table=texture(None,4096,64,half=True)
    for name in (0x2800,0x2801):
        tex_parameter(0x0DE1,name,0x2601)
    atlas=framebuffer(table)
    keys=[texture(data,1,1) for data in ([48,162,21,255],[194,8,126,255])]
    for profile in range(4):
        if profile==0:
            pair=[program((dash/f"fsr1-{variant}-rgb.frag").read_text()) for variant in ("compact","peak")]
            for shader in pair:
                use_program(shader)
                uniform2f(uniform_location(shader,b"source_step_x"),1./1920,0.)
                uniform2f(uniform_location(shader,b"source_step_y"),0.,1./1080)
            inputs={"source_tex":source}
            params=dict(rcas_strength=1.,adaptive_amount=1.,profile_amount=1.,manual_weight=.26,
                        simple_sharpness=1.,auto_filter=.2,lab_residual=.72)
        else:
            writer=program((folder/f"table-{profile}.frag").read_text(),vertex=(folder/f"table-{profile}.vert").read_text())
            vertex=(folder/f"axis-{profile}.vert").read_text()
            code=(folder/f"lookup-rgb-{profile}.frag").read_text()
            # Force the full expression for the reference, keeping the same
            # unrounded exposure and trilinear table for both draws.
            reference=code.replace("if(all(lessThanEqual(vec3(span,opposed,abs(fine)),vec3(.057,.034,.027)))){","if(false){")
            verify(reference!=code,"Missing low-contrast band in the UHD shader")
            pair=[program(fragment,vertex=vertex) for fragment in (reference,code)]
            inputs={"tex":source,"grade_table":table}
            params=dict(auto_filter=.2,lab_residual=.81 if profile==1 else .76)
        timings=[[],[]]
        for i,key in enumerate(keys):
            draw(pattern,{},1920,1080,{"position":float(i*11)},target=source_fbo,read=False)
            if profile:
                draw(writer,{"scene_key":key},4096,64,dict(use_scene=1,night=float(profile==3)),target=atlas,read=False)
            frames=[]
            for shader,scale in zip(pair,(previous,present)):
                draw(shader,inputs,1920,1080,params,target=stage_fbo,read=False)
                draw(scale,{"tex":stage},3840,2160,target=screen,read=False)
                buf=(C.c_ubyte*(3840*2160*4))()
                read_pixels(0,0,3840,2160,0x1908,0x1401,buf)
                verify(get_error()==0,"UHD pixel read failed")
                frames.append(bytes(buf))
            left,right=frames
            # Row zero is an intentionally solid white HUD line. Sample
            # the gradient and the dark stripes across both frame halves.
            stride=3840*4
            for frame in frames:
                sample=b"".join(frame[y*stride:(y+1)*stride:4] for y in (48,315,800,1260,2050))
                verify(len(set(sample))>10 and max(sample)-min(sample)>80,
                       f"UHD result is blank or lacks contrast: {profile}/{i}")
            del frame
            # Avoid allocating a Python integer list for a full UHD screen.
            error=changed=0
            if left!=right:
                for off in range(0,len(left),4096):
                    a,b=left[off:off+4096],right[off:off+4096]
                    if a!=b:
                        diff=[abs(p-q) for p,q in zip(a,b)]
                        changed+=sum(d!=0 for d in diff)
                        error=max(error,max(diff))
            print(f"UHD 3840x2160 profile={profile} motion={i} changedChannels={changed} maxError={error}")
            verify(error<=1 and changed<3840*2160*3//1000,"UHD finish diverged from full expression")
            del frames,left,right,buf
            # Warm programs, alternate the order, and exclude CPU pixel copies.
            # This is a software-renderer comparison, never a TV FPS estimate.
            finish()
            for idx in (i,1-i,1-i,i):
                start=time.process_time_ns()
                draw(pair[idx],inputs,1920,1080,params,target=stage_fbo,read=False)
                draw((previous,present)[idx],{"tex":stage},3840,2160,target=screen,read=False)
                finish()
                timings[idx].append(time.process_time_ns()-start)
        a,b=(statistics.median(times)/1e6 for times in timings)
        print(f"UHD software CPU profile={profile} reference={a:.3f} ms candidate={b:.3f} ms")


verify_uhd_profiles()

def verify_grade_volume():
    # The optional ES 3.1 path must agree with the existing interpolated
    # atlas at both cube endpoints and across fractional slice boundaries.
    get_string=gl("glGetString",C.c_char_p,uint)
    if not get_string(0x1F02).startswith((b"OpenGL ES 3.1", b"OpenGL ES 3.2")):
        print("GLES 3.1 grade volume unavailable on this test renderer")
        return
    folder=root/"app/build/reports/treatment-shaders"
    storage=gl("glTexStorage3D",None,uint,integer,uint,integer,integer,integer)
    bind_image=gl("glBindImageTexture",None,uint,uint,integer,C.c_ubyte,integer,uint,uint)
    dispatch=gl("glDispatchCompute",None,uint,uint,uint)
    barrier=gl("glMemoryBarrier",None,uint)
    target,rgba16f,write_only=0x806F,0x881A,0x88B9
    volume=uint()
    gen_textures(1,C.byref(volume))
    bind_texture(target,volume)
    storage(target,1,rgba16f,64,64,64)
    for param in (0x2800,0x2801):
        tex_parameter(target,param,0x2601)
    for param in (0x2802,0x2803,0x8072):
        tex_parameter(target,param,0x812F)
    atlas=texture(None,4096,64,half=True)
    for param in (0x2800,0x2801):
        tex_parameter(0x0DE1,param,0x2601)
    dest=framebuffer(atlas)
    keys=[texture(rgba,1,1) for rgba in ([36,181,2,255],[218,11,167,255])]
    pixels=[]
    for y in range(64):
        for x in range(256):
            pixels.extend([x,x,x,255] if y==0 else [(x+11*y)%256,4*y,x,255])
    image=texture(pixels,256,64)
    # Isolated residuals and two-sided gradients straddle the bounds
    # of the shortcut, including the cleanup clamp, in both directions.
    spikes=[]
    for y in range(64):
        for x in range(256):
            delta=(x//4-32) if x%4==2 and y%4==2 else 0
            if y>=32:
                delta=(x//4-32) * (x%4-2) if x%4 in (1,3) else 0
            spikes.extend([106+delta,140+delta,126+delta,255])
    steps=texture(spikes,256,64)
    result=framebuffer(texture(None,256,64))
    probe_target=framebuffer(texture(None,4096,64))
    probe_pixels=(C.c_ubyte*(4096*64*4))()
    for profile in (1,2,3):
        writer=create_program()
        attach_shader(writer,compile_source(0x91B9,(folder/f"volume-{profile}.comp").read_text()))
        link_program(writer)
        status=integer()
        program_status(writer,0x8B82,C.byref(status))
        if not status.value:
            log=C.create_string_buffer(8192)
            program_log(writer,len(log),None,log)
            raise AssertionError(log.value.decode())
        vertex=(folder/f"volume-{profile}.vert").read_text()
        if b"GL_OES_EGL_image_external_essl3" in get_string(0x1F03).split():
            program((folder/f"volume-oes-{profile}.frag").read_text(),vertex=vertex)
        code=(folder/f"volume-rgb-{profile}.frag").read_text()
        volume_read=program(code,vertex=vertex)
        # Compare every signed correction with the analytical grade before
        # interpolation or 8-bit rounding can hide errors at cube nodes.
        probe=code.replace("#define SPATIAL_PRECISION mediump","#define SPATIAL_PRECISION highp")
        probe=probe.replace("void main()", "void unusedMain()")+"""
uniform highp sampler2D atlas_probe;
uniform highp sampler3D volume_probe;
void main(){
    highp ivec2 p=ivec2(gl_FragCoord.xy);
    highp ivec3 node=ivec3(p.x%64,p.y,p.x/64);
    vec3 c=vec3(node)/63.;
    vec3 expected=gradeSdr(c,c,c,c,c,c)-c;
    vec3 a=texelFetch(atlas_probe,p,0).rgb;
    vec3 b=texelFetch(volume_probe,node,0).rgb;
    vec3 tolerance=vec3(.125/255.);
    bool ok=all(lessThan(abs(a-expected),tolerance)) && all(lessThan(abs(b-expected),tolerance));
    tvOutput=ok?vec4(0.):vec4(1.);
}"""
        probe_program=program(probe,vertex=vertex)
        full=code.replace("if(all(lessThanEqual(vec3(span,opposed,abs(fine)),vec3(.057,.034,.027)))){","if(false){")
        verify(full!=code,"Missing volume low-contrast band")
        full_read=program(full,vertex=vertex)
        atlas_write=program((folder/f"table-{profile}.frag").read_text(),vertex=(folder/f"table-{profile}.vert").read_text())
        atlas_read=program((folder/f"lookup-rgb-{profile}.frag").read_text(),vertex=(folder/f"axis-{profile}.vert").read_text())
        # The correction is independent of the live intensity. Check both
        # storage layouts with the same curve throughout the sweep.
        sliders=[]
        for layout,vs in (("lookup","axis"),("volume","volume")):
            vert=(folder/f"{vs}-{profile}.vert").read_text()
            for kind in ("rgb","oes"):
                if kind=="oes" and b"GL_OES_EGL_image_external_essl3" not in get_string(0x1F03).split():
                    continue
                reader=program((folder/f"{layout}-slider-{kind}-{profile}.frag").read_text(),vertex=vert)
                verify(uniform_location(reader,b"tone_amount")>=0 and uniform_location(reader,b"grade_table")>=0,
                       f"Missing UHD intensity or correction in {layout}/{kind}/{profile}")
                if kind=="rgb":
                    sliders.append((layout,reader,atlas if layout=="lookup" else (target,volume.value)))
        for key in keys:
            night=float(profile==3)
            draw(atlas_write,{"scene_key":key},4096,64,dict(use_scene=1,night=night),target=dest,read=False)
            use_program(writer)
            active_texture(0x84C3)
            bind_texture(0x0DE1,key)
            uniform1i(uniform_location(writer,b"scene_key"),3)
            uniform1f(uniform_location(writer,b"night"),night)
            bind_image(0,volume,0,1,0,write_only,rgba16f)
            barrier(0x20)
            dispatch(8,16,32)
            barrier(8)
            bind_image(0,0,0,0,0,write_only,rgba16f)
            verify(get_error()==0,"Failed to update the 64³ grade volume")
            draw(probe_program,{"atlas_probe":atlas,"volume_probe":(target,volume.value),"scene_key":key},
                 4096,64,dict(use_scene=1,night=night),target=probe_target,read=False)
            read_pixels(0,0,4096,64,0x1908,0x1401,probe_pixels)
            verify(get_error()==0 and not bytes(probe_pixels).strip(b"\0"),
                   f"UHD correction exceeds 1/8 of a code at a cube node for profile {profile}")
            for automatic in (0.,.2):
                params=dict(auto_filter=automatic,lab_residual=.81 if profile==1 else .76)
                reference=draw(atlas_read,{"tex":image,"grade_table":atlas},256,64,params,target=result)
                candidate=draw(volume_read,{"tex":image,"grade_table":(target,volume.value)},256,64,params,target=result)
                errors=[abs(a-b) for a,b in zip(reference,candidate)]
                verify(max(candidate[::4])-min(candidate[::4])>220 and max(errors)<=1,
                       f"3D grade differs from the atlas: {profile} / {max(errors)}")
                for layout,slider,table in sliders:
                    sources={"tex":image,"grade_table":table}
                    zero=draw(slider,sources,256,64,params|{"tone_amount":0.},target=result)
                    end=reference if layout=="lookup" else candidate
                    verify(bytes(zero)!=bytes(end),f"Missing color transform on {layout}/{profile}")
                    for amount in (.01,.25,.50,.75,.99,1.):
                        actual=draw(slider,sources,256,64,params|{"tone_amount":amount},target=result)
                        error=max(abs(c-((1.-amount)*a+amount*b)) for a,b,c in zip(zero,end,actual))
                        verify(error<=1.01,f"UHD slider mismatch {layout}/{profile}/{amount} error={error}")
                inputs={"tex":steps,"grade_table":(target,volume.value)}
                expected=draw(full_read,inputs,256,64,params,target=result)
                actual=draw(volume_read,inputs,256,64,params,target=result)
                verify(max(expected[::4])-min(expected[::4])>30 and bytes(actual)==bytes(expected),
                       f"UHD cleanup changed isolated steps for {profile} / {automatic}")


verify_grade_volume()


def verify_display_limit_profiles():
    # Drive the production flow and reconstruction shaders with a translated
    # pattern. Both the original and the HD intermediate use a 1080p output grid.
    width,height=1920,1080
    work_w,work_h=1280,720
    pattern=program("""
        precision highp float;
        varying vec2 tc;
        uniform float pan;
        void main() {
            vec2 p=tc*vec2(1920.,1080.)-vec2(pan,0.);
            gl_FragColor=vec4(.45+.25*sin(p.x*.048),.5+.32*sin((p.y+p.x)*.025),
                              .52+.31*cos(p.x*.091-p.y*.018),1.);
        }""")
    def render(shader,bindings,w,h,params):
        tex=texture(None,w,h)
        draw(shader,bindings,w,h,params,target=framebuffer(tex),read=False)
        return tex
    def motion(name):
        return program("#define FG_DISPLAY_LIMIT 1\n"+(ASSETS/f"fg-{name}.frag").read_text())
    source=render(pattern,{},width,height,dict(pan=8.))
    copy=program("precision highp float;varying vec2 tc;uniform sampler2D src;"
                 "void main(){gl_FragColor=texture2D(src,tc);}")
    old=render(pattern,{},work_w,work_h,dict(pan=0.))
    now=render(copy,{"src":source},work_w,work_h,{})
    grid=dict(input_w=width,input_h=height,grid=(48,27))
    guide=motion("guide")
    pair={name:render(guide,{"source":tex},work_w//4,work_h//4,grid)
          for name,tex in (("source",now),("history_tex",old))}
    seeds=render(motion("seed"),pair,48,27,grid)
    refined=render(motion("refine"),pair|{"flow_forward":seeds},96,54,grid)
    field=render(motion("consensus"),{"source":refined},96,54,grid)
    inputs={"source":now,"history_tex":old,"flow_forward":field}
    mid=render(motion("interpolate"),inputs,work_w,work_h,grid|dict(protection=1))
    # Distinguish actual reconstruction from a resized copy of either endpoint.
    expected_mid=render(pattern,{},work_w,work_h,dict(pan=4.))
    def center(tex):
        bind_fbo(0x8D40,framebuffer(tex))
        pixels=(C.c_ubyte*(128*64*4))()
        read_pixels(work_w//2-64,work_h//2-32,128,64,0x1908,0x1401,pixels)
        return pixels
    reference=center(expected_mid)
    def difference(tex):
        return sum(abs(x-y) for x,y in zip(reference,center(tex)))
    verify(difference(mid)<.45*min(difference(old),difference(now)),
           "HD generation must reconstruct the intermediate pan before grading")
    output=framebuffer(texture(None,width,height))
    key=texture([72,45,67,255],1,1)
    def sample(shader,name,tex,params):
        draw(shader,{name:tex,"scene_key":key},width,height,params,target=output,read=False)
        pixels=(C.c_ubyte*(128*64*4))()
        read_pixels(896,508,128,64,0x1908,0x1401,pixels)
        verify(get_error()==0 and max(pixels[::4])-min(pixels[::4])>60,"Invalid 1080p profile sample")
        return pixels
    results=[]
    for mode in (1,2,3):
        vertex=(folder/f"native-{mode}.vert").read_text()
        peak=program((folder/f"combo-rgb-{mode}.frag").read_text(),vertex=vertex)
        params=dict(finish_image=1,use_scene=1,sharpness=1.,tone_amount=1.,sharpen_mode=0,
                    cinema=float(mode-1),night=float(mode==3),auto_filter=.2)
        pair=[]
        for tex in (source,mid):
            actual=sample(peak,"tex",tex,params)
            expected=sample(grade_programs[0],"rgb_tex",tex,params)
            verify(max(abs(a-b) for a,b in zip(actual,expected))<=1,
                   f"1080p motion preset {mode} diverged from the full filter")
            pair.append(bytes(actual))
        verify(pair[0]!=pair[1],"Midpoint repeated the original")
        results.append(pair[1])
    verify(len(set(results))==3,"Motion presets produced indistinguishable midpoints")


verify_display_limit_profiles()

# A lone codec error and a genuine thin line can have exactly the same center
# value. Test their different neighborhoods at maximum profile/manual strength.
def gray_fixture(value):
    return texture([v for y in range(16) for x in range(16)
                    for v in (value(x,y),)*3+(255,)],16,16)


for value in (44,176):
    dot=gray_fixture(lambda x,y: value+12 if x==8 and y==8 else value)
    line=gray_fixture(lambda x,y: value+22 if x==8 else value)
    blocks=gray_fixture(lambda x,y: value+6 if x>=8 else value)
    for mode in (1,2,3):
        vertex=(folder/f"native-{mode}.vert").read_text()
        for mask in (16,48):
            shader=program((folder/f"mobile-rgb-{mode}-100-{mask}.frag").read_text(),vertex=vertex)
            def row(t):
                return draw(shader,{"tex":t},16,16,dict(finish_image=1,sharpness=1.,
                    tone_amount=1.,use_scene=0))[8*64:9*64:4]
            spot,stroke,step=row(dot),row(line),row(blocks)
            verify(0<spot[8]-spot[0]<=14,f"Isolated error amplified {mode}/{mask}: {spot}")
            verify(stroke[8]-stroke[0]>=18,f"Thin line lost {mode}/{mask}: {stroke}")
            verify(step[7]>=step[0]-1 and step[8]<=step[-1]+1,
                   f"Block edge acquired a halo {mode}/{mask}: {step}")
    for method in (1,2):
        params=dict(finish_image=1,sharpen_mode=method,sharpness=1.,simple_sharpness=1.)
        out=draw(program((folder/"spatial-0.glsl").read_text(),True),{"rgb_tex":dot},16,16,params)
        verify(out[4*(8*16+8)]-out[0]<=14,"Adaptive and manual sharpness stacked on a speck")

# A codec boundary and a fine stroke have the same levels, but opposite
# neighbors. Exercise both sides of a moving block with the actual TV shader.
for mode in (1,2,3):
    pair=program((folder/f"axis-rgb-{mode}.frag").read_text(), vertex=(folder/f"axis-{mode}.vert").read_text())
    for base in (72,172):
        for pos in (6,7,8):
            params=dict(night=float(mode==3),auto_filter=.2)
            def fixture_row(f):
                return draw(pair,{"tex":gray_fixture(f)},16,16,params)[8*64:9*64:4]
            boundary=fixture_row(lambda x,y: base+14*(x>=pos))
            line=fixture_row(lambda x,y: base+14*(x==pos))
            verify(boundary[0]<=boundary[pos-1]<=boundary[pos]<=boundary[-1],
                   f"Moving block acquired an outline at {mode}/{base}/{pos}")
            verify(line[pos]-line[0]>=13,f"Thin line lost at {mode}/{base}/{pos}")

# The transition on a staircase step can have two opposite-side taps.
# Compare against *graded* flat fields so the result measures only ringing.
for mode in (1,2,3):
    shader=program((folder/f"axis-rgb-{mode}.frag").read_text(), vertex=(folder/f"axis-{mode}.vert").read_text())
    for start,end in ((48,112),(88,180),(75,220),(174,224)):
        for direction in (1,-1):
            for phase in (-1,0,1):
                tex=gray_fixture(lambda x,y: end if x-8+direction*(y-8)>=phase else start)
                for residual in (.12,.42 if mode==1 else .36,.81 if mode==1 else .76,.84 if mode==1 else .80):
                    result=draw(shader,{"tex":tex},16,16,dict(night=float(mode==3),auto_filter=.2,lab_residual=residual))
                    for channel in range(3):
                        plane=result[channel::4]
                        lo,hi=sorted((plane[8*16],plane[8*16+15]))
                        verify(hi-lo>=20 and min(plane)>=lo-2 and max(plane)<=hi+2,
                               f"Ringing on diagonal step {mode}/{start}/{end}/{direction}/{phase}/{channel}")

delete_texture=gl("glDeleteTextures",None,integer,C.POINTER(uint))
# Exercise production Lab gains. The same small contrast should be reinforced
# on a supported line without accentuating a dot or painting a second contour.
for mode,strength in ((1,.81),(2,.76),(3,.76)):
    shader=program((folder/f"axis-rgb-{mode}.frag").read_text(),vertex=(folder/f"axis-{mode}.vert").read_text())
    for auto in (0.,.2):
        for base in (64,164):
            for sign in (1,-1):
                delta=18*sign
                def probe(condition,gain):
                    raw=gray_fixture(lambda x,y: base+delta*condition(x,y))
                    row=draw(shader,{"tex":raw},16,16,dict(night=float(mode==3),auto_filter=auto,lab_residual=gain))
                    delete_texture(1,C.byref(uint(raw)))
                    return row[8*64:9*64:4]
                line=lambda x,y:x==8
                original=probe(line,0.)
                detail=probe(line,strength)
                isolated=probe(lambda x,y:x==8 and y==8,strength)
                step=probe(lambda x,y:x>=8,strength)
                verify((detail[8]-original[8])*sign>=2, f"Supported stroke lost Lab contrast {mode}/{auto}/{base}/{sign}")
                verify(0<(isolated[8]-isolated[0])*sign<(detail[8]-detail[0])*sign,
                       f"Isolated artifact promoted to a line {mode}/{base}/{sign}")
                verify(min(step)>=min(step[0],step[-1])-1 and max(step)<=max(step[0],step[-1])+1,
                       f"Weak step acquired an outline {mode}/{base}/{sign}")


light=program((folder/"light-paused-rgb.frag").read_text(),vertex=(folder/"native-0.vert").read_text())
use_program(light)
uniform2f(uniform_location(light,b"light_params"),1.,.5)
for step in (32,64,128):
    for slope in (-1,1):
        result=draw(light,{"tex":gray_fixture(lambda x,y: 64+step*(x-8+slope*(y-8)>=0))},
                    16,16,dict(sharpness=1.,simple_sharpness=1.))
        verify(61<=min(result[::4])<=64 and 64+step<=max(result[::4])<=67+step,
               f"Light preset outline on {step} code step")

# All SDR profiles meter the cropped source on the GPU before rendering the overlay.
meter_dir=root/"app/build/reports/treatment-shaders"
meters={kind:program((meter_dir/f"meter-{kind}.frag").read_text()) for kind in ("rgb","oes","yuv")}
compact_meters={kind:program((meter_dir/f"meter-compact-{kind}.frag").read_text()) for kind in meters}
grouped_meters={kind:program((meter_dir/f"meter-grouped-{kind}.frag").read_text()) for kind in meters}
checks+=len(meters)+len(compact_meters)+len(grouped_meters)
def gray_patch(value):
    return texture([value,value,value,255]*256,16,16)
def exposure(source, previous, response, matrix=IDENTITY):
    out=texture(None,1,1)
    measured=draw(meters["rgb"],{"rgb_tex":source,"previous_scene":previous},1,1,
                  {"response":response},target=framebuffer(out),matrix=matrix)
    return out,measured[:3]
# A 42-pixel repeating fence fits the metered width exactly seven times.
# Brightness must remain stable as it moves past the camera. Exercise the
# unsmoothed estimate so temporal damping cannot hide a sampling artifact.
def verify_meter_pan(shader, tolerance):
    target=framebuffer(texture(None,1,1))
    previous=gray_patch(128)
    levels=[]
    for shift in range(42):
        fence=texture([v for x in range(336) for v in
                       ([28 if (x+shift)%42<14 else 185]*3+[255])],336,1)
        levels.append(draw(shader,{"tex":fence,"previous_scene":previous},1,1,
                           {"response":1.},target=target)[0])
    verify(max(abs(v-133) for v in levels)<=tolerance, f"Exposure follows fence phase: {levels}")

verify_meter_pan(meters["rgb"],4)
verify_meter_pan(grouped_meters["rgb"],4)
for matrix in (IDENTITY,[-1.,0.,0.,0.,0.,.75,0.,0.,0.,0.,1.,0.,1.,.125,0.,1.]):
    for level in (0.,.25,1.):
        pixels=texture([(x*19+y*47+c*29)%256 if c<3 else 255
                        for y in range(31) for x in range(37) for c in range(4)],37,31)
        inputs={"tex":pixels,"previous_scene":gray_patch(109)}
        original,grouped=(draw(v["rgb"],inputs,1,1,{"response":level},matrix=matrix)
                          for v in (meters,grouped_meters))
        verify(original==grouped,"Grouped reads changed the exposure or the order of the samples")
verify_meter_pan(compact_meters["rgb"],4)
black=gray_patch(0)
dark,low=exposure(gray_patch(25),black,1.)
bright,high=exposure(gray_patch(230),dark,1.)
verify(abs(low[0]-25)<=1 and abs(high[0]-230)<=1,"Meter failed to initialize on a new shot")
verify(low[1]>240 and low[2]==0 and high[1]==0 and high[2]>240,
       "Shadow and highlight coverage must be independent of mean luma")
_,held=exposure(gray_patch(26),dark,.25)
_,soft=exposure(gray_patch(230),dark,.25)
verify(held==low and 70<=soft[0]<=80 and 180<=soft[1]<=190 and 60<=soft[2]<=65,
       "All three statistics should ignore tiny changes and ease into bright scenes")
halves=texture([v for y in range(16) for x in range(16)
                for v in ([25]*3+[255] if x<8 else [230]*3+[255])],16,16)
crop=IDENTITY.copy()
crop[0]=.5
_,left=exposure(halves,bright,1.,crop)
crop[12]=.5
_,right=exposure(halves,dark,1.,crop)
verify(left==low and right==high,"All three statistics must follow the decoder crop")
mixed,backlit=exposure(halves,dark,1.)
neutral,flat_key=exposure(gray_patch(128),bright,1.)
verify(abs(backlit[0]-flat_key[0])<=1 and min(backlit[1:])>115 and flat_key[1:]==[0,0],
       "A backlit view and flat gray have the same mean but different extremes")
hdr_swatches=[(254,175,32), (22,1,170), (253,226,178), (27,42,192), (245,18,140)]
for grade in (grade_programs[0],grade_programs[1],grade_programs[-1]):
    def adaptive_grade(key,cinema=1.,amount=.75):
        return draw(grade,{"rgb_tex":ramp_tex,"scene_key":key},256,4,
                    {"finish_image":1,"cinema":cinema,"tone_amount":amount,"use_scene":1},
                    target=ramp_target)[:1024:4]
    shadows=adaptive_grade(dark)
    highlights=adaptive_grade(bright)
    verify(shadows[64]-highlights[64]>=7 and shadows[192]-highlights[192]>=6,
           "Changing scene key must lift shadow detail in dark scenes and roll off bright highlights")
    for row in (shadows,highlights):
        verify(row[0]==0 and row[-1]==255 and all(b>=a for a,b in zip(row,row[1:])),
               "Scene adaptation must preserve the black and white points and the gradient")
    dim_shadows=adaptive_grade(dark,2.)
    dim_highlights=adaptive_grade(bright,2.)
    verify(dim_shadows[64]-dim_highlights[64]>=4 and dim_shadows[192]-dim_highlights[192]>=6,
           "Dark room profile must still follow the scene")
    for k in (dark,bright,mixed,neutral):
        bright_row,dim_row=adaptive_grade(k,1.),adaptive_grade(k,2.)
        verify(all(bright_row[v]>=dim_row[v] for v in range(256)), "Room profiles crossed")
        for mode in (1.,2.):
            settings={"finish_image":1,"tone_amount":1.,"use_scene":1,"cinema":mode}
            def film_draw(data):
                return draw(grade,{"rgb_tex":texture(data,16,16),"scene_key":k},16,16,settings)
            gradient=draw(grade,{"rgb_tex":ramp_tex,"scene_key":k},256,4,settings,target=ramp_target)
            for ch in range(3):
                row=gradient[ch:1024:4]
                verify(row[0]==0 and row[-1]==255 and all(0<=b-a<=2 for a,b in zip(row,row[1:])),
                       "Adaptive film curve must preserve smooth gradients in every channel")
            verify(film_draw(primaries)==primaries and film_draw(hud)[32:36]==hud[32:36],
                   "Warm profiles must preserve primaries and HUD strokes")
            verify(adaptive_grade(k,mode,0.)==list(range(256)),"Zero strength must disable the tint")
    def hdr_spread(color,k):
        source=texture([*color,255]*256,16,16)
        settings={"finish_image":1,"tone_amount":.75,"use_scene":1,"cinema":0.}
        channels=draw(grade,{"rgb_tex":source,"scene_key":k},16,16,settings)[:3]
        return max(channels)-min(channels)
    warm=hdr_spread((180,115,85),neutral)
    cool=hdr_spread((85,150,180),neutral)
    verify(95<=warm<=105 and cool>=warm+6,"HDR should protect warm hues while enlivening cool colors")
    verify(hdr_spread((85,150,180),bright)<cool,"Bright scenes must ease off the extra chroma")
    night,day,split,gray=[adaptive_grade(k,0.) for k in (dark,bright,mixed,neutral)]
    verify(night[64]>split[64]>gray[64] and day[192]<split[192]<gray[192],
           "SDR HDR must separate shadows and highlights even at equal mean luma")
    verify(len(set(night[:65]))>=61 and len(set(day[192:]))>=61,
           "Keep shadow steps in a dark scene and highlight steps in a bright one")
    for k in (dark,bright,mixed,neutral):
        row=adaptive_grade(k,0.,1.)
        verify(row[0]==0 and row[-1]==255 and all(0<=b-a<=2 for a,b in zip(row,row[1:])),
               "Dynamic HDR must preserve endpoints and ordered gradients at full strength")
        verify(adaptive_grade(k,0.,0.)==list(range(256)),"Disabled HDR must bypass scene changes")
        settings={"finish_image":1,"cinema":0.,"tone_amount":1.,"use_scene":1}
        def hdr_draw(data):
            return draw(grade,{"rgb_tex":texture(data,16,16),"scene_key":k},16,16,settings)
        verify(hdr_draw(hud)[32:36]==hud[32:36] and hdr_draw(primaries)==primaries,
               "A metered HDR grade must protect HUD lines and saturated primaries")
        # A saturated channel must not pull its near-white neighbors into clipping.
        for rgb in ((255,255,254),(250,254,255),(253,254,255),(254,255,246)):
            output=hdr_draw([*rgb,255]*256)[:3]
            verify(all(out<255 or src==255 for src,out in zip(rgb,output)),
                   f"Lost highlight separation on {rgb} -> {output}")
        for color in hdr_swatches:
            rgb=hdr_draw([*color,255]*256)[:3]
            verify(all(0<c<255 for c in rgb) and all((color[i]-color[j])*(rgb[i]-rgb[j])>0 for i,j in ((0,1),(1,2),(2,0))),
                   f"Dynamic HDR clipped a channel or changed channel ordering: {color} -> {rgb}")
    fallback=draw(grade,{"rgb_tex":ramp_tex},256,4,
                  {"finish_image":1,"cinema":0.,"tone_amount":.75},target=ramp_target)[:1024:4]
    verify(fallback==gray,"Without the meter HDR must use a neutral scene")
    verify(max(abs(a-b) for a,b in zip(adaptive_grade(mixed),adaptive_grade(neutral)))<=1,
           "Cinema must use only the mean luma")
    verify(adaptive_grade(dark,amount=0.)==list(range(256)), "Zero intensity must be an exact bypass")
    if grade==grade_programs[0]:
        print("SDR scene test, input 64/192, dark",shadows[64],shadows[192],
              "bright",highlights[64],highlights[192])
# Exercise the user's simple sharpening at maximum, combined with the local grade.
detail_tex=texture([v for _ in range(16) for x in range(16) for v in
                    ([95+int(17*math.sin(x*.85))]*3+[255])],16,16)
for cinema in (0.,1.,2.):
    params={"finish_image":1,"cinema":cinema,"tone_amount":.75}
    compact,full=[draw(p,{"rgb_tex":detail_tex},16,16,params) for p in grade_programs[:2]]
    difference=max(abs(a-b) for a,b in zip(compact,full))
    verify(0<difference<=7,"Full grade must add bounded local detail")
    for grade in grade_programs[:2]:
        sharp=draw(grade,{"rgb_tex":detail_tex},16,16,params|{"sharpness":1.})
        plain=draw(grade,{"rgb_tex":detail_tex},16,16,params|{"sharpness":1.,"tone_amount":0.})
        verify(sharp!=plain and sharp!=draw(grade,{"rgb_tex":detail_tex},16,16,params),
               "Simple sharpening and the grade should remain independently effective")
        gray=draw(grade,{"rgb_tex":flat_tex},16,16,params|{"saturation":0.})
        verify(gray[0]==gray[1]==gray[2],"Manual saturation must take precedence over the grade")
# Final dithering remains valid when an earlier pass did the debanding.
no_filters=program((root/"app/build/reports/treatment-shaders/spatial-0.glsl").read_text(),True)
params={"finish_image":1,"finish_dither":1,"quantize":1}
verify(draw(no_filters,{"rgb_tex":flat_tex},16,16,params)==draw(spatial,{"rgb_tex":flat_tex},16,16,params),"Finishing dither lost after specializing disabled filters")

# Temporal must reject a scene cut and preserve unchanged pixels.
white=texture([230,230,230,255]*256,16,16)
cut=draw(temporal,{"source":white,"history_tex":edge_tex},16,16,{"strength":.5})
verify(max(abs(cut[i]-230) for i in range(len(cut)) if i%4!=3)<=1,"Temporal scene cut rejection failed")
stable=draw(temporal,{"source":edge_tex,"history_tex":edge_tex},16,16,{"strength":.5})
verify(stable==pattern,"Temporal must preserve stable edges")

# Run the actual trained CNN in two floating feature targets and its application pass.
fa=texture(None,16,16,True);fb=texture(None,16,16,True)
draw(features[0],{"source":flat_tex},16,16,target=framebuffer(fa),read=False)
draw(features[1],{"source":flat_tex},16,16,target=framebuffer(fb),read=False)
out=draw(neural,{"source":flat_tex,"features_a":fa,"features_b":fb},16,16,{"strength":0.})
verify(out==flat,"Zero neural strength must be an exact bypass")
out=draw(neural,{"source":flat_tex,"features_a":fa,"features_b":fb},16,16,{"strength":1.})
verify(all(abs((out[i]-flat[i])-(out[i+1]-flat[i+1]))<=1 and abs((out[i]-flat[i])-(out[i+2]-flat[i+2]))<=1 for i in range(0,len(out),4)),"Neural luma correction must preserve chroma")
verify(max(abs(a-b) for a,b in zip(out,flat))<=21,"Neural residual must remain bounded")

# A CPU reference checks the trained weights and feature layout, not just shader compilation.
noise=[]
for y in range(16):
    for x in range(16):
        value=40+(x*37+y*19)%150;noise.extend([value,value+10,value+20,255])
noise_tex=texture(noise,16,16)
draw(features[0],{"source":noise_tex},16,16,target=framebuffer(fa),read=False)
draw(features[1],{"source":noise_tex},16,16,target=framebuffer(fb),read=False)
actual=draw(neural,{"source":noise_tex,"features_a":fa,"features_b":fb},16,16,{"strength":1.})
layers=json.loads((ASSETS/"restore.json").read_text())["layers"]
a,b,c=layers
def coordinate(value):return min(15,max(0,value))
def half(value):return struct.unpack('e',struct.pack('e',value))[0]
gray=[[sum(noise[(y*16+x)*4+k]*weight for k,weight in enumerate((.2126,.7152,.0722)))/255 for x in range(16)] for y in range(16)]
hidden=[[[max(0.,a['b'][channel]+sum(gray[coordinate(y+1-ky)][coordinate(x+kx-1)]*a['w'][ky][kx][0][channel] for ky in range(3) for kx in range(3))) for channel in range(8)] for x in range(16)] for y in range(16)]
middle=[[[half(max(0.,b['b'][channel]+sum(hidden[y][x][i]*b['w'][0][0][i][channel] for i in range(8)))) for channel in range(8)] for x in range(16)] for y in range(16)]
reference=[]
for y in range(16):
    for x in range(16):
        delta=c['b'][0]+sum(middle[coordinate(y+1-ky)][coordinate(x+kx-1)][i]*c['w'][ky][kx][i][0] for ky in range(3) for kx in range(3) for i in range(8))
        original=[v/255 for v in noise[(y*16+x)*4:(y*16+x)*4+3]]
        delta=min(1-max(original),max(-min(original),min(.08,max(-.08,delta))))
        reference.extend([round((value+delta)*255) for value in original]+[255])
verify(max(abs(a-b) for a,b in zip(actual,reference))<=2,"GPU CNN must match the actual trained CPU reference, including half-float features")
verify(any(abs(a-b)>1 for a,b in zip(actual,noise)),"Neural-on must perform a real residual reconstruction")

# Banding reduction must affect a smooth quantized gradient while maintaining its overall tone.
bands=[]
for y in range(16):
    for x in range(16):bands.extend([100+2*(x//4)]*3+[255])
band_tex=texture(bands,16,16)
clean=draw(spatial,{"rgb_tex":band_tex},16,16,{"finish_image":1,"selective":1,"quantize":1,"deband":1.})
verify(any(a!=b for a,b in zip(clean,bands)),"Debanding-on must process the quantized gradient")
verify(abs(sum(clean[::4])-sum(bands[::4]))/256<2,"Debanding must not change the overall scene brightness")

# The adaptive methods may change luminance, but must avoid colored sharpening fringes.
colored=[]
for y in range(16):
    for x in range(16):
        base=60+(x//4)*15;colored.extend([base,base+20,base+40,255])
colored_tex=texture(colored,16,16)
for mode in (1,2):
    out=draw(spatial,{"rgb_tex":colored_tex},16,16,{"finish_image":1,"sharpen_mode":mode,"sharpness":1.})
    verify(all(max(out[i+k]-colored[i+k] for k in range(3))-min(out[i+k]-colored[i+k] for k in range(3))<=1 for i in range(0,len(out),4)),"Adaptive sharpening must preserve chroma differences")

# Same-frame comparison must preserve colors/crop on the original half, including odd viewports.
enable=gl("glEnable",None,uint);disable=gl("glDisable",None,uint)
set_scissor=gl("glScissor",None,integer,integer,integer,integer)
reconstruction=program("\n#define RECON_LEVEL 2\n"+(ASSETS/"reconstruction.glsl").read_text(),True)
for method in (spatial,reconstruction,*grade_programs[:2]):
    for flip in (False,True):
        matrix=IDENTITY[:]
        if flip:matrix[5]=-.75;matrix[13]=.875
        colors={"finish_image":1,"saturation":.75,"brightness":.03,"contrast_adjust":.1,"input_w":16,"input_h":16}
        params=colors|{"tone_amount":.75,"sharpness":.75,"sharpen_mode":1,"reconstruction_strength":.75}
        w,h=83,47;origin=(7,9)
        original=draw(spatial,{"rgb_tex":noise_tex},w,h,colors,matrix=matrix,origin=origin)
        processed=draw(method,{"rgb_tex":noise_tex},w,h,params,matrix=matrix,origin=origin)
        verify(any(abs(a-b)>2 for a,b in zip(original,processed)),"The processed reference must actually change this fixture")
        enable(0x0C11);set_scissor(origin[0],origin[1],w//2,h)
        draw(spatial,{"rgb_tex":noise_tex},w,h,colors,matrix=matrix,origin=origin,read=False)
        set_scissor(origin[0]+w//2,origin[1],w-w//2,h)
        split=draw(method,{"rgb_tex":noise_tex},w,h,params,matrix=matrix,origin=origin)
        disable(0x0C11)
        verify(all(abs(split[(y*w+x)*4+k]-(original if x<w//2 else processed)[(y*w+x)*4+k])<=1
                   for y in range(h) for x in range(w) for k in range(4)),
               "Split comparison must use the same color-adjusted frame and transform on both halves")

# Bounded backward image motion improves history alignment beyond the old +/-1px local refinement.
# This controlled noise/pan fixture is a quality regression, not a claim about arbitrary games or TV speed.
flow=program((ASSETS/"fg-flow.frag").read_text());w,h=96,64
def motion_truth(shift):
    pixels=[]
    for y in range(h):
        for x in range(w):
            v=125+22*math.sin((x+shift)*.17)+18*math.cos(y*.23)+12*math.sin((x+shift)*.29+y*.19)
            if 8<x<30 and 6<y<11:v=230 if x%4<2 else 30 # stationary HUD over moving background
            pixels.extend([int(v),int(v*.92),int(v*.85),255])
    return pixels
def noisy_motion(pixels,seed):
    rng=random.Random(seed)
    return [max(0,min(255,v+rng.randint(-4,4))) if i%4<3 else 255 for i,v in enumerate(pixels)]
def motion_mse(a,b):return sum((a[i]-b[i])**2 for i in range(len(a)) if i%4<3)/(w*h*3)
motion_metrics=[]
for shift in (0,4,8,16):
    truth=motion_truth(shift);received=noisy_motion(truth,2)
    current=texture(received,w,h);previous=texture(noisy_motion(motion_truth(0),1),w,h)
    vectors=texture(None,64,36);vectors_fbo=framebuffer(vectors)
    draw(flow,{"source":previous,"history_tex":current},64,36,{"input_w":w,"input_h":h},target=vectors_fbo,read=False)
    local=draw(temporal,{"source":current,"history_tex":previous},w,h,{"strength":.35,"use_motion":0})
    aligned=draw(temporal,{"source":current,"history_tex":previous,"motion_tex":vectors},w,h,{"strength":.35,"use_motion":1})
    before,old,after=motion_mse(received,truth),motion_mse(local,truth),motion_mse(aligned,truth)
    verify(after<before,"Aligned temporal history must reduce independent noise on the moving reference")
    verify(after<=old*1.02,"Backward alignment must not regress the local-search moving reference")
    if shift==0 or shift>=8:
        verify(after<before*.50,"Temporal filter left too much noise on a high-confidence match")
    if shift==0:verify(old<before*.45,"Local motion fallback left too much static noise")
    if shift>=8:verify(after<old*.85,"Image motion must align pans beyond the legacy local-search radius")
    verify(max(abs(aligned[(y*w+x)*4+k]-received[(y*w+x)*4+k])
               for y in range(7,11) for x in range(10,29) for k in range(3))<=2,
           "The stationary high-contrast HUD must not inherit background motion")
    motion_metrics.append({"pan_px":shift,"received_mse":before,"local_history_mse":old,"aligned_history_mse":after})

# A matched sample must stay bit-exact even if its surroundings have texture.
# A failed alignment must ignore history, including near the image border.
pixels=motion_truth(0)
still=texture(pixels,w,h)
for motion in (0,1):
    stationary=draw(temporal,{"source":still,"history_tex":still,
                              "motion_tex":texture([128,128,255,255]*(64*36),64,36)},
                    w,h,{"strength":1.,"use_motion":motion})
    verify(stationary==pixels,"Unchanged texture was filtered on a center match")
past=texture(noisy_motion(pixels,7),w,h)
for code,confidence in ((128,0),(255,255),(1,255)):
    vectors=texture([code,128,confidence,255]*(64*36),64,36)
    actual=draw(temporal,{"source":still,"history_tex":past,"motion_tex":vectors},
                w,h,{"strength":1.,"use_motion":1})
    lo,hi={128:(0,w),255:(w-31,w),1:(0,31)}[code]
    verify(all(actual[(y*w+lo)*4:(y*w+hi)*4]==pixels[(y*w+lo)*4:(y*w+hi)*4] for y in range(h)),
           "Invalid motion reused the history border")

# Scene changes and uncovered borders must not drag old pictures into new source evidence.
current=texture([20,90,160,255]*(w*h),w,h);previous=texture([240,200,20,255]*(w*h),w,h)
vectors=texture([128,128,255,255]*(64*36),64,36)
cut=draw(temporal,{"source":current,"history_tex":previous,"motion_tex":vectors},w,h,{"strength":.35,"use_motion":1})
verify(cut==[20,90,160,255]*(w*h),"Scene-cut/color rejection must remain effective with image motion")
report_dir=root/"app/build/reports/reconstruction";report_dir.mkdir(parents=True,exist_ok=True)
(report_dir/"motion-history-quality.json").write_text(json.dumps({"scope":"controlled synthetic pan/noise/HUD; Mesa pixels, not device performance", "cases":motion_metrics},indent=2))

report=f"GLES2 treatment: {checks} shader/flat-color/HUD/transform/comparison/temporal/half-float-CNN checks passed.\n"
output=root/"app/build/reports/dashboard/image-treatment-validation.txt";output.parent.mkdir(parents=True,exist_ok=True);output.write_text(report)
print(report,end="")
terminate(display)
