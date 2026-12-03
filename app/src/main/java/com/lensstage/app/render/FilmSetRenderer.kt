package com.lensstage.app.render

import android.content.res.AssetManager
import android.graphics.BitmapFactory
import android.util.Log
import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.animation.AnimationBindTarget
import com.pico.spatial.core.ecs.animation.EaseType
import com.pico.spatial.core.ecs.animation.TweenAnimation
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.math.Transform
import com.lensstage.app.state.LensStageStore
import kotlinx.coroutines.delay

const val TABLE_SCALE = .135f

private val Entity.pose get() = checkNotNull(components.get<TransformComponent>())
private fun V3.vector() = Vector3(x,y,z)
private fun V3.angles() = EulerAngles(x,y,z)

/** Each container owns its ECS resources; both project the same metre-space film set. */
internal class FilmSetRenderer(private val studio: Boolean, private val assets: AssetManager) : AutoCloseable {
    val root = Entity()
    private val viewYaw = Entity().also { root.addChild(it) }
    private val world = Entity().also { viewYaw.addChild(it) }
    private val resources = mutableListOf<Resource>()
    private val meshes = mutableMapOf<Solid, MeshResource>()
    private val materials = mutableMapOf<Float, PhysicallyBasedMaterial>()
    private val objects = mutableMapOf<Int, Entity>()
    private val lights = mutableMapOf<Int, SpotLightComponent>()
    private val skyTextures = mutableMapOf<Style, TextureResource>()
    private var skyMaterial: UnlitMaterial? = null
    private var appliedSkyStyle: Style? = null
    private var appliedSkyFade: Float = -1f
    private var previous: SetState? = null
    private var lastScale = -1f
    private var animating = false
    private var finder: Viewfinder? = null
    fun attachMonitor(entity: Entity) {
        finder = Viewfinder(entity, world).also { it.initialize() }
    }
    fun setFlash(alpha: Float) {
        finder?.setFlash(alpha)
    }

    fun tableDelta(delta: Vector3): V3 {
        // Subtraction removes the window origin; inverse scale and tabletop tilt both apply.
        val local = world.convertPositionFrom(delta, root) - world.convertPositionFrom(Vector3(0f), root)
        return V3(local.x, local.y, local.z)
    }

    suspend fun transition(returning: Boolean) {
        val camera = LensStageStore.state.value.camera
        val table = Transform(Vector3(0f,-.38f,-1.35f), EulerAngles(15f,-9f,0f), Vector3(TABLE_SCALE))
        val stage = Transform((camera.position * -1f).vector(), EulerAngles(0f,0f,0f), Vector3(1f))
        val tween = TweenAnimation.createTweenAnimation(bindTarget = AnimationBindTarget.bindTransform(),
            from = if (returning) stage else table, to = if (returning) table else stage,
            duration = .8f, easeType = EaseType.EASE_INOUT)
        animating = true
        try {
            AnimationResource.generateWithTweenAnimation(tween).use { animation ->
                animation.toGlobal()
                world.playAnimation(animation).use { playback ->
                    val duration = playback.getDuration()
                    while (playback.valid && !playback.isComplete()) {
                        val t = (playback.getTime() / duration).coerceIn(0f,1f)
                        LensStageStore.transition(if (returning) 1f-t else t)
                        delay(24)
                    }
                    Log.i("LensStage", "Completed native transform duration=$duration returning=$returning")
                }
            }
        } finally {
            animating = false
        }
        LensStageStore.transition(if (returning) 0f else 1f)
        // Keep the endpoint after native playback releases its binding.
        lastScale = -1f
        sync(LensStageStore.state.value)
    }

    fun initialize(state: SetState) {
        root.setName(if (studio) "LensStage studio" else "LensStage miniature")
        studioSurfaces.take(if (studio) 2 else 1).forEach { box(world,it.center,it.size,it.shade) }
        val fill = Entity()
        world.addChild(fill)
        fill.pose.setEulerAngles(EulerAngles(-48f,-28f,0f))
        fill.components.set(DirectionalLightComponent(Color4(.93f,.95f,1f,1f), 550f, false))
        if (studio) {
            val skyDome = Entity()
            skyDome.setName("LensStage skydome")
            viewYaw.addChild(skyDome)
            val skyMesh = own(MeshResource.createSphere(38f))
            val skyMat = own(UnlitMaterial.create()).apply {
                setCullingMode(MaterialCullingMode.NONE)
                setApplyToneMapping(false)
                setBaseColor(Color4(0f, 0f, 0f, 1f))
            }
            skyDome.components.set(ModelComponent(skyMesh, skyMat))
            skyMaterial = skyMat
            applySky(state.style, state.progress)
        }
        sync(state)
        Log.i("LensStage", "Ready ${if (studio) "studio" else "table"} with ${objects.size} props")
    }

    private fun applySky(style: Style, fade: Float) {
        val mat = skyMaterial ?: return
        val clamped = fade.coerceIn(0f, 1f)
        if (appliedSkyStyle != style) {
            val tex = skyTextures.getOrPut(style) {
                val bmp = assets.open("sky/${style.folder}.jpg").use(BitmapFactory::decodeStream)
                checkNotNull(bmp) { "Missing skydome asset for ${style.folder}" }
                try {
                    own(TextureResource.create(bmp))
                } finally {
                    bmp.recycle()
                }
            }
            mat.setBaseColorTextureParameter(MaterialTextureParameter(tex))
            appliedSkyStyle = style
            appliedSkyFade = -1f
        }
        if (kotlin.math.abs(appliedSkyFade - clamped) > 0.01f) {
            mat.setBaseColor(Color4(clamped, clamped, clamped, 1f))
            appliedSkyFade = clamped
        }
    }

