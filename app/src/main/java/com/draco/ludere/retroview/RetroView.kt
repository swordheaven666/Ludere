package com.draco.ludere.retroview

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.Toast
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.draco.ludere.R
import com.draco.ludere.repositories.Storage
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.Variable
import io.reactivex.disposables.CompositeDisposable
import java.io.File

class RetroView(private val context: Context, private val compositeDisposable: CompositeDisposable) {
    companion object {
        var romBytes: ByteArray? = null
    }

    private val storage = Storage.getInstance(context)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _frameRendered = MutableLiveData(false)
    val frameRendered: LiveData<Boolean> = _frameRendered

    private var initialSrmBytes: ByteArray? = null
    private var sramCheckedOnBoot = false
    private var lastSavedHash = 0

    private fun copyAssetTree(assetPath: String, outDir: File) {
        val entries = context.assets.list(assetPath) ?: return
        if (entries.isEmpty()) {
            outDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                outDir.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            outDir.mkdirs()
            for (name in entries) {
                copyAssetTree("$assetPath/$name", File(outDir, name))
            }
        }
    }

    private fun resolvePapriumRom(): File {
        val targetDir = File(context.filesDir, "paprium")
        val marker = File(targetDir, ".ready_v2")
        val firstUnpack = !marker.exists()
        if (firstUnpack) {
            targetDir.deleteRecursively()
            copyAssetTree("paprium", targetDir)
            targetDir.mkdirs()
            marker.writeText("ok")
        }

        val romFile = targetDir.walkTopDown().first { file ->
            file.isFile && (
                file.extension.equals("bin", ignoreCase = true) ||
                    file.extension.equals("md", ignoreCase = true) ||
                    file.extension.equals("gen", ignoreCase = true)
                )
        }

        val romDir = romFile.parentFile ?: targetDir
        val activeSrm = File(romDir, "${romFile.nameWithoutExtension}.srm")
        val bundledSrm = targetDir.walkTopDown().firstOrNull { file ->
            file.isFile && file.extension.equals("srm", ignoreCase = true) && file.length() > 0L
        }

        val savedBytes = when {
            !firstUnpack && activeSrm.exists() && activeSrm.length() > 0L -> activeSrm.readBytes()
            !firstUnpack && storage.sram.exists() && storage.sram.length() > 0L -> storage.sram.readBytes()
            bundledSrm != null -> bundledSrm.readBytes()
            storage.sram.exists() && storage.sram.length() > 0L -> storage.sram.readBytes()
            else -> null
        }

        if (savedBytes != null) {
            initialSrmBytes = savedBytes
            lastSavedHash = savedBytes.contentHashCode()
            activeSrm.writeBytes(savedBytes)
            storage.sram.parentFile?.mkdirs()
            storage.sram.writeBytes(savedBytes)
        }

        return romFile
    }

    private val romFile = resolvePapriumRom()
    private val romDir = romFile.parentFile ?: File(context.filesDir, "paprium")
    private val activeSrm = File(romDir, "${romFile.nameWithoutExtension}.srm")

    private val retroViewData = GLRetroViewData(context).apply {
        coreFilePath = "libcore.so"
        gameFilePath = romFile.absolutePath
        systemDirectory = romDir.absolutePath
        savesDirectory = romDir.absolutePath
        shader = GLRetroView.SHADER_SHARP
        variables = getCoreVariables()
        saveRAMState = initialSrmBytes
    }

    val view = GLRetroView(context, retroViewData)

    private val autoSaveTask = object : Runnable {
        override fun run() {
            saveSram()
            mainHandler.postDelayed(this, 2000L)
        }
    }

    init {
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
        params.gravity = Gravity.CENTER
        view.layoutParams = params
    }

    fun saveSram() {
        view.queueEvent {
            try {
                val current = view.serializeSRAM()
                if (current.isEmpty()) return@queueEvent
                val hash = current.contentHashCode()
                if (hash == lastSavedHash) return@queueEvent
                lastSavedHash = hash
                storage.sram.parentFile?.mkdirs()
                storage.sram.writeBytes(current)
                activeSrm.parentFile?.mkdirs()
                activeSrm.writeBytes(current)
                val nz = current.count { it.toInt() != 0 }
                mainHandler.post {
                    Toast.makeText(context, "SAVED ${current.size}b nz=$nz", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Throwable) {
                mainHandler.post {
                    Toast.makeText(context, "SAVE ERR: ${e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun registerFrameRenderedListener() {
        val renderDisposable = view
            .getGLRetroEvents()
            .takeUntil { _frameRendered.value == true }
            .subscribe {
                if (it == GLRetroView.GLRetroEvents.FrameRendered && _frameRendered.value == false) {
                    _frameRendered.postValue(true)
                    if (!sramCheckedOnBoot) {
                        sramCheckedOnBoot = true
                        view.queueEvent {
                            val raw = initialSrmBytes
                            val coreBefore = runCatching { view.serializeSRAM() }.getOrNull()
                            val fileNz = raw?.count { b -> b.toInt() != 0 } ?: -1
                            val coreNz = coreBefore?.count { b -> b.toInt() != 0 } ?: -1
                            if (raw != null && fileNz > 0 && coreNz == 0) {
                                runCatching { view.unserializeSRAM(raw) }
                            }
                            mainHandler.post {
                                Toast.makeText(
                                    context,
                                    "fileNz=$fileNz coreNz=$coreNz",
                                    Toast.LENGTH_LONG
                                ).show()
                                mainHandler.postDelayed(autoSaveTask, 2000L)
                            }
                        }
                    }
                }
            }
        compositeDisposable.add(renderDisposable)
    }

    private fun getCoreVariables(): Array<Variable> {
        val variables = arrayListOf<Variable>()
        val rawVariablesString = context.getString(R.string.config_variables)
        val rawVariables = rawVariablesString.split(",")

        for (rawVariable in rawVariables) {
            val rawVariableSplit = rawVariable.split("=")
            if (rawVariableSplit.size != 2)
                continue

            variables.add(Variable(rawVariableSplit[0], rawVariableSplit[1]))
        }

        return variables.toTypedArray()
    }
}
