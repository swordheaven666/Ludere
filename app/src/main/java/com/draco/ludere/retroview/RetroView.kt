package com.draco.ludere.retroview

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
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

    private fun setOptionalDir(target: Any, names: List<String>, path: String) {
        for (name in names) {
            val field = target.javaClass.declaredFields.firstOrNull { it.name.equals(name, ignoreCase = true) }
            if (field != null) {
                field.isAccessible = true
                runCatching { field.set(target, path) }
                return
            }
        }
    }

    private fun resolvePapriumRom(): File {
        val targetDir = File(context.filesDir, "paprium")
        val marker = File(targetDir, ".ready")
        if (!marker.exists()) {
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

        val bundledSrm = targetDir.walkTopDown().firstOrNull { file ->
            file.isFile && file.extension.equals("srm", ignoreCase = true) && file.length() > 0L
        }
        if (bundledSrm != null) {
            val srmBytes = bundledSrm.readBytes()
            initialSrmBytes = srmBytes
            if (!storage.sram.exists() || storage.sram.length() == 0L) {
                storage.sram.parentFile?.mkdirs()
                storage.sram.writeBytes(srmBytes)
            }
            val names = listOf(
                "${romFile.nameWithoutExtension}.srm",
                "${romFile.nameWithoutExtension.lowercase()}.srm",
                "${romFile.nameWithoutExtension.uppercase()}.srm",
                "${romFile.name}.srm",
                "paprium.srm",
                "PAPRIUM.srm"
            ).distinct()
            for (name in names) {
                val dst = File(romFile.parentFile, name)
                if (!dst.exists() || dst.length() == 0L) {
                    dst.writeBytes(srmBytes)
                }
            }
        }

        return romFile
    }

    private val romFile = resolvePapriumRom()

    private val retroViewData = GLRetroViewData(context).apply {
        coreFilePath = "libcore.so"
        gameFilePath = romFile.absolutePath
        romFile.parentFile?.absolutePath?.let { dirPath ->
            setOptionalDir(this, listOf("savesDirectory", "saveDirectory"), dirPath)
            setOptionalDir(this, listOf("systemDirectory"), dirPath)
        }
        shader = GLRetroView.SHADER_SHARP
        variables = getCoreVariables()

        saveRAMState = when {
            storage.sram.exists() && storage.sram.length() > 0L -> storage.sram.readBytes()
            else -> initialSrmBytes
        }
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