    fun sync(state: SetState) {
        finder?.lens(state.focal)
        val t = if (studio) state.progress else 0f
        if (studio) applySky(state.style, t)
        val scale = TABLE_SCALE + (1f - TABLE_SCALE) * t
        val camera = state.camera
        if (!animating && (lastScale != scale || (studio && previous?.camera != camera))) {
            if (studio) {
                // Inverse view transform around eye level; headset tracking stays additive.
                root.pose.setPosition(Vector3(0f,1.43f,0f))
                root.pose.setEulerAngles(EulerAngles(-camera.pitch*t,0f,0f))
                viewYaw.pose.setEulerAngles(EulerAngles(0f,-camera.yaw*t,0f))
                world.pose.setPosition(Vector3(-camera.position.x*t,
                    -.38f*(1f-t) - camera.position.y*t, -1.35f*(1f-t) - camera.position.z*t))
                world.pose.setEulerAngles(EulerAngles(15f*(1f-t),-9f*(1f-t),0f))
            } else {
                world.pose.setPosition(Vector3(0f,-.14f,0f))
                world.pose.setEulerAngles(EulerAngles(15f,-9f,0f))
            }
            world.pose.setScaleVector(Vector3(scale))
        }
        if (previous?.props !== state.props) {
            val live = state.props.mapTo(mutableSetOf()) { it.id }
            for (id in objects.keys - live) {
                lights.remove(id)
                objects.remove(id)?.destroy()
            }
            for (prop in state.props) {
                val node = objects.getOrPut(prop.id) { instantiate(prop) }
                if (previous?.props?.find { it.id == prop.id } != prop) {
                    node.pose.setPosition(prop.position.vector())
                    node.pose.setEulerAngles(prop.rotation.angles())
                    node.pose.setScaleVector(Vector3(prop.scale))
                }
                prop.lamp?.let { settings ->
                    val light = lights.getValue(prop.id)
                    val rgb = settings.gel.rgb
                    light.color = Color4(rgb.x,rgb.y,rgb.z,1f)
                    light.intensity = settings.intensity * scale * scale
                    light.attenuationRadius = 9f * scale
                }
            }
        }
        if (studio && lastScale != scale && previous?.props === state.props) {
            for ((id, light) in lights) {
                val lamp = state.props.first { it.id == id }.lamp ?: continue
                light.intensity = lamp.intensity * scale * scale
                light.attenuationRadius = 9f * scale
            }
        }
        previous = state
        lastScale = scale
    }

    private fun instantiate(prop: Prop): Entity {
        val node = Entity()
        world.addChild(node)
        val name = "prop-${prop.id}"
        node.setName(name)
        val model = when (val spec = prop.model) {
            is Model.Stock -> Entity.load("asset://models/${spec.asset.name.lowercase()}.glb")
            is Model.Blueprint -> primitive(spec.root)
        }
        node.addChild(model)
        fun prepare(entity: Entity) {
            if (entity.components.get<ModelComponent>() != null) {
                entity.components.set(DynamicShadowComponent(true,true))
                if (!studio) {
                    entity.setName(name)
                    entity.createCollisionShapes(false)
                    entity.components.set(InteractableComponent())
                }
            }
            entity.getChildren().forEach(::prepare)
        }
        prepare(model)
        if (prop.lamp != null) {
            val lamp = SpotLightComponent(color = Color4.WHITE, intensity = 1f, attenuationRadius = 9f,
                innerAngle = 19f, outerAngle = 41f, castsShadowEnabled = true)
            node.components.set(lamp)
            lights[prop.id] = lamp
        }
        return node
    }

    private fun primitive(spec: Primitive): Entity = Entity().apply {
        pose.setPosition(spec.position.vector())
        pose.setEulerAngles(spec.rotation.angles())
        pose.setScaleVector(spec.size.vector())
        if (spec.shape != Solid.GROUP) components.set(ModelComponent(mesh(spec.shape), material(spec.shade)))
        spec.children.forEach { addChild(primitive(it)) }
    }

    private fun box(parent: Entity, center: V3, size: V3, shade: Float) {
        val entity = Entity()
        parent.addChild(entity)
        entity.pose.setPosition(center.vector())
        entity.pose.setScaleVector(size.vector())
        entity.components.set(ModelComponent(mesh(Solid.BOX), material(shade)))
        entity.components.set(DynamicShadowComponent(false,true))
    }

    private fun mesh(shape: Solid) = meshes.getOrPut(shape) {
        own(when (shape) {
            Solid.BOX -> MeshResource.createBox(Vector3(1f))
            Solid.SPHERE -> MeshResource.createSphere(.5f)
            Solid.CONE -> MeshResource.createCone(1f,.5f)
            Solid.CYLINDER -> MeshResource.createCylinder(1f,.5f)
            Solid.GROUP -> error("Group has no mesh")
        })
    }

    private fun material(shade: Float) = materials.getOrPut(shade) {
        own(PhysicallyBasedMaterial.create()).apply {
            setBaseColor(Color4(shade,shade,shade,1f))
            setRoughness(.84f)
        }
    }

    private fun <T: Resource> own(value: T): T = value.also { resources.add(it); it.toGlobal() }
    override fun close() {
        finder?.close()
        if (root.valid) root.destroy()
        resources.asReversed().forEach { if (it.valid) it.close() }
        resources.clear()
    }
}
