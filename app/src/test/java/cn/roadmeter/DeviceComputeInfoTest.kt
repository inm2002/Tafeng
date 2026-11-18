package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceComputeInfoTest {
    @Test fun platformIdentifierIsLabelledWhenChipModelIsUnavailable() {
        assertEquals("硬件平台 ranchu", computeSocLabel(null, "unknown", "ranchu"))
        assertEquals("系统未公开型号", computeSocLabel("  ", "UNKNOWN", null))
        assertEquals("Qualcomm SM8550", computeSocLabel("Qualcomm", "SM8550", "qcom"))
        assertEquals("Google Tensor G4", computeSocLabel("Google", "Google Tensor G4", "platform"))
    }

    @Test fun vulkanUsesTheOsVersionFieldAndHandlesMissingDeclarations() {
        assertEquals("Vulkan 1.3", computeVulkanLabel((1 shl 22) or (3 shl 12) or 275))
        assertEquals("系统未声明 Vulkan 版本", computeVulkanLabel(null))
        assertEquals("系统未声明 Vulkan 版本", computeVulkanLabel(0))
    }

    @Test fun kernelReportUsesOnlyTheHardwareRow() {
        assertEquals("Qualcomm SM8250", kernelHardwareLabel(sequenceOf("Serial : 12345", "Hardware : Qualcomm SM8250")))
        assertNull(kernelHardwareLabel(sequenceOf("processor : 0", "CPU architecture : 8")))
    }
}
