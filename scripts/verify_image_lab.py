#!/usr/bin/env python3
"""Execute the shipped original GLES shaders: residuals/HUD, supersampling and motion midpoint.

Synthetic fixtures only. Mesa correctness/quality checks do not measure Android performance.
"""
from gles_test_context import *
import math

assets=root/'app/src/main/assets/enhancement'
vertex='attribute vec2 pos;varying vec2 tc;void main(){gl_Position=vec4(pos,0.,1.);tc=pos*.5+.5;}'
active=gl('glActiveTexture',None,uint)
gen_fbo=gl('glGenFramebuffers',None,integer,C.POINTER(uint))
bind_fbo=gl('glBindFramebuffer',None,uint,uint)
attach=gl('glFramebufferTexture2D',None,uint,uint,uint,uint,integer)
status=gl('glCheckFramebufferStatus',uint,uint)
get_error=gl('glGetError',uint)
delete_tex=gl('glDeleteTextures',None,integer,C.POINTER(uint))
delete_fbo=gl('glDeleteFramebuffers',None,integer,C.POINTER(uint))
vertices=(C.c_float*8)(-1,-1,1,-1,-1,1,1,1)
checks=0
def verify(ok,message):
    global checks
    assert ok,message
    checks+=1
def program(name,prefix=""):
    return fragment_program(prefix+(assets/name).read_text())
def fragment_program(source, vertex=vertex):
    p=create_program();attach_shader(p,compile_source(0x8B31,vertex));attach_shader(p,compile_source(0x8B30,source))
    bind_attribute(p,0,b'pos');link_program(p);ok=integer();program_status(p,0x8B82,C.byref(ok))
    if not ok.value:
        log=C.create_string_buffer(8192);program_log(p,len(log),None,log);raise AssertionError(log.value.decode())
    return p
def texture(data,w,h):
    t=uint();gen_textures(1,C.byref(t));active(0x84C0);bind_texture(0x0DE1,t)
    for key,value in [(0x2801,0x2601),(0x2800,0x2601),(0x2802,0x812F),(0x2803,0x812F)]:tex_parameter(0x0DE1,key,value)
    raw=(C.c_ubyte*len(data))(*data) if data is not None else None
    tex_image(0x0DE1,0,0x1908,w,h,0,0x1908,0x1401,raw)
    return t.value
def draw(p,textures,w,h,params=None,*,target=None):
    if target is None: target=texture(None,w,h)
    f=uint();gen_fbo(1,C.byref(f));bind_fbo(0x8D40,f);attach(0x8D40,0x8CE0,0x0DE1,target,0)
    assert status(0x8D40)==0x8CD5
    use_program(p);viewport(0,0,w,h)
    params={'saturation':1.,'brightness':0.,'contrast_adjust':0.,'protection':0,'comparison':0,'gate_scene':0,'graded_sdr':0,'reduced_search':0,
            'frame_size':(w,h),'stage_size':(w,h),'output_size':(w,h)}|(params or {})
    for key,value in params.items():
        u=uniform_location(p,key.encode())
        if isinstance(value,tuple):uniform2f(u,*value)
        elif isinstance(value,int):uniform1i(u,value)
        else:uniform1f(u,value)
    for i,(name,t) in enumerate(textures.items()):
        active(0x84C0+i);bind_texture(0x0DE1,t);uniform1i(uniform_location(p,name.encode()),i)
    vertex_pointer(0,2,0x1406,0,0,vertices);enable_attribute(0);draw_arrays(5,0,4)
    assert get_error()==0,'GL error'
    result=(C.c_ubyte*(w*h*4))();read_pixels(0,0,w,h,0x1908,0x1401,result)
    delete_fbo(1,C.byref(f))
    return target,list(result)
def rgba(values):return [channel for v in values for channel in (v,v,v,255)]
def mse(a,b,margin,w,h):
    ids=[4*(y*w+x)+c for y in range(margin,h-margin) for x in range(margin,w-margin) for c in range(3)]
    return sum((a[i]-b[i])**2 for i in ids)/len(ids)

