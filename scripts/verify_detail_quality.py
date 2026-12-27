#!/usr/bin/env python3
"""Controlled edge, detail, color and motion checks on the shipping GLES sources."""
from treatment_test_context import ASSETS, program, texture, draw, expand_detail

N = 32
MID = N // 2
INDEX = (MID * N + MID) * 4


def image(color):
    return [v for y in range(N) for x in range(N) for v in (*color(x, y), 255)]


def gray(level):
    return image(lambda x, y: (level(x, y),) * 3)


def tex(pixels):
    return texture(pixels, N, N)


def apply(shader, pixels, **options):
    return draw(shader, {"rgb_tex": tex(pixels)}, N, N, {"finish_image": 1, "selective": 1, **options})


def error(actual, expected):
    return max(abs(x - y) for x, y in zip(actual, expected))


def edge_tests():
    source = (ASSETS / "spatial.glsl").read_text()
    native = program(source, True)
    fsr = program(expand_detail((ASSETS.parent / "fsr1/rcas.frag").read_text()))
    # Split planes and a continuous ramp both have a gradient. Only one has a step.
    step = gray(lambda x, y: 44 if x < MID else 202)
    ramp = gray(lambda x, y: 62 + 4 * x)
    for mode in range(3):
        def sharpen(pixels):
            return apply(native, pixels, sharpness=1., sharpen_mode=mode)

        halo = error(sharpen(step), step)
        print(f"Native sharpening {mode} | peak step halo {halo} codes")
        assert halo <= (4 if mode == 0 else 2)
        assert error(sharpen(ramp)[INDEX:INDEX+4], ramp[INDEX:INDEX+4]) <= 1

    for method in (1, 2):
        result = draw(fsr, {"source_tex": tex(step)}, N, N, dict(
            rcas_strength=1., adaptive_amount=1., sharpening_mode=method, simple_sharpness=1.))
        print(f"FSR adaptive {method} | peak step halo {error(result, step)} codes")
        assert 0 < error(result, step) <= 3

    # Restore a blurred woven pattern, with no blank or clipped samples.
    for amplitude in (0, 2, 4, 6, 8, 10):
        wave = (-1, 0, 1, 0)
        weave = gray(lambda x, y: 128 + (20-amplitude)*wave[x % 4] + amplitude*wave[y % 4])
        sharpened = apply(native, weave, sharpness=1., sharpen_mode=0, auto_filter=.2)
        # At symmetric crossings the four taps are identical, just as with
        # a single speck. Measure contrast over the pattern, including its flanks.
        contrast = max(sharpened[::4]) - min(sharpened[::4])
        assert 36 <= contrast <= 72, f"Unexpected peak range {contrast} on a 40-code texture"
        before = sum(abs(v - 128) for v in weave[::4])
        after = sum(abs(v - 128) for v in sharpened[::4])
        assert 1.2 * before < after < 1.8 * before, "Missing or excessive texture enhancement"

    # A real thin stroke remains distinguishable from a lone coding error.
    ridge = gray(lambda x, y: 172 + 12 * (x == MID))
    filtered = apply(native, ridge, auto_filter=1.)
    print(f"Automatic filters | 12-code stroke retains {filtered[INDEX]-172} codes")
    assert filtered[INDEX] == ridge[INDEX]
    spot = gray(lambda x, y: 172 + 12 * (x == MID and y == MID))
    assert 172 < apply(native, spot, auto_filter=.45)[INDEX] < 184
    for level in (1, 2, 3):
        shader = program(f"\n#define RECON_LEVEL {level}\n" + (ASSETS / "reconstruction.glsl").read_text(), True)
        single = apply(shader, spot, reconstruction_strength=1.)
        real = apply(shader, ridge, reconstruction_strength=1.)
        print(f"Reconstruction {level} | isolated residual {single[INDEX]-172}, stroke {real[INDEX]-172}")
        assert 172 <= single[INDEX] <= 180 and real[INDEX] >= 183
    for grade in (0., 1., 2.):
        shader = program("\n#define SDR_TONE 1\n" + source, True)
        params = dict(tone_amount=1., cinema=grade, sharpness=1., sharpen_mode=0, auto_filter=.3)
        plain = apply(shader, gray(lambda x, y: 172), **params)
        single = apply(shader, spot, **params)
        line = apply(shader, gray(lambda x, y: 172 + 22 * (x == MID)), **params)
        assert 0 < single[INDEX] - plain[INDEX] <= 12
        assert line[INDEX] - plain[INDEX] >= 18


