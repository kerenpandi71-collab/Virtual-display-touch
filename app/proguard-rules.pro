# Native layout math is loaded from libvdt_core.so via JNI; keep class names
-keep class com.vdt.virtualdisplay.NativeBridge { *; }
-keep class com.vdt.virtualdisplay.IVirtualDisplayService$* { *; }
-keep class com.vdt.virtualdisplay.IVirtualDisplayService { *; }
-keep class com.vdt.virtualdisplay.VirtualDisplayServiceImpl { *; }
