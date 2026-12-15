package org.webrtc;

/** Immutable GL-thread snapshot; no Android views or preferences are consulted while drawing. */
public final class TreatmentOptions {
  public static final int TONE_HDR=1, TONE_CINEMA_BRIGHT=2, TONE_CINEMA_DARK=3;
  public static final TreatmentOptions OFF=new TreatmentOptions(0,0,0,0,0,0,0);
  public final int sharpening,deband,cleanup,chroma,antialias,temporal,neural;
  public final int tone,toneIntensity;
  public final boolean toneDetail;
  public TreatmentOptions(int sharpening,int deband,int cleanup,int chroma,int antialias,int temporal,int neural) {
    this(sharpening,deband,cleanup,chroma,antialias,temporal,neural,0,0,false);
  }
  public TreatmentOptions(int sharpening,int deband,int cleanup,int chroma,int antialias,int temporal,int neural,
      int tone,int toneIntensity,boolean toneDetail) {
    this.tone=(tone==TONE_HDR || tone==TONE_CINEMA_BRIGHT || tone==TONE_CINEMA_DARK) && toneIntensity>0 ? tone : 0;
    this.toneIntensity=this.tone==0 ? 0 : bound(toneIntensity);
    this.toneDetail=this.tone!=0 && toneDetail;
    this.sharpening=Math.max(0,Math.min(2,sharpening));
    this.deband=bound(deband);this.cleanup=bound(cleanup);this.chroma=bound(chroma);
    this.antialias=bound(antialias);this.temporal=Math.min(50,bound(temporal));this.neural=bound(neural);
  }
  private static int bound(int v) { return Math.max(0,Math.min(100,v)); }
  public boolean spatial() { return deband>0 || cleanup>0 || chroma>0 || antialias>0 || tone!=0; }
  public boolean history() { return temporal>0 || neural>0; }
  public boolean active() { return sharpening!=0 || spatial() || history(); }
}
