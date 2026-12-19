package com.shanchi.assistant.voice.wakeword

import android.content.Context
import android.util.Log
import com.shanchi.assistant.core.model.WakeWordModelMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

enum class WakeWordModelLang(
    val dirName: String,
    val downloadUrl: String,
    val label: String,
    val sizeLabel: String
) {
    VN(
        dirName = "vn",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-vn-0.4.zip",
        label = "Tiếng Việt (Vosk Small)",
        sizeLabel = "~32 MB"
    ),
    EN(
        dirName = "en",
        downloadUrl = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip",
        label = "English (Vosk Small)",
        sizeLabel = "~40 MB"
    )
}

sealed interface ModelInstallState {
    data object NotInstalled : ModelInstallState
    data class Downloading(val progressPercent: Int) : ModelInstallState
    data object Extracting : ModelInstallState
    data class Ready(val dirPath: String) : ModelInstallState
    data class Error(val message: String) : ModelInstallState
}

class WakeWordModelManager(
    private val context: Context,
    private val client: OkHttpClient = defaultHttpClient()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadLock = Any()
    private val activeJobs = ConcurrentHashMap<WakeWordModelLang, Job>()
    private val activeCalls = ConcurrentHashMap<WakeWordModelLang, Call>()

    private val modelsRootDir: File
        get() = File(context.filesDir, MODELS_ROOT_DIR_NAME)

    private val _installStates = MutableStateFlow(computeDiskStates())
    val installStates: StateFlow<Map<WakeWordModelLang, ModelInstallState>> = _installStates.asStateFlow()

    fun requiredLangs(mode: WakeWordModelMode): List<WakeWordModelLang> = when (mode) {
        WakeWordModelMode.AUTO -> {
            val installed = WakeWordModelLang.entries.filter { getModelDir(it) != null }
            installed.ifEmpty { listOf(WakeWordModelLang.VN) }
        }
        WakeWordModelMode.VIETNAMESE -> listOf(WakeWordModelLang.VN)
        WakeWordModelMode.ENGLISH -> listOf(WakeWordModelLang.EN)
        WakeWordModelMode.BILINGUAL -> listOf(WakeWordModelLang.VN, WakeWordModelLang.EN)
    }

    fun missingLangs(mode: WakeWordModelMode): List<WakeWordModelLang> =
        requiredLangs(mode).filter { getModelDir(it) == null }

    fun getModelDir(lang: WakeWordModelLang): File? {
        val dir = targetDir(lang)
        return if (isValidModelDir(dir)) dir else null
    }

    fun refreshStates() {
        _installStates.update { current ->
            WakeWordModelLang.entries.associateWith { lang ->
                if (activeJobs[lang]?.isActive == true) {
                    current[lang] ?: ModelInstallState.NotInstalled
                } else {
                    getModelDir(lang)?.let { ModelInstallState.Ready(it.absolutePath) }
                        ?: ModelInstallState.NotInstalled
                }
            }
        }
    }

    fun downloadModel(lang: WakeWordModelLang) {
        synchronized(downloadLock) {
            if (activeJobs[lang]?.isActive == true) return

            updateState(lang, ModelInstallState.Downloading(0))
            val job = scope.launch {
                val root = modelsRootDir.apply { mkdirs() }
                val tempZip = File(root, "${lang.dirName}.zip.tmp")
                val tempExtractDir = File(root, "${lang.dirName}.extract.tmp")
                val backupDir = File(root, "${lang.dirName}.bak.tmp")
                val finalDir = targetDir(lang)

                try {
                    tempZip.delete()
                    tempExtractDir.deleteRecursively()
                    backupDir.deleteRecursively()

                    downloadToFile(lang, tempZip)
                    coroutineContext.ensureActive()

                    updateState(lang, ModelInstallState.Extracting)
                    extractZipSafely(tempZip, tempExtractDir)
                    coroutineContext.ensureActive()

                    if (!isValidModelDir(tempExtractDir)) {
                        throw IOException("Gói model ${lang.label} không hợp lệ hoặc thiếu dữ liệu.")
                    }

                    replaceDirectoryAtomically(
                        sourceDir = tempExtractDir,
                        targetDir = finalDir,
                        backupDir = backupDir
                    )

                    updateState(lang, ModelInstallState.Ready(finalDir.absolutePath))
                    Log.i(TAG, "Installed Vosk model ${lang.name} at ${finalDir.absolutePath}")
                } catch (e: CancellationException) {
                    Log.i(TAG, "Download cancelled for ${lang.name}")
                    val fallbackState = getModelDir(lang)?.let { ModelInstallState.Ready(it.absolutePath) }
                        ?: ModelInstallState.NotInstalled
                    updateState(lang, fallbackState)
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to install Vosk model ${lang.name}", e)
                    updateState(
                        lang,
                        ModelInstallState.Error(e.message?.takeIf { it.isNotBlank() } ?: "Tải model thất bại.")
                    )
                } finally {
                    activeCalls.remove(lang)
                    activeJobs.remove(lang)
                    tempZip.delete()
                    tempExtractDir.deleteRecursively()
                    backupDir.deleteRecursively()
                }
            }
            activeJobs[lang] = job
        }
    }

    fun cancelDownload(lang: WakeWordModelLang) {
        synchronized(downloadLock) {
            activeCalls.remove(lang)?.cancel()
            activeJobs.remove(lang)?.cancel()
        }
        cleanupTempFiles(lang)
        val fallbackState = getModelDir(lang)?.let { ModelInstallState.Ready(it.absolutePath) }
            ?: ModelInstallState.NotInstalled
        updateState(lang, fallbackState)
    }

    fun deleteModel(lang: WakeWordModelLang) {
        synchronized(downloadLock) {
            activeCalls.remove(lang)?.cancel()
            activeJobs.remove(lang)?.cancel()
        }
        cleanupTempFiles(lang)
        targetDir(lang).deleteRecursively()
        updateState(lang, ModelInstallState.NotInstalled)
    }

    private suspend fun downloadToFile(lang: WakeWordModelLang, destFile: File) {
        val request = Request.Builder()
            .url(lang.downloadUrl)
            .build()
        val call = client.newCall(request)
        activeCalls[lang] = call

        call.execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Lỗi tải model (HTTP ${response.code}).")
            }
            val body = response.body ?: throw IOException("Phản hồi tải model rỗng.")
            val totalBytes = body.contentLength()
            var downloadedBytes = 0L
            var lastReportedPercent = 0

            body.byteStream().use { input ->
                destFile.outputStream().use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                    while (true) {
                        coroutineContext.ensureActive()
                        val bytesRead = input.read(buffer)
                        if (bytesRead == -1) break
                        output.write(buffer, 0, bytesRead)
                        downloadedBytes += bytesRead

                        if (totalBytes > 0L) {
                            val percent = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            if (percent > lastReportedPercent) {
                                lastReportedPercent = percent
                                updateState(lang, ModelInstallState.Downloading(percent))
                            }
                        }
                    }
                    output.flush()
                }
            }
        }
    }

    private suspend fun extractZipSafely(zipFile: File, destDir: File) {
        destDir.mkdirs()
        val canonicalDestRoot = destDir.canonicalPath

        ZipFile(zipFile).use { zip ->
            val entries = zip.entries().asSequence().toList()
            val normalizedNames = entries
                .map { it.name.trimStart('/') }
                .filter { it.isNotEmpty() }

            val topSegments = normalizedNames
                .map { it.substringBefore('/') }
                .filter { it.isNotEmpty() }
                .toSet()
            val hasNestedEntries = normalizedNames.any { '/' in it }
            val singleTopPrefix = if (topSegments.size == 1 && hasNestedEntries) {
                "${topSegments.first()}/"
            } else {
                null
            }

            val copyBuffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
            for (entry in entries) {
                coroutineContext.ensureActive()
                val rawName = entry.name.trimStart('/')
                if (rawName.isEmpty()) continue

                val relativePath = if (singleTopPrefix != null) {
                    if (rawName == singleTopPrefix.dropLast(1) || rawName == singleTopPrefix) {
                        continue
                    }
                    rawName.removePrefix(singleTopPrefix)
                } else {
                    rawName
                }

                if (relativePath.isBlank()) continue

                val outFile = File(destDir, relativePath)
                val canonicalOut = outFile.canonicalPath
                if (canonicalOut != canonicalDestRoot &&
                    !canonicalOut.startsWith(canonicalDestRoot + File.separator)
                ) {
                    throw SecurityException("Zip entry escapes target directory: ${entry.name}")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        outFile.outputStream().use { output ->
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = input.read(copyBuffer)
                                if (count == -1) break
                                output.write(copyBuffer, 0, count)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun replaceDirectoryAtomically(sourceDir: File, targetDir: File, backupDir: File) {
        val hadExisting = targetDir.exists()
        if (hadExisting && !targetDir.renameTo(backupDir)) {
            targetDir.deleteRecursively()
        }

        val moved = sourceDir.renameTo(targetDir)
        if (!moved) {
            // Fallback if renameTo fails on a filesystem
            runCatching {
                sourceDir.copyRecursively(targetDir, overwrite = true)
                sourceDir.deleteRecursively()
            }.onFailure { err ->
                targetDir.deleteRecursively()
                if (backupDir.exists()) {
                    backupDir.renameTo(targetDir)
                }
                throw IOException("Không thể lưu thư mục model.", err)
            }
        }
        backupDir.deleteRecursively()
    }

    private fun cleanupTempFiles(lang: WakeWordModelLang) {
        val root = modelsRootDir
        File(root, "${lang.dirName}.zip.tmp").delete()
        File(root, "${lang.dirName}.extract.tmp").deleteRecursively()
        File(root, "${lang.dirName}.bak.tmp").deleteRecursively()
    }

    private fun targetDir(lang: WakeWordModelLang): File =
        File(modelsRootDir, lang.dirName)

    private fun isValidModelDir(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val hasConf = File(dir, "conf").isDirectory
        val hasAm = File(dir, "am").isDirectory
        val hasFinalMdl = File(dir, "final.mdl").isFile || File(dir, "am/final.mdl").isFile
        return hasConf || hasAm || hasFinalMdl
    }

    private fun computeDiskStates(): Map<WakeWordModelLang, ModelInstallState> =
        WakeWordModelLang.entries.associateWith { lang ->
            getModelDir(lang)?.let { ModelInstallState.Ready(it.absolutePath) }
                ?: ModelInstallState.NotInstalled
        }

    private fun updateState(lang: WakeWordModelLang, state: ModelInstallState) {
        _installStates.update { current ->
            current + (lang to state)
        }
    }

    companion object {
        private const val TAG = "ShanchiWakeModel"
        private const val MODELS_ROOT_DIR_NAME = "vosk-models"
        private const val DOWNLOAD_BUFFER_SIZE = 8 * 1024

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
