package splatlab.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Session

fun deviceReport(context: Context): String {
    val vulkan = context.packageManager.systemAvailableFeatures
        .firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version
    val version = vulkan?.let { "${it ushr 22}.${(it ushr 12) and 1023}" } ?: "unreported"
    return "Android ${Build.VERSION.RELEASE} · ${Build.MODEL}\nVulkan $version · CPU replay"
}

fun cameraReport(context: Context): String = try {
    val availability = ArCoreApk.getInstance().checkAvailability(context)
    if (availability != ArCoreApk.Availability.SUPPORTED_INSTALLED) {
        "ARCore: $availability. Depth unverified."
    } else {
        val session = Session(context)
        try {
            val depth = session.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY)
            val automatic = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
            val configs = session.getSupportedCameraConfigs(CameraConfigFilter(session)).map {
                "${it.facingDirection} · CPU ${it.imageSize} · ${it.fpsRange} fps"
            }.distinct()
            "ARCore installed · Automatic depth ${if (automatic) "supported" else "unavailable"} · Raw depth ${if (depth) "supported" else "unavailable"}\n" +
                configs.joinToString("\n")
        } finally {
            session.close()
        }
    }
} catch (e: Exception) {
    "Camera check unavailable (${e.javaClass.simpleName}). Replay remains available."
}
