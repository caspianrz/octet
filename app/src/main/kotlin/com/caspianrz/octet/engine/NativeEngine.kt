package com.caspianrz.octet.engine

object NativeEngine {
    init {
        System.loadLibrary("octet")
    }

    external fun version(): String
}
