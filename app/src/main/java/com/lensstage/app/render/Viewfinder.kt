package com.lensstage.app.render

import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.lensstage.app.domain.verticalFov

/** The studio already applies the inverse rig transform to the set. The camera stays at eye level. */
internal class Viewfinder(val root: Entity, private val set: Entity) : AutoCloseable {
    private val resources = mutableListOf<Resource>()
    private val camera = SceneCaptureComponent()
    private var focal = 0
    private var flashPlane: Entity? = null
    private var flashMat: UnlitMaterial? = null

    fun initialize() {
        val target = own(TextureResource.createRenderTexture(
            RenderTextureDescriptor(1024,576,TexturePixelFormat.RGBA8_UNORM),"LensStage optical frame"))
        val observer = child(root, "Film camera", Vector3(0f,1.43f,0f))
        observer.components.set(camera)
        camera.cameraPoseMode = SceneCaptureCameraPoseMode.ENTITY_TRANSFORM
        camera.filterMode = SceneCaptureFilterMode.INCLUDE_RENDER_LIST_ONLY
        camera.addEntityToRenderList(set,true)
        camera.shadowingEnabled = true
        camera.backgroundColor = Color4(.025f,.03f,.04f,1f)
        check(camera.setColorRenderTarget(target))
        camera.captureIntervalSeconds = .05f
        camera.captureMode = SceneCaptureMode.LOOP

        val screen = child(root,"Cinema monitor",Vector3(0f,1.63f,-1.55f))
        val film = own(UnlitMaterial.create()).apply {
            setBaseColor(Color4.WHITE)
            setBaseColorTextureParameter(MaterialTextureParameter(target))
        }
        val screenMesh = own(MeshResource.createPlane(.96f,.54f))
        screen.components.set(ModelComponent(screenMesh,film))
        val flash = own(UnlitMaterial.create(BlendingMode.TRANSPARENT)).apply {
            setDepthWrite(false)
            setBaseColor(Color4(1f, 1f, 1f, 0f))
        }
        val fPlane = child(screen, "Shutter flash", Vector3(0f, 0f, .003f)).apply {
            components.get<TransformComponent>()!!.setScaleVector(Vector3(0f))
            components.set(ModelComponent(screenMesh, flash))
        }
        flashMat = flash
        flashPlane = fPlane
        val ink = own(UnlitMaterial.create()).apply { setBaseColor(Color4(.60f,.64f,.62f,1f)) }
        val unit = own(MeshResource.createBox(Vector3(1f)))
        fun rule(x: Float,y: Float,w: Float,h: Float) {
            val line = child(screen,"Frame guide",Vector3(x,y,.0015f))
            line.components.get<TransformComponent>()!!.setScaleVector(Vector3(w,h,.0005f))
            line.components.set(ModelComponent(unit,ink))
        }
        for (side in listOf(-1,1)) {
            rule(side*.16f,0f,.0008f,.54f)
            rule(0f,side*.09f,.96f,.0008f)
            rule(side*.432f,0f,.001f,.486f)
            rule(0f,side*.243f,.864f,.001f)
        }
        lens(24)
    }

    fun setFlash(alpha: Float) {
        val a = alpha.coerceIn(0f, 1f)
        val plane = flashPlane ?: return
        val mat = flashMat ?: return
        if (a <= 0.01f) {
            plane.components.get<TransformComponent>()?.setScaleVector(Vector3(0f))
        } else {
            plane.components.get<TransformComponent>()?.setScaleVector(Vector3(1f))
            mat.setBaseColor(Color4(1f, 1f, 1f, a))
        }
    }
    fun lens(mm: Int) {
        if (mm == focal) return
        camera.setPerspectiveCameraParameters(verticalFov(mm),16f/9f,.05f,60f)
        focal = mm
    }
    private fun child(parent: Entity,name: String,position: Vector3) = Entity().also {
        parent.addChild(it)
        it.setName(name)
        it.components.get<TransformComponent>()!!.setPosition(position)
    }
    private fun <T: Resource> own(resource: T) = resource.also { resources.add(it); it.toGlobal() }
    override fun close() {
        if (root.valid) root.destroy()
        resources.asReversed().forEach { if (it.valid) it.close() }
    }
}
