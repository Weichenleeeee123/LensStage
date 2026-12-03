package com.lensstage.app.content

import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.pico.spatial.core.ecs.AntiAliasingMode
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.DynamicShadowComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.PostProcessingConfig
import com.pico.spatial.core.ecs.SceneCaptureCameraPoseMode
import com.pico.spatial.core.ecs.SceneCaptureComponent
import com.pico.spatial.core.ecs.SceneCaptureFilterMode
import com.pico.spatial.core.ecs.SceneCaptureMode
import com.pico.spatial.core.ecs.SpotLightComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.RenderTextureDescriptor
import com.pico.spatial.core.ecs.resource.TexturePixelFormat
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView

private const val TAG = "LensStageM0"

@Composable
fun HomeStage() {
    val trackedEntities = remember { mutableListOf<Entity>() }
    val trackedTextures = remember { mutableListOf<TextureResource>() }
    val trackedMeshes = remember { mutableListOf<MeshResource>() }
    val trackedMaterials = remember { mutableListOf<com.pico.spatial.core.ecs.resource.Material>() }

    DisposableEffect(Unit) {
        onDispose {
            trackedEntities.forEach { entity ->
                if (entity.valid) entity.destroy()
            }
            trackedEntities.clear()
            trackedMaterials.forEach { mat ->
                if (mat.valid) mat.close()
            }
            trackedMaterials.clear()
            trackedMeshes.forEach { mesh ->
                if (mesh.valid) mesh.close()
            }
            trackedMeshes.clear()
            trackedTextures.forEach { tex ->
                if (tex.valid) tex.close()
            }
            trackedTextures.clear()
        }
    }

    SpatialView(
        modifier = Modifier.fillMaxSize(),
        initial = { content, _ ->
            try {
                // 1. Whitebox studio materials
                val studioWhiteMat = PhysicallyBasedMaterial.create().apply {
                    setBaseColor(Color4(0.92f, 0.92f, 0.94f, 1f))
                    toGlobal()
                }
                val floorMat = PhysicallyBasedMaterial.create().apply {
                    setBaseColor(Color4(0.28f, 0.30f, 0.35f, 1f))
                    toGlobal()
                }
                val accentRedMat = PhysicallyBasedMaterial.create().apply {
                    setBaseColor(Color4(0.88f, 0.24f, 0.24f, 1f))
                    toGlobal()
                }
                trackedMaterials.addAll(listOf(studioWhiteMat, floorMat, accentRedMat))

                // 2. Whitebox film set around (0, -0.55, -2.1)
                val stageRoot = Entity().apply {
                    setName("WhiteboxFilmSet")
                    components.set(
                        TransformComponent(
                            Vector3(0f, -0.55f, -2.1f),
                            EulerAngles(0f, 0f, 0f),
                            Vector3(1f, 1f, 1f),
                        )
                    )
                }
                content.addEntity(stageRoot)
                trackedEntities.add(stageRoot)

                fun addWhiteboxPart(
                    name: String,
                    mesh: MeshResource,
                    material: PhysicallyBasedMaterial,
                    position: Vector3,
                    rotation: EulerAngles = EulerAngles(0f, 0f, 0f),
                    castsShadow: Boolean = true,
                    receivesShadow: Boolean = true,
                ): Entity {
                    mesh.toGlobal()
                    trackedMeshes.add(mesh)
                    val entity = Entity().apply {
                        setName(name)
                        components.set(TransformComponent(position, rotation, Vector3(1f, 1f, 1f)))
                        components.set(ModelComponent(mesh, material))
                        components.set(
                            DynamicShadowComponent(
                                castsShadowEnabled = castsShadow,
                                receivesShadowEnabled = receivesShadow,
                            )
                        )
                    }
                    stageRoot.addChild(entity)
                    trackedEntities.add(entity)
                    return entity
                }

                // Stage floor
                addWhiteboxPart(
                    name = "StageFloor",
                    mesh = MeshResource.createBox(Vector3(3.2f, 0.06f, 3.2f)),
                    material = floorMat,
                    position = Vector3(0f, -0.03f, 0f),
                    castsShadow = false,
                    receivesShadow = true,
                )

                // Minimalist actor figure (pedestal + torso + head)
                addWhiteboxPart(
                    name = "ActorPedestal",
                    mesh = MeshResource.createBox(Vector3(0.45f, 0.08f, 0.45f)),
                    material = studioWhiteMat,
                    position = Vector3(0f, 0.04f, 0f),
                )
                addWhiteboxPart(
                    name = "ActorTorso",
                    mesh = MeshResource.createCapsule(0.85f, 0.16f),
                    material = studioWhiteMat,
                    position = Vector3(0f, 0.54f, 0f),
                )
                addWhiteboxPart(
                    name = "ActorHead",
                    mesh = MeshResource.createSphere(0.14f),
                    material = studioWhiteMat,
                    position = Vector3(0f, 1.15f, 0f),
                )

                // Architectural pillars + lintel arch behind actor
                addWhiteboxPart(
                    name = "ArchPillarLeft",
                    mesh = MeshResource.createBox(Vector3(0.24f, 1.75f, 0.24f)),
                    material = studioWhiteMat,
                    position = Vector3(-0.75f, 0.875f, -0.65f),
                )
                addWhiteboxPart(
                    name = "ArchPillarRight",
                    mesh = MeshResource.createBox(Vector3(0.24f, 1.75f, 0.24f)),
                    material = studioWhiteMat,
                    position = Vector3(0.75f, 0.875f, -0.65f),
                )
                addWhiteboxPart(
                    name = "ArchLintel",
                    mesh = MeshResource.createBox(Vector3(1.9f, 0.22f, 0.28f)),
                    material = studioWhiteMat,
                    position = Vector3(0f, 1.85f, -0.65f),
                )

                // Dramatic warm spotlight + cool fill directional light
                val warmSpotLight = Entity().apply {
                    setName("WarmKeySpotlight")
                    components.set(
                        TransformComponent(
                            Vector3(-1.35f, 1.45f, -0.95f),
                            EulerAngles(-40f, -48f, 0f),
                            Vector3(1f, 1f, 1f),
                        )
                    )
                    components.set(
                        SpotLightComponent(
                            color = Color4(1.0f, 0.85f, 0.66f, 1f),
                            intensity = 22000f,
                            attenuationRadius = 12f,
                            innerAngle = 18f,
                            outerAngle = 38f,
                            castsShadowEnabled = true,
                        )
                    )
                }
                content.addEntity(warmSpotLight)
                trackedEntities.add(warmSpotLight)

                val coolFillLight = Entity().apply {
                    setName("CoolFillLight")
                    components.set(
                        TransformComponent(
                            Vector3(1.5f, 1.2f, -0.5f),
                            EulerAngles(-35f, 45f, 0f),
                            Vector3(1f, 1f, 1f),
                        )
                    )
                    components.set(
                        DirectionalLightComponent(
                            color = Color4(0.72f, 0.84f, 1.0f, 1f),
                            intensity = 650f,
                            castsShadowEnabled = false,
                        )
                    )
                }
                content.addEntity(coolFillLight)
                trackedEntities.add(coolFillLight)

                // 3. Probe RenderTexture format support
                val rgbaUnormOk = TextureResource.isRenderTexturePixelFormatSupported(TexturePixelFormat.RGBA8_UNORM)
                val rgbaSrgbOk = TextureResource.isRenderTexturePixelFormatSupported(TexturePixelFormat.RGBA8_SRGB)
                val depth24Ok = TextureResource.isRenderTexturePixelFormatSupported(TexturePixelFormat.DEPTH24_STENCIL8)
                Log.i(
                    TAG,
                    "RenderTexture support -> RGBA8_UNORM=$rgbaUnormOk, RGBA8_SRGB=$rgbaSrgbOk, DEPTH24_STENCIL8=$depth24Ok"
                )

                val chosenFormat = when {
                    rgbaUnormOk -> TexturePixelFormat.RGBA8_UNORM
                    rgbaSrgbOk -> TexturePixelFormat.RGBA8_SRGB
                    else -> null
                }

                if (chosenFormat == null) {
                    Log.e(TAG, "No supported RGBA8 RenderTexture pixel format on this runtime!")
                    return@SpatialView
                }

                val renderWidth = 1024
                val renderHeight = 576
                val colorTarget = TextureResource.createRenderTexture(
                    descriptor = RenderTextureDescriptor(
                        width = renderWidth,
                        height = renderHeight,
                        pixelFormat = chosenFormat,
                    ),
                    name = "lensstage_viewfinder_color",
                ).apply { toGlobal() }
                trackedTextures.add(colorTarget)

                // 4. Floating 16:9 Viewfinder Monitor Plane (eye-level right side in Stage)
                val monitorMat = UnlitMaterial.create().apply {
                    setBaseColor(Color4.WHITE)
                    setBaseColorTextureParameter(MaterialTextureParameter(colorTarget))
                    toGlobal()
                }
                trackedMaterials.add(monitorMat)

                val monitorMesh = MeshResource.createPlane(0.84f, 0.4725f, 0.02f).apply { toGlobal() }
                trackedMeshes.add(monitorMesh)

                val monitorEntity = Entity().apply {
                    setName("ViewfinderMonitor")
                    components.set(
                        TransformComponent(
                            Vector3(0.62f, 1.18f, -1.65f),
                            EulerAngles(0f, -22f, 0f),
                            Vector3(1f, 1f, 1f),
                        )
                    )
                    components.set(ModelComponent(monitorMesh, monitorMat))
                }
                content.addEntity(monitorEntity)
                trackedEntities.add(monitorEntity)

                // 5. Virtual Camera Marker + SceneCaptureComponent
                val camProxyMesh = MeshResource.createBox(Vector3(0.10f, 0.07f, 0.14f)).apply { toGlobal() }
                trackedMeshes.add(camProxyMesh)

                val captureEntity = Entity().apply {
                    setName("VirtualCameraRig")
                    components.set(
                        TransformComponent(
                            Vector3(-0.68f, 0.85f, -1.15f),
                            EulerAngles(-18f, -34f, 0f),
                            Vector3(1f, 1f, 1f),
                        )
                    )
                    components.set(ModelComponent(camProxyMesh, accentRedMat))
                }
                val captureComponent = SceneCaptureComponent().apply {
                    cameraPoseMode = SceneCaptureCameraPoseMode.ENTITY_TRANSFORM
                    captureMode = SceneCaptureMode.LOOP
                    captureIntervalSeconds = 0.033f
                    filterMode = SceneCaptureFilterMode.EXCLUDE_RENDER_LIST
                    backgroundColor = Color4(0.08f, 0.09f, 0.13f, 1f)
                    shadowingEnabled = true
                    useGlobalIBL = true
                    antiAliasingMode = AntiAliasingMode.MSAA_4X
                    postProcessing = PostProcessingConfig(perObjectToneMappingEnabled = true)
                    setPerspectiveCameraParameters(
                        verticalFieldOfViewDegrees = 42f,
                        aspectRatio = renderWidth.toFloat() / renderHeight.toFloat(),
                        nearPlaneMeters = 0.1f,
                        farPlaneMeters = 30f,
                    )
                }
                captureEntity.components.set(captureComponent)

                // Must add captureEntity to container BEFORE binding RenderTexture target
                content.addEntity(captureEntity)
                trackedEntities.add(captureEntity)

                captureComponent.addEntityToRenderList(monitorEntity, includeChildren = true)
                captureComponent.addEntityToRenderList(captureEntity, includeChildren = true)
                val colorTargetBound = captureComponent.setColorRenderTarget(colorTarget)

                var depthTargetBound = false
                if (depth24Ok) {
                    val depthTarget = TextureResource.createRenderTexture(
                        descriptor = RenderTextureDescriptor(
                            width = renderWidth,
                            height = renderHeight,
                            pixelFormat = TexturePixelFormat.DEPTH24_STENCIL8,
                        ),
                        name = "lensstage_viewfinder_depth",
                    ).apply { toGlobal() }
                    trackedTextures.add(depthTarget)
                    depthTargetBound = captureComponent.setDepthRenderTarget(depthTarget)
                }

                Log.i(
                    TAG,
                    "SceneCapture initialized: format=$chosenFormat, colorTargetBound=$colorTargetBound, depthTargetBound=$depthTargetBound, valid=${colorTarget.valid}"
                )
            } catch (t: Throwable) {
                Log.e(TAG, "M0 probe initialization failed", t)
            }
        },
    )
}
