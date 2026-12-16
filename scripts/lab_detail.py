"""Expand the app's shared GLSL block for standalone shader checks."""
from pathlib import Path
from textwrap import dedent

_java = Path(__file__).resolve().parents[1] / "app/src/main/java/org/webrtc/LabDetailShader.java"
_detail = dedent(_java.read_text().split('private static final String DETAIL = """\n', 1)[1].split('"""', 1)[0])


def expand_detail(source):
    return source.replace("/* LAB_DETAIL */", _detail)
