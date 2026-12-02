package com.termux.x11;

import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;

public class CmdEntryPoint {
    public native boolean start(String[] args);
    public native ParcelFileDescriptor getXConnection();
    public native ParcelFileDescriptor getLogcatOutput();
    private static native boolean connected();

    // Called by the native server when a client knocks on the X11 socket. NativOS
    // obtains the connection through its bound service, so no broadcast is needed.
    @SuppressWarnings("unused")
    private void sendBroadcast() {}

    @SuppressWarnings("unused")
    private void sendBroadcastDelayed() {}

    // Required by the matching upstream Xlorie JNI ABI when parsing -tag.
    @SuppressWarnings("unused")
    private void setDocumentTag(String tag) {}

    private static volatile boolean nativeLoaded;
    private static volatile String nativeLoadError = "";

    public static boolean isNativeLoaded() {
        return nativeLoaded;
    }

    public static String getNativeLoadError() {
        return nativeLoadError;
    }

    static {
        try {
            System.loadLibrary("Xlorie");
            nativeLoaded = true;
            Log.i("CmdEntryPoint", "libXlorie loaded natively!");
        } catch (Throwable error) {
            nativeLoaded = false;
            nativeLoadError = error.getClass().getSimpleName() + ": " +
                    (error.getMessage() == null ? "no detail" : error.getMessage());
            Log.e("CmdEntryPoint", "Failed to load libXlorie", error);
        }
    }
}
