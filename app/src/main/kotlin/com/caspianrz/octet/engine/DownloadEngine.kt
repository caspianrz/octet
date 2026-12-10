package com.caspianrz.octet.engine

import com.caspianrz.octet.model.Download
import com.caspianrz.octet.model.DownloadSource

interface DownloadEngine {
    fun enqueue(source: DownloadSource): Download
    fun pause(download: Download): Download
    fun resume(download: Download): Download
}
