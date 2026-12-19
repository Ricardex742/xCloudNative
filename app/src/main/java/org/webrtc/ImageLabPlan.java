package org.webrtc;

/** Conservative total texture budget, including the selected upscaler's intermediate copy. */
public final class ImageLabPlan {
  public static final long LIMIT=64L*1024*1024;
  public final int width,height;
  public final float scale;
  public final long bytes;
  private ImageLabPlan(int w,int h,float scale,long bytes){width=w;height=h;this.scale=scale;this.bytes=bytes;}
  /** EGL-thread local. Invalidate on any geometry, capability or memory budget change. */
  static final class Cache {
    private int inputWidth,inputHeight,outputWidth,outputHeight,maxSize,copies;
    private float scale;
    private long reserved,alternate;
    private boolean initialized,spatialFallback;
    private ImageLabPlan plan;
    ImageLabPlan get(int iw,int ih,int ow,int oh,float wanted,int limit,long bytes,int stages) {
      return get(iw,ih,ow,oh,wanted,limit,bytes,stages,-1);
    }
    boolean spatialFallback() { return spatialFallback; }

    // Select both attempts before touching GL targets. A denied neural reservation
    // must not destroy the spatial fallback's textures on each successive frame.
    ImageLabPlan get(int iw,int ih,int ow,int oh,float wanted,int limit,long bytes,int stages,long spatialBytes) {
      if (initialized && alternate==spatialBytes && inputWidth==iw && inputHeight==ih && outputWidth==ow && outputHeight==oh &&
          scale==wanted && maxSize==limit && reserved==bytes && copies==stages) return plan;
      inputWidth=iw;inputHeight=ih;outputWidth=ow;outputHeight=oh;
      scale=wanted;maxSize=limit;reserved=bytes;copies=stages;
      alternate=spatialBytes;
      plan=choose(iw,ih,ow,oh,wanted,limit,bytes,stages);
      spatialFallback=false;
      if(plan==null && spatialBytes>=0 && spatialBytes<bytes) {
        plan=choose(iw,ih,ow,oh,wanted,limit,spatialBytes,stages);
        spatialFallback=plan!=null;
      }
      initialized=true;
      return plan;
    }
  }
  public static ImageLabPlan choose(int iw,int ih,int ow,int oh,float wanted,int maxTexture,long otherBytes,int stageCopies){
    if(iw<=0||ih<=0||ow<=0||oh<=0||iw>maxTexture||ih>maxTexture||otherBytes<0||!Float.isFinite(wanted))return null;
    // Bound products before multiplying by channel and copy counts.
    if(otherBytes>LIMIT || (long)iw*ih>(LIMIT-otherBytes)/4)return null;
    long base=otherBytes+4L*iw*ih;
    wanted=Math.max(1,Math.min(2,wanted));
    for(float scale:new float[]{wanted,1.5f,1.25f,1f}){
      if(scale>wanted)continue;
      int w=Math.max(2,Math.round(ow*scale)),h=Math.max(2,Math.round(oh*scale));
      if(w>maxTexture || h>maxTexture || (long)w*h>Fsr1Plan.MAX_PIXELS)continue;
      long bytes=base+4L*w*h*Math.max(1,stageCopies);
      if(bytes<=LIMIT)
        return new ImageLabPlan(w,h,scale,bytes);
    }
    return null;
  }
}
