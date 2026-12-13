package com.lensstage.app.platform

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.lensstage.app.ai.AiSettings
import com.lensstage.app.ai.MediaProvider
import com.lensstage.app.ai.VertexProxySettings
import com.lensstage.app.state.LensStageStore
import java.io.File
import kotlin.concurrent.thread
import org.json.JSONObject

/** One session per process. No public receiver or listening network port. */
class HeadsetTestApplication : SpatialApplication() {
    override fun onCreate() {
        super.onCreate()
        thread(name = "LensStage USB setup", isDaemon = true) {
            try {
                val pipe = File(filesDir, "headset-session")
                try {
                    Os.mkfifo(pipe.path, 384) // 0600
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EEXIST) throw e
                }
                check(OsConstants.S_ISFIFO(Os.lstat(pipe.path).st_mode))
                Log.i("LensStageSession", "Waiting for USB setup")
                val data = pipe.bufferedReader().use { JSONObject(it.readLine()) }
                val settings = AiSettings(
                    llmKey = data.getString("llm"),
                    mediaProvider = MediaProvider.VERTEX_PROXY,
                    vertexProxy = VertexProxySettings(data.getString("base"), data.getString("token"))
                )
                check(settings.llmKey.isNotBlank() && settings.mediaReady && !settings.canUseTrialLlm)
                LensStageStore.connectHeadsetSession(settings)
                Log.i("LensStageSession", "Ready: direct LLM, private media, trial off")
            } catch (_: Exception) {
                Log.w("LensStageSession", "USB setup failed")
            }
        }
    }
}
