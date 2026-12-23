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

    private val _frameRendered = MutableLiveData(false)
    val frameRendered: LiveData<Boolean> = _frameRendered

    private var initialSrmBytes: ByteArray? = null
    private var sramCheckedOnBoot = false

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
        val marker = File(targetDir, ".ready")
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

        val effectiveSrmBytes = when {
            !firstUnpack && storage.sram.exists() && storage.sram.length() > 0L -> storage.sram.readBytes()
            !firstUnpack && activeSrm.exists() && activeSrm.length() > 0L -> activeSrm.readBytes()
            bundledSrm != null -> bundledSrm.readBytes()
            storage.sram.exists() && storage.sram.length() > 0L -> storage.sram.readBytes()
            else -> null
        }

        if (effectiveSrmBytes != null) {
            initialSrmBytes = effectiveSrmBytes
            storage.sram.parentFile?.mkdirs()
            if (firstUnpack || !storage.sram.exists() || storage.sram.length() == 0L) {
                storage.sram.writeBytes(effectiveSrmBytes)
            }
            if (firstUnpack || !activeSrm.exists() || activeSrm.length() == 0L) {
                activeSrm.writeBytes(effectiveSrmBytes)
            }
        }

        return romFile
    }

    private val romFile = resolvePapriumRom()
    private val romDir = romFile.parentFile ?: File(context.filesDir, "paprium")

    private val retroViewData = GLRetroViewData(context).apply {
        coreFilePath = "libcore.so"
        gameFilePath = romFile.absolutePath
        systemDirectory = romDir.absolutePath
        savesDirectory = romDir.absolutePath
        shader = GLRetroView.SHADER_SHARP
        variables = getCoreVariables()
        saveRAMState = initialSrmBytes
    }

    /**
     * GLRetroView instance itself
     */
    val view = GLRetroView(context, retroViewData)

    init {
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
        params.gravity = Gravity.CENTER
        view.layoutParams = params
    }

    /**
     * Register listener for when first frame is rendered
     */
    fun registerFrameRenderedListener() {
        val renderDisposable = view
            .getGLRetroEvents()
            .takeUntil { _frameRendered.value == true }
            .subscribe {
                if (it == GLRetroView.GLRetroEvents.FrameRendered && _frameRendered.value == false) {
                    _frameRendered.postValue(true)
                    if (!sramCheckedOnBoot) {
                        sramCheckedOnBoot = true
                        Handler(Looper.getMainLooper()).post {
                            val raw = initialSrmBytes
                            val coreSize = runCatching { view.serializeSRAM().size }.getOrDefault(-1)
                            val msg = if (raw == null) {
                                "rom=${romFile.name} srm=NONE core=$coreSize"
                            } else {
                                "rom=${romFile.name} srm=${raw.size} core=$coreSize"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        compositeDisposable.add(renderDisposable)
    }

    /**
     * Parse core variables from config
     */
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
