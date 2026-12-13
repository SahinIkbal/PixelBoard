package com.akshaykadam.pixelboard.patches.gboard.features.keyboard

import com.akshaykadam.pixelboard.patches.gboard.shared.GboardMethodTarget
import com.akshaykadam.pixelboard.patches.gboard.shared.findMutableMethodOrNull
import com.akshaykadam.pixelboard.patches.gboard.shared.gboardPatchesExtensionCarrierPatch
import com.akshaykadam.pixelboard.patches.gboard.shared.isMethodReference
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeAbiCatalog
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeCallEmitter
import com.akshaykadam.pixelboard.patches.gboard.shared.runtimeabi.RuntimeCallId
import com.android.tools.smali.dexlib2.AccessFlags
import com.akshaykadam.pixelboard.patches.shared.Constants.COMPATIBILITY_GBOARD
import com.akshaykadam.pixelboard.patches.shared.addInstructions
import com.akshaykadam.pixelboard.patches.shared.bytecodePatch

internal val gboardDeepgramPatch = bytecodePatch(
    description = "Enable optional hold-to-dictate on the Gboard microphone.",
) {
    compatibleWith(COMPATIBILITY_GBOARD)
    dependsOn(gboardPatchesExtensionCarrierPatch)
    execute {
        // The implementation can move between LatinIME and its obfuscated base classes.
        val latin = "Lcom/android/inputmethod/latin/LatinIME;"
        // Gboard's final onComputeInsets can live on an obfuscated ancestor.
        // Outside bubble mode continue into the unmodified keyboard logic.
        val insetsCall = RuntimeCallId.DEEPGRAM_BUBBLE_INSETS
        var owner = latin
        while (owner != "Landroid/inputmethodservice/InputMethodService;") {
            val target = GboardMethodTarget(
                owner, "onComputeInsets", listOf("Landroid/inputmethodservice/InputMethodService\$Insets;"), "V",
            )
            val method = findMutableMethodOrNull(target)
            val body = method?.implementation
            if (method != null && body != null) {
                if (body.registerCount > 2 &&
                    body.instructions.none { it.isMethodReference(RuntimeAbiCatalog.abi(insetsCall).reference) }
                ) {
                    method.addInstructions(
                        0,
                        """
                        ${RuntimeCallEmitter.invoke(insetsCall, "p0 .. p1")}
                        move-result v0
                        if-eqz v0, :stock_insets
                        return-void
                        :stock_insets
                        nop
                        """.trimIndent(),
                    )
                }
                break
            }
            owner = runCatching { mutableClassDefBy(owner).superclass }.getOrNull() ?: break
        }
        val parameters = listOf("Landroid/view/inputmethod/EditorInfo;", "Z")
        var type = latin
        val call = RuntimeCallId.DEEPGRAM_INPUT_START
        while (type != "Landroid/inputmethodservice/InputMethodService;") {
            val target = GboardMethodTarget(
                type, "onStartInputView", parameters, "V",
            )
            val method = findMutableMethodOrNull(target)
            val body = method?.implementation
            if (method != null && body != null) {
                if (body.instructions.none { it.isMethodReference(RuntimeAbiCatalog.abi(call).reference) }) {
                    method.addInstructions(0, RuntimeCallEmitter.invoke(call, "p0 .. p0"))
                }
                return@execute
            }
            type = runCatching { mutableClassDefBy(type).superclass }.getOrNull() ?: break
        }
        // If Gboard inherits the framework implementation, preserve it in an override.
        if (type == "Landroid/inputmethodservice/InputMethodService;") {
            val parent = mutableClassDefBy(latin).superclass ?: return@execute
            GboardMethodTarget(latin, "onStartInputView", parameters, "V").installHelper(
                this, "onStartInputView", AccessFlags.PUBLIC.value, 3,
                """
                    invoke-super {p0, p1, p2}, $parent->onStartInputView(Landroid/view/inputmethod/EditorInfo;Z)V
                    ${RuntimeCallEmitter.invoke(call, "p0 .. p0")}
                    return-void
                """.trimIndent(),
            )
        }
    }
}
