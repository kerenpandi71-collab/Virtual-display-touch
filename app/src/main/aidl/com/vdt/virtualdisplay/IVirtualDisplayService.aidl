package com.vdt.virtualdisplay;

import android.view.Surface;

interface IVirtualDisplayService {
    int[] getDisplaySize();

    String createMirror(in Surface surface, int width, int height, int density);

    int runShell(in String[] cmd);

    void destroy();
}
