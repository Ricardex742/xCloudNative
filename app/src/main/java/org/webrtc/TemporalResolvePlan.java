package org.webrtc;

/** Pure guards for the two-source, output-grid resolve. All sizes are in actual buffer pixels. */
final class TemporalResolvePlan {
  static final int FLOW_W=64,FLOW_H=36;
  static final long FLOW_BYTES=4L*FLOW_W*FLOW_H;
  static final long MAX_GAP_NS=100_000_000L;

  static boolean fits(ImageLabPlan plan,int iw,int ih,int ow,int oh,boolean scalerOnly) {
    if(plan==null || iw<=0 || ih<=0 || ow<iw || oh<ih || (scalerOnly && iw==ow && ih==oh))return false;
    long pixels=(long)iw*ih;
    return pixels<=1920L*1080 && (long)ow*oh<=2560L*1440 &&
        plan.bytes<=ImageLabPlan.LIMIT-4L*pixels-FLOW_BYTES;
  }

  private int width,height,outputW,outputH;
  private boolean valid;
  boolean start(int iw,int ih,int ow,int oh,boolean reset) {
    boolean reuse=valid && !reset && width==iw && height==ih && outputW==ow && outputH==oh;
    width=iw;height=ih;outputW=ow;outputH=oh;
    valid=false;
    return reuse;
  }
  void commit(){valid=true;}
  void reset(){valid=false;}
}
