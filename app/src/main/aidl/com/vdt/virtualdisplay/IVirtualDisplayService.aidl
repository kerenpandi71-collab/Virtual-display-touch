package com.vdt.virtualdisplay;

import android.content.Intent;
import android.view.MotionEvent;
import android.view.Surface;

interface IVirtualDisplayService {
    int[] getDisplaySize();

    String createDisplay(in Surface surface, int width, int height, int density);

    String resizeDisplay(int displayId, int width, int height, int density);

    String launchApp(int displayId, in Intent intent);

    String injectTouch(in MotionEvent event, int displayId);

    int runShell(in String[] cmd);

    String getDiagLogs();

    void clearDiagLogs();

    void closeDisplay(int displayId, String packageName);

    void releaseDisplay(int displayId);

    void destroy();

    String ping();
}
