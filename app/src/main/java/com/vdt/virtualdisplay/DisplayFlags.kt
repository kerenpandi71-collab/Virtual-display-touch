package com.vdt.virtualdisplay

object DisplayFlags {
    const val PUBLIC = 1 shl 0
    const val PRESENTATION = 1 shl 1
    const val SECURE = 1 shl 2
    const val AUTO_MIRROR = 1 shl 4
    const val TRUSTED = 1 shl 10

    const val MIRROR_FLAGS = PUBLIC or PRESENTATION or SECURE or AUTO_MIRROR or TRUSTED
}