def filter_tests():
    native = program((ASSETS / "spatial.glsl").read_text(), True)
    # A quantized plane next to a bright object. One pair crosses the object.
    field = gray(lambda x, y: 211 if x > MID+5 else 118 + 6 * (y < MID))
    debanded = apply(native, field, deband=1.)
    print(f"Debanding beside a bright contour | {field[INDEX]} -> {debanded[INDEX]}")
    assert 118 < debanded[INDEX] <= 121
    assert debanded[INDEX+8*4] == 211
    noisy = gray(lambda x, y: 80 + 9 * (x >= MID))
    assert apply(native, noisy, cleanup=1.)[INDEX] < noisy[INDEX]
    crossing = gray(lambda x, y: 80 + 9 * (x >= MID) + 80 * (y > MID))
    assert apply(native, crossing, cleanup=1.)[INDEX] == crossing[INDEX]
    # Debanding and deblocking use the same decoded center. Their
    # corrections must not add up and reverse a weak edge.
    for step in (5, 6, 8, 10):
        for sign in (-1, 1):
            field = gray(lambda x, y: 112 + sign * step * (x >= MID))
            clean, bands, combined = (apply(native, field, **params) for params in (
                dict(cleanup=1.), dict(deband=1.), dict(cleanup=1., deband=1.)))
            for p in (INDEX-4, INDEX):
                assert min(clean[p], bands[p]) <= combined[p] <= max(clean[p], bands[p])
            assert (combined[INDEX] - combined[INDEX-4]) * sign >= 0
    # A thin blue mark across a red edge must survive color reconstruction.
    mark = image(lambda x, y: (117, 129, 222) if x == MID else
                 ((110, 85, 70) if x < MID else (160, 180, 170)))
    restored = apply(native, mark, chroma=1.)
    assert restored[INDEX:INDEX+3] == mark[INDEX:INDEX+3]
    # A one-pixel diagonal line and a staircase edge have different support.
    stroke = gray(lambda x, y: 206 if x == y else 35)
    assert apply(native, stroke, antialias=1.)[INDEX] == 206
    stair = gray(lambda x, y: 206 if x >= y else 35)
    smooth = apply(native, stair, antialias=1.)
    assert 35 < smooth[INDEX] < 206 and max(smooth[::4]) <= 206 and min(smooth[::4]) >= 35


def lab_tests():
    # Luma and chroma have separate bounds. Clipping each channel of the
    # chroma vector independently would rotate its direction towards red.
    base, stage = (100, 110, 120), (190, 95, 100)
    original = tex(image(lambda x, y: base))
    enhanced = tex(image(lambda x, y: stage))
    shader = program((ASSETS / "lab-composite.frag").read_text())
    result = draw(shader, {"source": original, "processed": enhanced}, N, N)
    delta = [result[i] - base[i] for i in range(3)]
    luma = .299 * delta[0] + .587 * delta[1] + .114 * delta[2]
    assert 5.5 <= luma <= 7.
    assert 2 <= delta[2] <= delta[1] <= 5 and 11 <= delta[0] <= 14, delta


def motion_tests():
    # Two very different colors with equal Y. A luma-only test falsely blends them.
    now = image(lambda x, y: (220, 20, 20))
    old = image(lambda x, y: (20, 122, 20))
    flow = tex(image(lambda x, y: (128, 128, 255)))
    shader = program((ASSETS / "fg-interpolate.frag").read_text())
    result = draw(shader, {"source": tex(now), "history_tex": tex(old),
                           "flow_forward": flow, "flow_backward": flow}, N, N)
    print(f"Isoluminant cut | largest residual {error(result, now)} codes")
    assert result == now



