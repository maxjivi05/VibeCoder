package com.coding.assistant.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuFeaturesTest {
    private fun core(features: String) = "processor : 0\nFeatures\t: $features\nCPU part : 0x001\n\n"

    @Test
    fun `every core needs the engine's instructions`() {
        val modern = core("fp asimd atomics fphp asimdhp asimddp lrcpc i8mm")
        assertTrue(CpuFeatures.supports(modern + modern))
        assertFalse(CpuFeatures.supports(modern + core("fp asimd aes crc32")))
        assertTrue(CpuFeatures.supports("Hardware : unknown"))
    }
}
