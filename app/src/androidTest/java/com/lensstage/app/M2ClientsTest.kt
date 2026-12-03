package com.lensstage.app

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lensstage.app.ai.*
import com.lensstage.app.domain.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class M2ClientsTest {
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val settings=AiSettings(key="test-transport-only")
    private fun bytes(name: String)=ctx.assets.open(name).use { it.readBytes() }
    private abstract class Stub : AiTransport {
        override suspend fun get(settings: AiSettings,route: String): JSONObject = error("Unexpected get")
        override suspend fun edit(settings: AiSettings,prompt: String,guide: ByteArray,cast: ByteArray): JSONObject =
            error("Unexpected edit")
        override suspend fun download(url: String): ByteArray = error("Unexpected download")
    }

    @Test fun multimodalBlueprintReturnsIndividuallyEditableObjects() = runBlocking {
        val ref=bytes(Style.NEON.asset("cast"))
        val client=SceneBlueprintClient(object: Stub() {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
                assertEquals("chat/completions",route)
                val parts=body.getJSONArray("messages").getJSONObject(1).getJSONArray("content")
                assertEquals("Window scene",parts.getJSONObject(0).getString("text"))
                assertEquals(dataUri("image/jpeg",ref),parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
                val message=JSONObject().put("content",bytes("blueprints/neon.json").toString(Charsets.UTF_8))
                return JSONObject().put("choices",JSONArray().put(JSONObject().put("message",message)))
            }
        })
        val result=client.build(ctx,settings,"Window scene",ref,Style.NEON)
        assertEquals("在线布景",result.source)
        assertEquals(result.props.size,result.props.distinctBy { it.id }.size)
        assertTrue(result.props.any { it.model is Model.Blueprint })
        assertEquals(3,result.props.count { it.lamp!=null })
    }

    @Test fun slowPlannerAndRejectedImageRequestUseLabelledOfflinePacks() = runBlocking {
        val slow=object: Stub() {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
                if(route=="chat/completions") delay(30_000)
                error("HTTP 401")
            }
        }
        val result=SceneBlueprintClient(slow).build(ctx,settings,"暖阳下的信使",null,Style.SUN)
        assertTrue(result.source.contains("超时"))
        val shot=frame(Style.SUN)
        val image=ImageGeneratorClient(slow).generate(ctx,settings,shot,1)
        assertEquals("asset:"+Style.SUN.asset("close"),image.image)
        assertTrue(image.source.contains("401"))
    }

    private fun frame(style: Style): Still {
        val guide=File.createTempFile("m2-guide-",".png",ctx.cacheDir)
        val bmp=android.graphics.Bitmap.createBitmap(2,2,android.graphics.Bitmap.Config.ARGB_8888)
        guide.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        bmp.recycle()
        return Still(guide.nameWithoutExtension,1,50,style,"雨夜巷口",Camera(),"camera-left key",guide,47.0)
    }
    @Test fun imageRequestCarriesBothOriginalImagesAndStoresReturnedBytes() = runBlocking {
        val shot=frame(Style.RAIN)
        val expected=bytes(Style.RAIN.asset("wide"))
        val client=ImageGeneratorClient(object: Stub() {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
                assertEquals("images/generations",route)
                assertEquals(shot.prompt,body.getString("prompt"))
                val images=body.getJSONArray("image")
                assertEquals(2,images.length())
                assertEquals(dataUri("image/png",shot.guide.readBytes()),images.getString(0))
                assertEquals(dataUri("image/jpeg",bytes(Style.RAIN.asset("cast"))),images.getString(1))
                return JSONObject().put("data",JSONArray().put(JSONObject().put("url","https://example.invalid/frame")))
            }
            override suspend fun download(url: String): ByteArray {
                assertTrue(url.endsWith("/frame"))
                return expected
            }
        })
        val result=client.generate(ctx,settings,shot,0)
        assertEquals("在线生成",result.source)
        assertArrayEquals(expected,File(result.image!!).readBytes())
    }

    @Test fun compatibleEditUsesCastAndGuideAndAcceptsBase64() = runBlocking {
        val shot=frame(Style.NEON)
        val expected=bytes(Style.NEON.asset("close"))
        val client=ImageGeneratorClient(object: Stub() {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject = error("Unexpected JSON route")
            override suspend fun edit(settings: AiSettings,prompt: String,guide: ByteArray,cast: ByteArray): JSONObject {
                assertArrayEquals(shot.guide.readBytes(),guide)
                assertArrayEquals(bytes(shot.style.asset("cast")),cast)
                return JSONObject().put("data",JSONArray().put(JSONObject().put("b64_json",Base64.encodeToString(expected,Base64.NO_WRAP))))
            }
        })
        val complete=client.generate(ctx,AiSettings(key="test-transport-only",edits=true),shot,1)
        assertArrayEquals(expected,File(complete.image!!).readBytes())
    }

    @Test fun imageDeadlineProducesAnOfflineFrame() = runBlocking {
        val result=ImageGeneratorClient(object: Stub() {
            override suspend fun post(settings: AiSettings,route: String,body: JSONObject): JSONObject {
                delay(30_000)
                error("Deadline missed")
            }
        }).generate(ctx,settings,frame(Style.RAIN),0)
        assertEquals("离线示例 · 25 秒超时",result.source)
        assertEquals("asset:"+Style.RAIN.asset("wide"),result.image)
    }
}
