package com.aura.aura_ui.agentcore

import ai.koog.agents.core.tools.ToolDescriptor
import ai.koog.agents.core.tools.ToolParameterDescriptor
import ai.koog.agents.core.tools.ToolParameterType
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** The phone's flashlight, as a tool for the agent and for the locked phone. Needs no Camera permission. */
val TORCH = ToolDescriptor(
    name = "torch",
    description = "Turn the phone's torch (flashlight) on or off.",
    requiredParameters = listOf(ToolParameterDescriptor("on", "true for on, false for off.", ToolParameterType.Boolean)),
)

/** Turns the torch on or off and says so, or says why it could not. Android turns it off when AURA's process ends. */
fun setTorch(context: Context, args: JsonObject): SourceResult {
    val on = (args["on"] as? JsonPrimitive)?.booleanOrNull ?: return SourceResult("torch needs on: true or false", isError = true)
    return try {
        val cameras = context.getSystemService(CameraManager::class.java)
        // The first camera is not always the one with the flash.
        val withFlash = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return SourceResult("This phone has no torch.", isError = true)
        cameras.setTorchMode(withFlash, on)
        SourceResult("The torch is ${if (on) "on" else "off"}.")
    } catch (e: Exception) {
        SourceResult("The torch could not be changed: ${e.message ?: "the camera is in use"}.", isError = true)
    }
}

fun torchTool(context: Context) = NativeTool(ToolSpec(TORCH, ToolRisk.ACT, ToolOrigin.NATIVE, ToolHub.CORE, resultOrigin = null)) { args, _ -> setTorch(context, args) }
