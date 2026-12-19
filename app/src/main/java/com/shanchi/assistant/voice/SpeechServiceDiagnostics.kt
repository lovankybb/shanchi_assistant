package com.shanchi.assistant.voice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionService

data class SpeechServiceInfo(
    val defaultService: ComponentName?,
    val availableServices: List<ComponentName>,
    val preferredGoogleService: ComponentName?
) {
    val hasTrustedSystemService: Boolean
        get() = preferredGoogleService != null
}

object SpeechServiceDiagnostics {

    private val TRUSTED_GOOGLE_PACKAGES = listOf(
        "com.google.android.tts",
        "com.google.android.googlequicksearchbox",
        "com.google.android.as"
    )

    fun isTrustedPackage(packageName: String): Boolean =
        packageName in TRUSTED_GOOGLE_PACKAGES

    fun pickPreferredGoogleService(services: List<ComponentName>): ComponentName? {
        for (pkg in TRUSTED_GOOGLE_PACKAGES) {
            services.firstOrNull { it.packageName == pkg }?.let { return it }
        }
        return null
    }

    fun inspect(context: Context): SpeechServiceInfo {
        val pm = context.packageManager
        val intent = Intent(RecognitionService.SERVICE_INTERFACE)
        val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentServices(intent, 0)
        }

        val services = resolved.mapNotNull { info ->
            val si = info.serviceInfo ?: return@mapNotNull null
            ComponentName(si.packageName, si.name)
        }

        val defaultRaw = runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        }.getOrNull()
        val defaultComponent = defaultRaw?.takeIf { it.isNotBlank() }
            ?.let { ComponentName.unflattenFromString(it) }

        return SpeechServiceInfo(
            defaultService = defaultComponent,
            availableServices = services,
            preferredGoogleService = pickPreferredGoogleService(services)
        )
    }
}
