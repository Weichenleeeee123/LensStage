package com.lensstage.app

import com.lensstage.app.ai.directionContext
import com.lensstage.app.domain.*
import com.lensstage.app.state.SceneProjectStore
import com.lensstage.app.state.SetState
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class DirectionMemoryTest {
    private val beat = "访客隔着拱门望向柜台"
    private val cast = listOf(
        stock(1, Asset.GLANCE, V3(z = 2f)).copy(direction = DirectionTag("visitor", beat, listOf(
            DirectionLink("looks_at", "counter", "door"), DirectionLink("faces", "counter")
        ))),
        stock(2, Asset.ARCH, V3()).copy(direction = DirectionTag("door", beat, emptyList())),
        Prop(3, CodeCadEngine.compileToModel("柜台", "box(2,1,.5)").first, V3(z = -2f),
            direction = DirectionTag("counter", beat, emptyList())),
        stock(4, Asset.SOFT, V3(y = 3f))
    )

    @Test fun draftAndProjectRoundTripThenResolveRenumberedProps() {
        val directory = Files.createTempDirectory("lensstage-direction").toFile()
        val projects = SceneProjectStore(directory)
        val scene = SetState(props = cast)
        projects.saveDraft(scene)
        val saved = projects.save(scene, "大厅")
        val restored = SceneProjectStore(directory)
        assertEquals(scene, restored.loadDraft())
        val loaded = checkNotNull(restored.load(saved.projectId))
        assertEquals(cast, loaded.props)
        assertNull(loaded.props.last().direction)
        val context = directionContext(loaded.props.reversed().map { it.copy(id = it.id * 11) })
        assertEquals(beat, context.getString("beat"))
        val links = context.getJSONArray("relations")
        assertEquals(2, links.length())
        val sightline = links.getJSONObject(0)
        assertEquals("looks_at", sightline.getString("kind"))
        assertEquals(11, sightline.getInt("subject"))
        assertEquals(33, sightline.getInt("target"))
        assertEquals(22, sightline.getInt("via"))
        assertFalse(links.getJSONObject(1).has("via"))
    }

    @Test fun missingAndAmbiguousKeysNeverResolveToAnotherObject() {
        fun relations(props: List<Prop>) = directionContext(props).getJSONArray("relations")
        val withoutDoor = relations(cast.filterNot { it.id == 2 })
        assertEquals(1, withoutDoor.length())
        assertEquals("faces", withoutDoor.getJSONObject(0).getString("kind"))
        assertEquals(0, relations(cast.filterNot { it.id == 3 }).length())
        assertEquals(0, relations(cast + cast[2].copy(id = 9)).length())
        assertEquals(0, relations(cast + cast[0].copy(id = 10)).length())
        assertEquals(0, relations(cast.map { it.copy(direction = null) }).length())
    }
}
