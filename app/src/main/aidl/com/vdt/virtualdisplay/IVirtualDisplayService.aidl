package com.vdt.virtualdisplay;

import android.view.Surface;

interface IVirtualDisplayService {
    int[] getDisplaySize();

    boolean injectTouch(int action, float x, float y, long downTime, long eventTime);

    String createMirror(in Surface surface, int width, int height, int density);

    int runShell(in String[] cmd);

    void destroy();
}
