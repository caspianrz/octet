package com.caspianrz.octet.engine

object NativeEngine {
    init {
        System.loadLibrary("octet")
    }

    external fun version(): String
    external fun initialize(root: ByteArray, caDirectory: ByteArray)
    external fun add(id: ByteArray, url: ByteArray, name: ByteArray): Boolean
    external fun command(action: Int, id: ByteArray, deleteFiles: Boolean): Boolean
    external fun transfers(changedOnly: Boolean): Array<ByteArray>
    external fun shutdown()
}