def cinema_motion_tests():
    # Independent luma detail with a small, nearly isoluminant 2x2 chroma
    # error. Shift both through four phases so a fixed pixel mask cannot pass.
    shader = program("\n#define SDR_TONE 1\n" + (ASSETS / "spatial.glsl").read_text(), True)
    for cinema in (0., 1., 2.):
        def render(pixels):
            return apply(shader, pixels, cinema=cinema, sharpness=1., tone_amount=1., auto_filter=.3)

        for phase in range(4):
            def surface(x, y):
                return 122 + 19 * ((x + phase) // 3 % 2) + 13 * (y // 2 % 2)

            def compressed(x, y, amplitude):
                sign = 1 if ((x + phase) // 2 + y // 2) % 2 else -1
                sign *= amplitude
                value = surface(x, y)
                return value + 7 * sign, value - 2 * sign, value - sign

            clean = render(gray(surface))
            for amplitude, limit in ((1, 4.), (2, 17.)):
                result = render(image(lambda x, y: compressed(x, y, amplitude)))
                chroma_error = sum(abs((result[i] - result[i+1]) - (clean[i] - clean[i+1]))
                                   for i in range(0, len(clean), 4)) / (N*N)
                assert chroma_error < limit, (cinema, phase, amplitude, chroma_error)
            assert max(clean[::4]) - min(clean[::4]) >= 32, "Lost supported surface detail"

        if cinema:
            # Same blue paint in dim light and daylight. Lift muted chroma in
            # the dark scene without tinting the specular highlights.
            paint = tex(image(lambda x, y: (87, 101, 127)))
            lamp = tex(image(lambda x, y: (250, 250, 250)))
            spreads = []
            for mean in (35, 115):
                key = texture([mean, 0, 0, 255], 1, 1)
                def grade(source):
                    samples = draw(shader, {"rgb_tex": source, "scene_key": key}, N, N,
                                   dict(use_scene=1, finish_image=1, cinema=cinema, sharpness=1.,
                                        tone_amount=1., auto_filter=.3))
                    return samples[INDEX:INDEX+3]
                red, green, blue = grade(paint)
                assert 0 < red < green < blue < 255
                spreads.append(blue-red)
                white = grade(lamp)
                assert max(white)-min(white) <= 2
            assert 6 <= spreads[0]-spreads[1] <= 15 and spreads[1] >= 43, spreads

        line = render(gray(lambda x, y: 140 + 30 * (x == MID)))
        assert line[INDEX] - line[0] >= 30, "Thin stroke lost contrast"
        assert abs(line[INDEX-4] - line[0]) <= 4, "Dark rim next to a thin stroke"
        star = render(gray(lambda x, y: 100 + 154 * (x == y == MID)))
        assert star[INDEX] >= 250, "A bright point was mistaken for codec noise"
        color = render(image(lambda x, y: (225, 32, 32) if x == MID else (29, 130, 226)))
        assert color[INDEX] - color[INDEX+2] >= 175, "A saturated line bled into its background"


def compression_tests():
    # The same 14-code difference can be a weak block step or a real line.
    # Move both through successive pixel phases. A grid-locked mask would
    # flicker as the edge crosses a nominal H.264 block boundary.
    src = (ASSETS / "spatial.glsl").read_text()
    plain = program(src, True)
    tone = program("\n#define SDR_TONE 1\n" + src, True)
    recon = [program(f"\n#define RECON_LEVEL {i}\n" + (ASSETS / "reconstruction.glsl").read_text(), True)
             for i in (1, 2, 3)]
    lab = program((ASSETS / "lab-composite.frag").read_text())
    for axis in (0, 1):
        phases = {}
        for pos in range(13, 18):
            step = gray(lambda x, y: 146 + 14 * ((x, y)[axis] >= pos))
            stroke = gray(lambda x, y: 146 + 14 * ((x, y)[axis] == pos))

            def check(name, pixels):
                row = pixels[(MID * N * 4):(MID + 1) * N * 4:4] if axis == 0 else pixels[MID*4::N*4]
                assert row[0] < row[pos-1] <= row[pos] < row[-1], (name, row)
                signature = row[pos-2:pos+2]
                assert signature == phases.setdefault(name, signature), (name, pos, signature)

            for mode in (0, 1, 2):
                for auto in (0., .3):
                    options = dict(sharpness=1., sharpen_mode=mode, auto_filter=auto)
                    check(("native",mode,auto), apply(plain, step, **options))
                    result = apply(plain, stroke, **options)
                    assert result[4*(MID*N+pos if axis == 0 else pos*N+MID)] - result[0] >= 13
                check(("tone",mode), apply(tone, step, tone_amount=1., cinema=float(mode),
                                           sharpness=1., auto_filter=.3))
            for i, shader in enumerate(recon):
                check(("restore",i), apply(shader, step, reconstruction_strength=1.))
            base = tex(step)
            check("lab", draw(lab, {"source":base,"processed":base}, N, N))
    # A shallow diagonal boundary has two changed taps. Both directions
    # and signs must soften without a bright or dark contour.
    for direction in (-1, 1):
        for sign in (-1, 1):
            edge = gray(lambda x, y: 125 + 14 * sign * (x + direction*y >= MID*(1+direction)))
            for mode in range(3):
                result = apply(plain, edge, sharpness=1., sharpen_mode=mode)
                low, high = (result[j] for j in (INDEX-4, INDEX))
                assert 0 < (high-low)*sign < 14, (direction, sign, mode, low, high)
            base = tex(edge)
            result = draw(lab, {"source":base, "processed":base}, N, N)
            assert 0 < (result[INDEX]-result[INDEX-4])*sign < 14
    # The temporal refiner must treat both pan directions alike. Use a
    # non-symmetric texture and deterministic, independent codec noise.
    temporal = program((ASSETS / "temporal.frag").read_text())
    def render(sign, direction):
        def plane(shift, seed):
            def pattern(x, y):
                q = x if direction > 0 else N-1-x
                return 99 + (q + shift) % 13 + 2 * (y % 5) + (q*7 + y*11 + seed) % 5
            return tex(gray(pattern))
        return draw(temporal, {"source":plane(sign,3),"history_tex":plane(0,0)}, N, N,
                    {"strength":.35})
    for sign in (-1,1):
        a, b = render(sign,1), render(sign,-1)
        assert max(abs(a[4*(y*N+x)] - b[4*(y*N+N-1-x)]) for y in range(2,N-2)
                   for x in range(2,N-2)) <= 1, "Motion refinement changed with pan direction"
    print("Stable moving steps, thin strokes and mirrored temporal refinement passed")


cinema_motion_tests()
compression_tests()
edge_tests()
filter_tests()
lab_tests()
motion_tests()
print("Detail, manual and automatic filtering, and color rejection passed on synthetic fixtures")
