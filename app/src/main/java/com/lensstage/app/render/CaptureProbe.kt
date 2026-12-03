package com.lensstage.app.render

import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SceneCaptureCameraPoseMode
import com.pico.spatial.core.ecs.SceneCaptureComponent
import com.pico.spatial.core.ecs.SceneCaptureFilterMode
import com.pico.spatial.core.ecs.SceneCaptureMode
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.RenderTextureDescriptor
import com.pico.spatial.core.ecs.resource.Resource
import com.pico.spatial.core.ecs.resource.TexturePixelFormat
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3

/** A fixed monitor watches a calibration target several metres to the player's right. */
internal class CaptureProbe : AutoCloseable {
    val root = Entity()
    private val resources = mutableListOf<Resource>()
    private lateinit var marker: Entity

    fun initialize() {
        val format = TexturePixelFormat.RGBA8_UNORM
        check(TextureResource.isRenderTexturePixelFormatSupported(format)) { "RGBA8 target unsupported" }
        val target = own(TextureResource.createRenderTexture(RenderTextureDescriptor(1024, 576, format), "LensStage probe"))
        val screen = own(UnlitMaterial.create()).apply {
            setBaseColor(Color4.WHITE)
            setBaseColorTextureParameter(MaterialTextureParameter(target))
        }
        child("Viewfinder", Vector3(0f, 1.55f, -2f)).components.set(
            ModelComponent(own(MeshResource.createPlane(1.6f, 0.9f)), screen)
        )

        val orange = own(UnlitMaterial.create()).apply { setBaseColor(Color4(1f, 0.22f, 0.02f, 1f)) }
        marker = child("Moving marker", Vector3(5.55f, 1.58f, -3f))
        marker.components.set(ModelComponent(own(MeshResource.createBox(Vector3(0.28f))), orange))
        val cyan = own(UnlitMaterial.create()).apply { setBaseColor(Color4(0.02f, 0.7f, 0.8f, 1f)) }
        val reference = child("Fixed reference", Vector3(6f, 1.28f, -3f))
        reference.components.set(ModelComponent(own(MeshResource.createBox(Vector3(1.35f, 0.06f, 0.1f))), cyan))

        val camera = child("Probe camera", Vector3(6f, 1.55f, -1.5f))
        val capture = SceneCaptureComponent()
        camera.components.set(capture)
        capture.cameraPoseMode = SceneCaptureCameraPoseMode.ENTITY_TRANSFORM
        capture.filterMode = SceneCaptureFilterMode.INCLUDE_RENDER_LIST_ONLY
        capture.addEntityToRenderList(marker, false)
        capture.addEntityToRenderList(reference, false)
        capture.setPerspectiveCameraParameters(50f, 16f / 9f, 0.05f, 10f)
        capture.backgroundColor = Color4(0.045f, 0.06f, 0.09f, 1f)
        check(capture.setColorRenderTarget(target)) { "Runtime rejected probe color target" }
        capture.captureIntervalSeconds = 0.1f
        capture.captureMode = SceneCaptureMode.LOOP
        Log.i(TAG, "1024x576 target bound=${capture.colorRenderTarget?.valid} mode=${capture.captureMode}")
    }

    fun positionMarker(right: Boolean) {
        marker.transform.setPosition(Vector3(if (right) 6.45f else 5.55f, 1.58f, -3f))
    }

    private fun child(name: String, position: Vector3) = Entity().also {
        root.addChild(it)
        it.setName(name)
        it.transform.setPosition(position)
    }

    private val Entity.transform get() = checkNotNull(components.get<TransformComponent>())

    private fun <T : Resource> own(resource: T): T = resource.also {
        resources.add(it)
        it.toGlobal()
    }

    override fun close() {
        if (root.valid) root.destroy()
        resources.asReversed().forEach { it.close() }
        resources.clear()
    }

    private companion object {
        const val TAG = "LensStageProbe"
    }
}
