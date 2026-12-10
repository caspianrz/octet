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
    external fun addTorrent(
        id: ByteArray, source: ByteArray, name: ByteArray, metadata: ByteArray?,
        select: Boolean, seed: Boolean, ratio: Double, seconds: Long,
    ): Boolean
    external fun setNetworkAllowed(allowed: Boolean): Boolean
    external fun configureTorrents(dht: Boolean, pex: Boolean, lsd: Boolean, peers: Int, active: Int, down: Int, up: Int): Boolean
    external fun torrentOptions(id: ByteArray, sequential: Boolean, seed: Boolean, ratio: Double, seconds: Long): Boolean
    external fun priorities(id: ByteArray, priorities: IntArray): Boolean
    external fun torrentDetails(id: ByteArray, advanced: Boolean): Array<ByteArray>
    external fun shutdown()
}
