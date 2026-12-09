package com.vdt.virtualdisplay;

import android.view.Surface;

interface IVirtualDisplayService {
    int[] getDisplaySize();

    boolean injectTouch(int action, float x, float y, long downTime, long eventTime, int displayId);

    String requestOverlayDisplay(int width, int height, int density);

    void releaseOverlayDisplay(String spec);

    String createMirror(in Surface surface, int width, int height, int density, int sourceDisplayId);

    int runShell(in String[] cmd);

    void destroy();
}
