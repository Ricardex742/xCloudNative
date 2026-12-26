package org.webrtc;

import android.content.Context;
import android.os.Build;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Device-local calibration shared with the separate renderer comparison process. */
public final class FsrWindowOrientation {
  private FsrWindowOrientation() {}

  private static AtomicFile calibration(Context context) {
    return new AtomicFile(new File(context.getNoBackupFilesDir(),"fsr-rcas-1080-1440-v2"));
  }

  public static boolean defaultReversal(String hardware) {
    return "ranchu".equals(hardware) || "goldfish".equals(hardware);
  }

  // Only read at initialization of the two-pass 1080 -> 1440 window route.
  // Other resolutions, intermediate RGB textures and native RCAS never use it.
  public static boolean read(Context context) {
    try (DataInputStream in=new DataInputStream(calibration(context).openRead())) {
      if (Build.FINGERPRINT.equals(in.readUTF())) return in.readBoolean();
    } catch (IOException unavailable) { /* No local measurement on this system build. */ }
    return defaultReversal(Build.HARDWARE);
  }

  public static boolean save(Context context,boolean reverse) {
    AtomicFile file=calibration(context);
    FileOutputStream stream=null;
    try {
      stream=file.startWrite();
      DataOutputStream out=new DataOutputStream(stream);
      out.writeUTF(Build.FINGERPRINT);
      out.writeBoolean(reverse);
      out.flush();
      file.finishWrite(stream);
      return true;
    } catch (IOException unavailable) {
      if (stream!=null) file.failWrite(stream);
      return false;
    }
  }
}