composite=program('lab-composite.frag');flow=program('fg-flow.frag');interpolate=program('fg-interpolate.frag');signature=program('fg-signature.frag')
checks+=4
w,h=128,96
flat=[82,117,149,255]*(w*h);base=texture(flat,w,h)
_,out=draw(composite,{'source':base,'processed':base},w,h)
verify(max(abs(a-b) for a,b in zip(out,flat))<=1,'Flat field/color changed')
damaged=texture([0,255,0,255]*(w*h),w,h)
_,original=draw(composite,{'source':base,'processed':damaged},w,h,{'comparison':1})
verify(max(abs(a-b) for a,b in zip(original,flat))<=1,'Original comparison not exact')
_,split=draw(composite,{'source':base,'processed':damaged},w,h,{'comparison':2})
verify(all(abs(split[4*(y*w+x)+c]-flat[4*(y*w+x)+c])<=1 for y in range(h) for x in range(w//2) for c in range(3)),'Split reference half changed')
_,bounded=draw(composite,{'source':base,'processed':damaged},w,h)
verify(max(abs(bounded[i]-flat[i]) for i in range(len(flat)) if i%4!=3)<=14,'Residual escaped luma/chroma bounds')
graded=[86,135,179,255]*(w*h)
_,kept=draw(composite,{'source':base,'processed':texture(graded,w,h)},w,h,{'graded_sdr':1,'protection':1})
verify(max(abs(a-b) for a,b in zip(kept,graded))<=1,'Lab activation clipped the SDR grade on a flat field')
_,protected=draw(composite,{'source':base,'processed':damaged},w,h,{'protection':2})
verify(all(abs(protected[4*(y*w+x)+c]-flat[4*(y*w+x)+c])<=1 for y in range(3,15) for x in range(3,18) for c in range(3)),'Corner HUD was modified')
# An asymmetric top/bottom mask has four feathered rectangles. The folded
# shader must preserve both the near-edge falloff and the different widths.
def ramp01(x):
    v=max(0.,min(1.,x))
    return v*v*(3.-2.*v)


def corner_box(x,y,left,bottom,right,top):
    def edge(t):return ramp01((t+.015)/.03)
    return edge(x-left)*edge(y-bottom)*edge(right-x)*edge(top-y)


def guarded(x,y):
    boxes=((0,.74,.30,1),(.70,.74,1,1),(0,0,.35,.25),(.65,0,1,.25))
    return max(corner_box((x+.5)/w,(y+.5)/h,*box) for box in boxes)


for row in range(h):
    for col in range(w):
        weight=guarded(col,row)
        at=4*(row*w+col)
        for channel in range(at,at+3):
            expected=bounded[channel]*(1.-weight)+flat[channel]*weight
            assert abs(protected[channel]-expected)<=1, (col,row,channel%4,weight,protected[channel],expected)
checks+=1

_,sample=draw(signature,{'source':base},32,18,{'frame_size':(w,h)})
verify(max(sample[::4])-min(sample[::4])<=1,'Luma signature not stable')

# A small raw error should be reduced without canceling the grade across the
# entire patch. A sharp line and the original half of a comparison stay intact.
for level in (44,178):
    raw=rgba([level+(12 if (x,y)==(48,32) else 0)+(44 if x==76 else 0)
              for y in range(h) for x in range(w)])
    processed=[v if i%4==3 else v+13 for i,v in enumerate(raw)]
    src=texture(raw,w,h)
    graded_tex=texture(processed,w,h)
    dot=4*(32*w+48)
    line=4*(32*w+76)
    _,out=draw(composite,{'source':src,'processed':graded_tex},w,h,{'graded_sdr':1})
    verify(out[0]==level+13 and out[dot]<processed[dot], 'Low-contrast speck survived lab cleanup')
    verify(out[line]==processed[line], 'Cleanup blurred a coherent line')
    _,out=draw(composite,{'source':src,'processed':graded_tex},w,h,{'graded_sdr':1,'comparison':2})
    verify(out[dot]==raw[dot], 'Cleanup leaked into the unprocessed half')

# Actual output-grid reconstruction. Use two independently sampled grids,
# not a resized copy of the previous output, as input to the motion shader.
motion_grid=program('lab-flow.frag')
resolve=program('lab-composite.frag','#define LAB_TEMPORAL 1\n')
checks+=2
def temporal_pair(before,now,treated,iw,ih,ow,oh,extra=None):
    field,motion=draw(motion_grid,{'source':now,'history_tex':before},64,36,{'frame_size':(iw,ih)})
    args={'source':now,'processed':treated,'history_tex':before,'flow_tex':field}
    _,out=draw(resolve,args,ow,oh,{'frame_size':(iw,ih),'stage_size':(ow,oh),
                                  'protection':1,'scaler_only':1}|(extra or {}))
    return out,motion
tw,th=128,72
def plane(v):return texture(rgba([v]*(tw*th)),tw,th)
white,black=plane(224),plane(32)
_,cutfield=draw(motion_grid,{'source':white,'history_tex':black},64,36,{'frame_size':(tw,th)})
verify(max(cutfield[2::4])==0,'Motion confidence on a cut')
cut,_=temporal_pair(black,white,white,tw,th,tw,th)
verify(cut==rgba([224]*(tw*th)),'Previous frame leaked across a cut')
flat=rgba([176]*(tw*th))
stationary=texture(flat,tw,th)
shifted,_=temporal_pair(plane(182),stationary,stationary,tw,th,tw,th)
verify(shifted==flat,'Uniform exposure change dragged the old scene into the output')
noise=flat[:]
for x,y in ((43,30),(79,38),(23,9)):
    index=4*(tw*y+x)
    noise[index:index+3]=[186]*3
noisy=texture(noise,tw,th)
noiseless,_=temporal_pair(stationary,noisy,noisy,tw,th,tw,th)
verify(mse(noiseless,flat,3,tw,th)<mse(noise,flat,3,tw,th)*.85,'No reduction of intermittent bright specks')
# Adjacent motions of +4 and -4 cancel in the mean. Their second moment
# still marks the boundary as unsafe, even for a close match in brightness.
divergent=texture([128,128,255,32]*(64*36),64,36)
_,untrusted=draw(resolve,{'source':noisy,'processed':noisy,'history_tex':stationary,'flow_tex':divergent},
                 tw,th,{'scaler_only':1})
verify(untrusted==noise,'Blended vectors leaked history across opposing motion')
reveal,_=temporal_pair(noisy,stationary,stationary,tw,th,tw,th)
verify(reveal==flat,'A vanished speck left a trail')
split,_=temporal_pair(stationary,noisy,white,tw,th,tw,th,{'scaler_only':0,'comparison':2,'graded_sdr':1})
verify(all(split[4*(y*tw+x)]==noise[4*(y*tw+x)] for y in range(th) for x in range(tw//2)),
       'Temporal resolve reached original side of split')
# Current pixel centers and history differ by half a texel. Real output points
# between current samples should recover detail from the reprojected phase.
def pattern(x,y):
    return round(158+10*math.sin(1.10*x)+4*math.sin(.153*x)+6*math.sin(.28*y))
def field(shift,scale=1):
    return rgba([pattern((x+.5)/scale+shift,(y+.5)/scale)
                 for y in range(th*scale) for x in range(tw*scale)])
now=texture(field(0),tw,th);before=texture(field(.5),tw,th)
ow,oh=tw*2,th*2
up,standard=draw(composite,{'source':now,'processed':now},ow,oh,
                 {'frame_size':(tw,th),'scaler_only':1})
resolved,vectors=temporal_pair(before,now,up,tw,th,ow,oh)
truth=field(0,2)
aligned=sum(1 for v in vectors[::4] if abs(v-120)<=5)
verify(aligned>64*36*.40,f'Wrong subpixel motion sign or magnitude: {aligned}')
verify(mse(resolved,truth,6,ow,oh)<mse(standard,truth,6,ow,oh),'Output phase did not improve the subpixel pan')
# Graded modes also refine the phase at an enlarged presentation size.
params={'frame_size':(tw,th),'scaler_only':0,'graded_sdr':1,'protection':1}
_,cinema=draw(composite,{'source':now,'processed':up},ow,oh,params)
cinema_history,_=temporal_pair(before,now,up,tw,th,ow,oh,params)
verify(mse(cinema_history,truth,6,ow,oh)<min(mse(cinema,truth,6,ow,oh),mse(standard,truth,6,ow,oh)),
       'Scaled SDR treatment lost the detail resolved by motion')
# Reusing a real motion field must never damage a stationary reticle.
hud=field(0)
for y in range(12,56):
    for x in (48,49):hud[4*(tw*y+x):4*(tw*y+x)+3]=[252,250,248]
src=texture(hud,tw,th)
actual,_=temporal_pair(before,src,src,tw,th,tw,th)
verify(all(actual[4*(tw*y+48):4*(tw*y+50)]==hud[4*(tw*y+48):4*(tw*y+50)]
           for y in range(12,56)), 'History changed thin HUD edges')

# At 3:2 scaling, bilinear sampling spreads one isolated source error over
# several output pixels. Include a thin stroke and a uniform grade in the test.
def enlarged_patch():
    ow,oh=tw*3//2,th*3//2
    src=texture(rgba([176+(26 if (x,y)==(44,32) else 0)+(62 if x==76 else 0)
                      for y in range(th) for x in range(tw)]),tw,th)
    stage,uncorrected=draw(composite,{'source':src,'processed':src},ow,oh,
                           {'frame_size':(tw,th),'scaler_only':1})
    args={'source':src,'processed':stage}
    _,spatial=draw(composite,args,ow,oh,{'frame_size':(tw,th),'graded_sdr':1,'protection':1,'scaler_only':0})
    out,_=temporal_pair(src,src,stage,tw,th,ow,oh,{'scaler_only':0,'graded_sdr':1})
    dot=4*(48*ow+66)
    stroke=4*(48*ow+114)
    for corrected in (spatial,out):
        verify(176<corrected[dot]<=uncorrected[dot]-4, 'Enlarged bright compression spike survived')
        verify(corrected[stroke]==uncorrected[stroke] and corrected[0]==176,
               'Enlarged SDR grade blurred a stroke or shifted a flat patch')
enlarged_patch()

# Exact 2x resolve against a manually averaged high-resolution checker pattern.
source=texture(rgba([100]*(32*24)),32,24)
high=rgba([80 if (x+y)%2 else 120 for y in range(48) for x in range(64)])
hi=texture(high,64,48)
_,reduced=draw(composite,{'source':source,'processed':hi},32,24,{'frame_size':(32,24),'stage_size':(64,48)})
linear=lambda v: ((v/255+.055)/1.055)**2.4
expected=round((1.055*((linear(80)+linear(120))*.5)**(1/2.4)-.055)*255)
verify(max(abs(x-expected) for x in reduced[::4])<=1,'Supersampling resolve is not the linear-light 2x2 average')

# Textured pan of eight pixels: the midpoint must match a four-pixel pan,
# outperforming a ghosted A/B blend in the interior. Source images are synthetic.
def image(shift, dy=0):
    values=[]
    for y in range(h):
        for x in range(w):
            u=x-shift
            v=y-dy
            values.append(round(125+35*math.sin(u*.21)+24*math.cos(v*.19)+18*math.sin((u+v)*.33)))
    return rgba(values)
guide = program('fg-guide.frag')
seed = program('fg-seed.frag')
refine = program('fg-refine.frag')
consensus = program('fg-consensus.frag')
checks += 4

def motion_field(previous, current, size, coarse, reduced=0, mask=None, source_size=(w,h)):
    # Mirror MotionGuide and drawMidpoint. Offsets stay in source units.
    dims = tuple(min(n, max(floor, n//4)) for n, floor in zip(size, (64, 48)))
    fine = tuple(n*2 for n in coarse)
    params = dict(frame_size=source_size, grid=coarse, reduced_search=reduced, gate_scene=int(mask is not None))
    old, _ = draw(guide, {'source': previous}, *dims, params)
    new, _ = draw(guide, {'source': current}, *dims, params)
    pair = {'source': new, 'history_tex': old}
    if mask is not None:
        pair['scene_mask'] = mask
    seeds, seed_data = draw(seed, pair, *coarse, params)
    matched, matches = draw(refine, pair | {'flow_forward': seeds}, *fine, params)
    vectors, field = draw(consensus, {'source': matched}, *fine, params)
    delete_tex(4, (uint*4)(old,new,seeds,matched))
    return vectors, (seed_data,matches,field)

def midpoint_inputs(left, right, vectors):
    return {'history_tex': left, 'source': right, 'flow_forward': vectors}

a=image(0);b=image(8);reference=image(4)
ta=texture(a,w,h);tb=texture(b,w,h)
ff,_ = motion_field(ta, tb, (w,h), (64,36))
_,middle=draw(interpolate,midpoint_inputs(ta,tb,ff),w,h)
blend=[round((x+y)/2) for x,y in zip(a,b)]
motion_error=mse(middle,reference,20,w,h);blend_error=mse(blend,reference,20,w,h)
verify(motion_error<blend_error*.35,f'Midpoint worse than a blend: motion={motion_error}, blend={blend_error}')
verify(motion_error<25,f'Motion mismatch: {motion_error}')
_,hud=draw(interpolate,midpoint_inputs(ta,tb,ff),w,h,{'protection':2})
verify(all(abs(hud[4*(y*w+x)+c]-b[4*(y*w+x)+c])<=1 for y in range(3,15) for x in range(3,18) for c in range(3)),'Generated frame damaged protected HUD')
# Invalid/inconsistent vectors retain the newest image instead of ghosting.
bad=texture([255,255,0,255]*(64*36),64,36)
_,fallback=draw(interpolate,midpoint_inputs(ta,tb,bad),w,h)
verify(max(abs(x-y) for x,y in zip(fallback,b))<=1,'Uncertain flow did not preserve latest source')
# Lower interpolation tiers compute motion and synthesize on a smaller texture.
# Presentation samples that texture at the original output dimensions.
def resample(tex,w,h):
    scaled,_=draw(composite,{'source':tex,'processed':tex},w,h,{'comparison':1})
    return scaled

for work_w,work_h,flow_w,flow_h in [(86,64,48,27),(64,48,32,18)]:
    small_a=resample(ta,work_w,work_h)
    small_b=resample(tb,work_w,work_h)
    params={'frame_size':(w,h)}
    vectors,_ = motion_field(small_a, small_b, (work_w,work_h), (flow_w,flow_h))
    generated,_ = draw(interpolate,midpoint_inputs(small_a,small_b,vectors),work_w,work_h,params)
    _,shown=draw(composite,{'source':generated,'processed':generated},w,h,{'comparison':1})
    reduced_error=mse(shown,reference,20,w,h)
    verify(reduced_error<min(25,blend_error*.35),f'Reduced {work_w}x{work_h} motion tier lost the pan: {reduced_error}')
# Exercise the display-limit fallback at the compact working size. Long pans
# still need the extended candidates, and flat pixels must choose zero motion.
fast_flow = program('fg-flow.frag', '#define FG_FAST_SEARCH 1\n')
def compact_pan(reduced, source_tex):
    params = {'frame_size': (w,h)}
    vectors,_ = motion_field(small_a, source_tex, (64,48), (32,18), reduced)
    generated,_ = draw(interpolate,midpoint_inputs(small_a,source_tex,vectors),64,48,params)
    _, shown = draw(composite, {'source': generated, 'processed': generated}, w, h, {'comparison': 1})
    return shown

for shift in (-32, -24, -8, 4, 8, 12, 16, 24, 32):
    expected = image(shift // 2)
    source_tex = resample(texture(image(shift), w, h), 64, 48)
    fast = compact_pan(1, source_tex)
    full = compact_pan(0, source_tex)
    # Score only the overlapping region here. Check the uncovered border below.
    margin = max(20, abs(shift) + 4)
    error = mse(fast, expected, margin, w, h)
    verify(error < 25, f'Fast search lost the {shift} px pan: {error}')
    verify(mse(full, expected, margin, w, h) < 25, f'Full search lost the {shift} px pan')
    # The uncovered edge has no valid match. Compare to the full search there as well.
    border = [4*(y*w+x) for y in range(h) for x in range(w) if x < margin or x >= w-margin]
    def edge_error(pixels):
        return sum((pixels[i]-expected[i])**2 for i in border)/len(border)
    verify(edge_error(fast) <= 1.05*edge_error(full)+1, f'Edge regression on {shift} px pan')
_, flat = draw(fast_flow, {'history_tex': ta, 'source': ta}, 32, 18, {'frame_size': (w, h)})
verify(all(flat[i:i+3] == [128,128,255] for i in range(0,len(flat),4)),
       'A repeated frame must select the zero vector with full confidence')
# Display-limit history textures use CLAMP_TO_EDGE, including on the lower tier.
# Verify all 576 luma cells in row order and compare both directions of motion
# and every reconstructed pixel, including the first/last rows and columns.
display_prefix = '#define FG_DISPLAY_LIMIT 1\n'
packed = program('fg-signature.frag', display_prefix)
limit_midpoint = program('fg-interpolate.frag', display_prefix)
es3 = '#version 300 es\n'
midpoint_vertex = es3 + vertex.replace('attribute ', 'in ').replace('varying ', 'out ')
exact_midpoints = [fragment_program(es3 + prefix + (assets/'fg-interpolate.frag').read_text(), midpoint_vertex)
                   for prefix in ('', display_prefix)]
# A moving red marker can uncover green with the same luma. Supply a deliberately
# overconfident stationary field. Even single-pixel particles must not leave a
# trail or inherit the previous color when luminance alone would accept a blend.
def markers(shift):
    pixels = []
    for y in range(h):
        for x in range(w):
            u = x - shift
            red = (12 <= u < 40 and 10 <= y < 46) or (u + 11*y) % 73 == 0
            pixels.extend((255, 0, 0, 255) if red else (0, 130, 0, 255))
    return pixels

stationary_vectors = texture([128, 128, 255, 255] * (32*18), 32, 18)
layers = [markers(shift) for shift in (0, 24)]
textures = [texture(layer, w, h) for layer in layers]
for midpoint in (interpolate, limit_midpoint):
    for i in (0, 1):
        for hud_mode in (0, 1, 2):
            _, out = draw(midpoint, midpoint_inputs(textures[1-i], textures[i], stationary_vectors),
                          w, h, {'frame_size': (w,h), 'protection': hud_mode})
            verify(max(abs(x-y) for x,y in zip(out, layers[i])) <= 1,
                   'Color from a previous marker crossed a same-luma occlusion')
# Native 30 fps keeps the full grid. On returning to CPU detection the renderer
# writes and reads only the first 8 columns of that same allocation.
grid = texture([197] * (32*18*4), 32, 18)
for source in (ta, tb, small_a, small_b, *textures):
    plain_id, plain = draw(signature, {'source': source}, 32, 18)
    packed_id, cells = draw(packed, {'source': source}, 8, 18)
    _, reused = draw(packed, {'source': source}, 8, 18, target=grid)
    verify(cells == reused == plain[::4], 'Packed signature changed motion evidence')
    _, full = draw(signature, {'source': source}, 32, 18, target=grid)
    verify(full == plain, 'Returning to native cadence retained a packed cell')
    delete_tex(2,(uint*2)(plain_id,packed_id))
delete_tex(1,C.byref(uint(grid)))
for reduced, search, previous, current, size in (
        (False, flow, ta, tb, (w, h)), (False, flow, small_a, small_b, (64, 48)),
        (True, fast_flow, small_b, small_a, (64, 48))):
    limit_flow = program('fg-flow.frag', display_prefix + ('#define FG_FAST_SEARCH 1\n' if reduced else ''))
    params = {'frame_size': (w, h)}
    vectors = {}
    for name, left, right in (('flow_forward', previous, current), ('flow_backward', current, previous)):
        textures = {'history_tex': left, 'source': right}
        _, original = draw(search, textures, 32, 18, params)
        vectors[name], actual = draw(limit_flow, textures, 32, 18, params)
        verify(actual == original, f'Display-limit {name} changed edge sampling at {size}')
    stable,_ = motion_field(previous, current, size, (32,18), int(reduced))
    for protection in (0, 1, 2):
        textures = midpoint_inputs(previous, current, stable)
        settings = params | {'protection': protection}
        _, original = draw(interpolate, textures, *size, settings)
        _, actual = draw(limit_midpoint, textures, *size, settings)
        verify(actual == original, f'Display-limit changed protection {protection} at {size}')
        for exact in exact_midpoints:
            output, fetched = draw(exact, textures, *size, settings)
            verify(max(abs(a-b) for a,b in zip(fetched, original)) <= 1,
                   f'Integer pixel fetch changed HUD or orientation at {size}, protection {protection}')
            delete_tex(1,C.byref(uint(output)))
# Switching the thermal budget must not require a new program or leave the
# next full search stuck on the limited grid. Use off-axis motion so the
# reference fields actually differ. Check both source orders and both paths.
# Keep the exhaustive coarse search as a test oracle. Both compiled variants
# must agree with it, including the winning vector on tied costs.
flow_source = (assets/'fg-flow.frag').read_text()
begin = flow_source.index("\n",flow_source.index(" if(score==0.)"))
end = flow_source.index(" for(int step=", begin)
grid_reference = flow_source[:begin] + """
 for(int y=-4;y<=4;y++)for(int x=-4;x<=4;x++){
  if(x==0 && y==0)continue;
  if(reduced_search && (x>2 || x< -2 || y>2 || y< -2) && x!=0 && y!=0 && x!=y && x!= -y)continue;
  vec2 v=vec2(float(x),float(y))*8.;
  float c=cost(v),rank=c+length(v)*.000025;
  if(rank<score){score=rank;bestCost=c;best=v;}
 }
""" + flow_source[end:]
oblique = texture(image(24,8),w,h)
diagonal = texture(image(-24,24),w,h)
axial = texture(image(0,-32),w,h)
for prefix in ("", display_prefix):
    dynamic = program("fg-flow.frag", prefix)
    compact = program("fg-flow.frag", prefix + "#define FG_FAST_SEARCH 1\n")
    full = fragment_program(prefix + grid_reference)
    for other in (oblique,diagonal,axial,ta):
        for reduced in (0,1):
            params = {"frame_size":(w,h),"reduced_search":reduced}
            textures = {"source":other,"history_tex":ta}
            _, expected = draw(full,textures,48,27,params)
            _, actual = draw(dynamic,textures,48,27,params)
            verify(expected == actual, "Motion grid disagrees with exhaustive reference")
    for before, after in ((ta, oblique), (oblique, ta)):
        params = {"frame_size": (w,h)}
        textures = {"source": after, "history_tex": before}
        _, wide = draw(full,textures,32,18,params)
        _, narrow = draw(compact,textures,32,18,params)
        verify(wide != narrow, "Insufficient motion to test the two search patterns")
        for limited in (0,1,1,0):
            _, vectors = draw(dynamic,textures,32,18,params | {"reduced_search":limited})
            verify(vectors == (narrow if limited else wide), "Thermal flow failed to change or recover")
# For native 30 fps the scene decision stays in a GPU texture. The same mask
# skips flow work and makes the midpoint hold the previous frame across a cut.
scene=program('fg-motion-gate.frag')
checks+=1
thumb_a,_=draw(signature,{'source':ta},32,18,{'frame_size':(w,h)})
thumb_b,_=draw(signature,{'source':tb},32,18,{'frame_size':(w,h)})
thumb_white=texture([255,255,255,255]*(32*18),32,18)
mask_pan,pan=draw(scene,{'history_tex':thumb_a,'source':thumb_b},1,1)
mask_cut,cut=draw(scene,{'history_tex':thumb_a,'source':thumb_white},1,1)
_,still=draw(scene,{'history_tex':thumb_a,'source':thumb_a},1,1)
verify(pan[0]==255 and cut[0]==0 and still[0]==0,'GPU scene gate did not distinguish movement, cuts and still images')
dark=texture([22,22,22,255]*(32*18),32,18)
for changed,delta,expected in ((4,5,255),(1,6,0),(32,0,0)):
    low=texture([v for y in range(18) for x in range(32)
                 for v in [22+(delta if x<changed else 0)]*3+[255]],32,18)
    _,mask=draw(scene,{'history_tex':dark,'source':low},1,1)
    verify(mask[0]==expected,'Slow motion must be distinguished from sparse noise in dim scenes')
params={'frame_size':(w,h),'gate_scene':1}
_,masked_flow=draw(flow,{'history_tex':ta,'source':tb,'scene_mask':mask_cut},64,36,params)
verify(all(masked_flow[i:i+3]==[128,128,0] for i in range(0,len(masked_flow),4)),
       'The flow shader did not skip a rejected scene')
_, blocked = motion_field(ta,tb,(w,h),(64,36),mask=mask_cut)
for level in blocked:
    verify(all(level[i:i+3]==[128,128,0] for i in range(0,len(level),4)),
           'A rejected scene supplied a motion estimate')
_,masked_cut=draw(interpolate,midpoint_inputs(ta,tb,ff) | {'scene_mask':mask_cut},
                  w,h,params)
verify(max(abs(x-y) for x,y in zip(masked_cut,a))<=1,'Scene cut crossed the previous frame')
_,masked_pan=draw(interpolate,midpoint_inputs(ta,tb,ff) | {'scene_mask':mask_pan},
                  w,h,params)
verify(mse(masked_pan,reference,20,w,h)<min(25,blend_error*.35),'GPU scene gate masked stable motion')
# Exercise both sides of the 48 px search border. The two planes move in
# opposite directions, with a fixed reticle and a changing corner counter.
def layered_motion():
    width, height = 384, 216
    size = (width, height)
    def layer(phase):
        values = []
        for y in range(height):
            for x in range(width):
                left = x < width//2
                u = x-phase*(12 if left else -5.25)
                v = y-phase*(0 if left else 3.5)
                value = round(122 + 36*math.sin(u*.13) + 30*math.cos(v*.21)
                              + 22*math.sin((u+v)*.27) + 13*math.cos((u-2*v)*.091))
                if (x==112 and 83<=y<125) or (y==104 and 89<=x<134):
                    value = 250
                if y<24 and 34<=x<38:
                    value = 252 if phase==2 else 12
                values.append(value)
        return rgba(values)
    first, truth, last = (layer(i) for i in (0,1,2))
    left, right = texture(first,*size), texture(last,*size)
    blend = [(a+b)//2 for a,b in zip(first,last)]
    results = []
    for limited in (0,1,1,0):
        field, stages = motion_field(left, right, size, (32,18), limited, source_size=size)
        output, generated = draw(interpolate, midpoint_inputs(left,right,field), *size, {'protection':1})
        results.append((stages, generated))
        delete_tex(2,(uint*2)(field,output))
        for x0, x1 in ((40,155), (225,343)):
            indices = [4*(y*width+x) for y in range(36,180) for x in range(x0,x1)]
            def error(pixels):
                return sum(abs(pixels[i]-truth[i]) for i in indices)/len(indices)
            verify(error(generated)<.55*min(error(last),error(blend)),
                   f'Lost the independent layer at {x0}, reduced={limited}, errors={error(generated),error(last),error(blend)}')
        for points in ([(112,y) for y in range(83,125)]+[(x,104) for x in range(89,134)],
                       [(x,y) for x in range(34,38) for y in range(24)]):
            verify(all(abs(generated[4*(y*width+x)]-last[4*(y*width+x)])<=1 for x,y in points),
                   'Auto protection damaged a fixed reticle or a changing counter')
    verify(results[0][0][0]!=results[1][0][0], 'Thermal fixture did not change search candidates')
    verify(results[0]==results[3] and results[1]==results[2], 'Thermal recovery retained a stale field')
    still, repeated = motion_field(left, left, size, (32,18), source_size=size)
    verify(all(repeated[-1][i:i+3]==[128,128,0] for i in range(0,len(repeated[-1]),4)),
           'A stationary field requested a warp')
    delete_tex(3,(uint*3)(left,right,still))

layered_motion()

# One isolated, high-confidence motion surrounded by a stationary field
# cannot drag valid samples toward the outlier after bilinear filtering.
noisy = [128,128,255,255]*(64*36)
off = 4*(18*64+32)
noisy[off:off+2] = [192,136]
_, rejected = draw(consensus, {'source':texture(noisy,64,36)},64,36,{'grid':(32,18)})
verify(rejected[off:off+3]==[128,128,0], 'Isolated false motion survived consensus')

report={'checks':checks,'failures':0,'renderer':get_string(0x1F01).decode(),'motion_midpoint_mse':motion_error,'naive_blend_mse':blend_error,
        'scope':'synthetic GLES correctness and quality; not Android device FPS or latency'}
out=root/'app/build/reports/image-lab';out.mkdir(parents=True,exist_ok=True)
(out/'quality.json').write_text(json.dumps(report,indent=2)+'\n')
print(json.dumps(report,indent=2))
