package org.webrtc;

import java.util.function.Supplier;

/**
 * GlGenericDrawer keeps only the last shader. The decoder (OES or YUV) and the
 * interpolator (RGB) alternate every frame, so keep their GL state separate.
 * Owned by a single EGL thread. No textures or frame references are cached.
 */
public final class TextureDrawers<T extends RendererCommon.GlDrawer> {
  private final Supplier<T> factory;
  private T decoder, rgb;

  public TextureDrawers(Supplier<T> factory) { this.factory = factory; }

  public T get(boolean isRgb) {
    if (isRgb) {
      if (rgb == null) rgb = factory.get();
      return rgb;
    }
    if (decoder == null) decoder = factory.get();
    return decoder;
  }

  public void release() {
    T first = decoder, second = rgb;
    decoder = rgb = null;
    try {
      if (first != null) first.release();
    } finally {
      if (second != null) second.release();
    }
  }
}
