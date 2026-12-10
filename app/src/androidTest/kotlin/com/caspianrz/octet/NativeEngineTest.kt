package com.caspianrz.octet

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.caspianrz.octet.engine.NativeEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeEngineTest {
    @Test
    fun readsVersionFromPackagedNativeLibrary() {
        assertTrue(NativeEngine.version().matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")))
    }
}
