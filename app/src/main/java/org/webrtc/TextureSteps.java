package org.webrtc;

import android.opengl.GLES20;

/** Per-program source-texel offsets. Decoder matrices can change in place between draws. */
final class TextureSteps {
  private int xLocation, yLocation, width, height;
  private float xx, xy, yx, yy;

  void linked(int stepX, int stepY) {
    xLocation=stepX;
    yLocation=stepY;
    width=height=-1;
  }

  void upload(float[] matrix, int w, int h) {
    // Translation is applied by tex_mat, independently of the two neighbor vectors.
    if (xLocation>=0 && (width!=w || xx!=matrix[0] || xy!=matrix[1])) {
      xx=matrix[0];xy=matrix[1];width=w;
      GLES20.glUniform2f(xLocation,xx/w,xy/w);
    }
    if (yLocation>=0 && (height!=h || yx!=matrix[4] || yy!=matrix[5])) {
      yx=matrix[4];yy=matrix[5];height=h;
      GLES20.glUniform2f(yLocation,yx/h,yy/h);
    }
  }
}
