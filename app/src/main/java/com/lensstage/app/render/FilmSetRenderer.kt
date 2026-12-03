package com.lensstage.app.render

import android.util.Log
import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import com.pico.spatial.core.ecs.*
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3

const val TABLE_SCALE = .135f

private val Entity.pose get() = checkNotNull(components.get<TransformComponent>())
private fun V3.vector() = Vector3(x,y,z)
private fun V3.angles() = EulerAngles(x,y,z)

/** Each container owns its ECS resources; both project the same metre-space film set. */
internal class FilmSetRenderer(private val studio: Boolean) : AutoCloseable {
    val root = Entity()
    private val viewYaw = Entity().also { root.addChild(it) }
    private val world = Entity().also { viewYaw.addChild(it) }
    private val resources = mutableListOf<Resource>()
    private val meshes = mutableMapOf<Solid, MeshResource>()
    private val materials = mutableMapOf<Float, PhysicallyBasedMaterial>()
    private val objects = mutableMapOf<Int, Entity>()
    private val lights = mutableMapOf<Int, SpotLightComponent>()
    private var previous: SetState? = null
    private var lastScale = -1f

    fun initialize(state: SetState) {
        root.setName(if (studio) "LensStage studio" else "LensStage miniature")
        box(world, V3(0f,-.07f,0f), V3(5.15f,.14f,3.55f), .32f)
        if (studio) {
            box(world,V3(0f,-.20f,0f),V3(45f,.1f,45f),.20f)
            box(world,V3(0f,4f,-7f),V3(30f,10f,.12f),.25f)
        }
        val fill = Entity()
        world.addChild(fill)
        fill.pose.setEulerAngles(EulerAngles(-48f,-28f,0f))
        fill.components.set(DirectionalLightComponent(Color4(.93f,.95f,1f,1f), 550f, false))
        sync(state)
        Log.i("LensStage", "Ready ${if (studio) "studio" else "table"} with ${objects.size} props")
    }

    fun sync(state: SetState) {
        val t = if (studio) state.progress else 0f
        val scale = TABLE_SCALE + (1f - TABLE_SCALE) * t
        val camera = state.camera
        if (lastScale != scale || (studio && previous?.camera != camera)) {
            if (studio) {
                // Inverse view transform around eye level; headset tracking stays additive.
                root.pose.setPosition(Vector3(0f,1.43f,0f))
                root.pose.setEulerAngles(EulerAngles(-camera.pitch*t,0f,0f))
                viewYaw.pose.setEulerAngles(EulerAngles(0f,-camera.yaw*t,0f))
                world.pose.setPosition(Vector3(-camera.position.x*t,
                    -.38f*(1f-t) - camera.position.y*t, -1.35f*(1f-t) - camera.position.z*t))
            } else {
                world.pose.setPosition(Vector3(0f,-.14f,0f))
            }
            world.pose.setScaleVector(Vector3(scale))
        }
        if (previous?.props !== state.props || lastScale != scale) {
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
        if (root.valid) root.destroy()
        resources.asReversed().forEach { if (it.valid) it.close() }
        resources.clear()
    }
}
