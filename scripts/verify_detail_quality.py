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


edge_tests()
filter_tests()
lab_tests()
motion_tests()
print("Detail, manual and automatic filtering, and color rejection passed on synthetic fixtures")
