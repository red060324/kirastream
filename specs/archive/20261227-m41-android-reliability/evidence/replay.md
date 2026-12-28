# 隔离复现记录

日期为北京时间 2026-12-27。样本为本机生成的固定输入，未读写用户资料、第三方站点或真实房间。对照基于 88036bc（M4.0 已签名候选）及本次 Base。下方脚本只给旧版测试源集增加两个外部目录，不可入生产包。可在独立目录还原，无需接入生产服务。

## 运行方式

取本次 Base 对应的干净源码。JDK 17，macOS arm64，Android SDK 35，已有 Gradle 依赖，使用独立 API 35 ARM64 模拟器。将下面两段 Kotlin 分别存放到仓库外临时目录下的 unit/M41BaselineProbe.kt 和 device/M41PlaybackProbe.kt，目录绝对路径设为环境变量 PROBE。把下段 Groovy 存到同目录 inject.gradle。instrumentation 用的是仓库已有的测试资源，勿在有个人资料的设备安装调试包。

```groovy
gradle.beforeProject { p ->
    if (p.path == ':app') {
        p.pluginManager.withPlugin('com.android.application') {
            p.android.sourceSets.getByName('test').java.srcDir(System.getenv('PROBE')+'/unit')
            p.android.sourceSets.getByName('androidTest').java.srcDir(System.getenv('PROBE')+'/device')
        }
    }
}
```

```sh
cd apps/android
gradle :app:testDebugUnitTest --tests '*M41BaselineProbe' :app:assembleDebugAndroidTest :app:assembleDebug --init-script "$PROBE/inject.gradle" --offline --max-workers=4
grep -A10 '<system-out' app/build/test-results/testDebugUnitTest/*M41BaselineProbe*xml
adb -s "$EMULATOR" install -r app/build/outputs/apk/debug/app-debug.apk
adb -s "$EMULATOR" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$EMULATOR" shell am instrument -w -r -e class io.github.red060324.kirastream.ui.player.M41PlaybackProbe io.github.red060324.kirastream.test/androidx.test.runner.AndroidJUnitRunner
adb -s "$EMULATOR" logcat -d -s KS41:I
cd ../../services/api
go test -race -ldflags="-linkmode=external" -count=1 -run '^TestSyncHandler_OptimisticLockCASAndFingerprints$' -v ./internal/transport
```

## 观察与反事实

```text
single=KEYWORD/one/[7]/0
first=KEYWORD/b/[8]/0
late=KEYWORD/b/[7]/0
mode=AI_SEMANTIC/d/[]/1
cross=AI_SEMANTIC/d/[7]/0
CAS inputs=[5, 5] outputs=[null, null] finalVersion=5
coldShelf=4 state=[QUEUED/123, RESOLVING/123, DOWNLOADING/123]
afterReconcile=[QUEUED/123, PAUSED/4, PAUSED/5]
animeAfterPauseResume=PAUSED
playbackEvents=[play/3/true, pause/3/false, play/3/true, pause/2/true]
```

- 搜索由真实 ViewModel 调用不配合取消的仓库替身，直接恢复 continuation。输出依次为模式、输入、普通结果 ID、AI 条数。单请求正常，B 先完成后列表被 A 覆盖。切换到 AI 后旧关键词完成会清空 AI。另有现成的同词请求与实际绘制测试。未使用生产网络。
- 冲突使用真实 Ktor 序列化和仓库，重现播放器只在非空时更新版本的分支，用相邻两次调用代替实际 10 秒等待。服务端旧测试另跑通过，检查首次 200 和落后版本 409。客户端样本为 MockEngine，未对部署实例写入。若第一轮实际返回更高版本或第二次已使用 6，版本卡死解释就不成立。
- Robolectric API 34 使用应用注入的 Room 和真实临时文件，将 3、4、5 字节的下载片段配上过时的 123 字节记录。加载观察流不会自动整理。主动调用现有整理可以修正后两行，但第一行仍排队。番剧空 URI 记录没有在内存排队，暂停再继续仍无进展。模拟的是上次运行遗留下来的行，未在系统杀进程时抓现场，不能推断实际发生率。
- 第一次模拟器实验从 READY 直接 seekTo(2300) 然后停止，得到 play/3/true 与 pause/2/true。第二次加入主动暂停再继续，保留旧页面 onIsPlayingChanged 函数体、真实 ExoPlayer 和同步控制器，唯一替换的发送端记录动作、playbackState、playWhenReady。主动暂停为 3/false，跳转期间是 2/true。初始未进入远端抑制窗。局部结果证明旧路径会向发送端请求暂停，未断言其他设备确已收到。检查目标为 seek 引发的 BUFFERING，停止时的 IDLE 不算。
- 对照命令中旧版断言刻意描述缺陷。候选验收改用修复后的正反断言，不把这组旧版断言通过当作修复完成。

## unit/M41BaselineProbe.kt

```kotlin
package io.github.red060324.kirastream

import androidx.test.core.app.ApplicationProvider
import io.github.red060324.kirastream.core.domain.model.DownloadState
import io.github.red060324.kirastream.core.domain.model.OfflineDownloadItem
import io.github.red060324.kirastream.data.remote.KtorApiJson
import io.github.red060324.kirastream.data.remote.SyncApi
import io.github.red060324.kirastream.data.repository.SyncRepositoryImpl
import io.github.red060324.kirastream.domain.model.AnimeDomainId
import io.github.red060324.kirastream.domain.model.AnimeOfflinePayload
import io.github.red060324.kirastream.music.domain.AudioQuality
import io.github.red060324.kirastream.music.domain.AudioTrack
import io.github.red060324.kirastream.music.domain.AudioTrackKey
import io.github.red060324.kirastream.music.domain.MusicDomainId
import io.github.red060324.kirastream.music.domain.SourceProviderId
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.github.red060324.kirastream.domain.model.*
import io.github.red060324.kirastream.domain.repository.*
import io.github.red060324.kirastream.ui.search.SearchViewModel
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import io.ktor.http.*
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=KiraStreamApp::class)
class M41BaselineProbe {
    @Test fun reverseAndCrossMode() {
        val row = AnimeSummary(7, "S", "S", "", 1, "", 8.0, 1)
        val waits = mutableListOf<Continuation<CatalogResult<List<AnimeSummary>>>>()
        val catalog = object : CatalogRepository {
            override suspend fun getCalendar(forceRefresh: Boolean) = error("unused")
            override suspend fun getAnimeDetail(bgmId: Long, forceRefresh: Boolean) = error("unused")
            override suspend fun searchAnimes(query: String, limit: Int, tag: String): CatalogResult<List<AnimeSummary>> =
                suspendCoroutine { waits.add(it) }
        }
        val ai = object : AiRepository {
            override suspend fun recommend(query: String, topK: Int) =
                CatalogResult.Success(listOf(AiRecommendHit(row, emptyList(), "ok", 1.0, emptyList())))
        }
        val model = SearchViewModel(catalog, ai)
        fun result() = model.uiState.value.run { "$mode/$query/" + items.map{it.bgmId} + "/" + aiHits.size }
        model.runKeywordQuery("one")
        waits[0].resume(CatalogResult.Success(listOf(row)))
        println("single=" + result())
        model.runKeywordQuery("a")
        model.runKeywordQuery("b")
        waits[2].resume(CatalogResult.Success(listOf(row.copy(bgmId=8))))
        println("first=" + result())
        waits[1].resume(CatalogResult.Success(listOf(row)))
        println("late=" + result())
        assertEquals("KEYWORD/b/[7]/0", result())
        model.runKeywordQuery("c")
        model.runAiPrompt("d")
        println("mode=" + result())
        waits[3].resume(CatalogResult.Success(listOf(row)))
        println("cross=" + result())
        assertEquals("AI_SEMANTIC/d/[7]/0", result())
    }

    @Test fun conflictTwoTurns() = runBlocking {
        val requests = mutableListOf<Long>()
        val client = HttpClient(MockEngine { request ->
            val raw = (request.body as io.ktor.http.content.OutgoingContent.ByteArrayContent).bytes().decodeToString()
            requests.add(KtorApiJson.decodeFromString<io.github.red060324.kirastream.data.remote.UpsertProgressRequestDto>(raw).expectedVersion)
            respond("""{"code":"VERSION_CONFLICT","message":"conflict","latest":{"episodeId":21,"profileId":"default","positionMs":90000,"durationMs":120000,"version":6}}""",
                    HttpStatusCode.Conflict, headersOf(HttpHeaders.ContentType,"application/json"))
        })
        val repo = SyncRepositoryImpl(SyncApi.create("https://invalid.example",client))
        var version = 5L
        val outputs = mutableListOf<Long?>()
        for (position in listOf(30_000L,40_000L)) {
            val updated = repo.saveProgress(21, position,120_000, version)
            outputs.add(updated?.version)
            if(updated != null) version=updated.version
        }
        client.close()
        println("CAS inputs=$requests outputs=$outputs finalVersion=$version")
        assertEquals(listOf(5L,5L),requests)
        assertEquals(listOf(null,null),outputs)
    }
    @Test fun restoredRoomRows() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<KiraStreamApp>()
        val store=app.offlineDownloadStore
        val manager=app.musicOfflineManager
        val states=listOf(DownloadState.QUEUED,DownloadState.RESOLVING,DownloadState.DOWNLOADING)
        val items=states.mapIndexed { idx,state ->
            val t = AudioTrack(AudioTrackKey(SourceProviderId.LX_SCRIPT,"wy","fixture$idx"),"F$idx","local")
            val row=manager.buildDownloadItem(t,AudioQuality.Q128K).copy(state=state,downloadedBytes=123L)
            val path=manager.decodePayload(row.localRef)!!.localFilePath
            val part=File(app.storagePaths.offlineDir(MusicDomainId),"$path.part")
            part.parentFile!!.mkdirs();part.writeBytes(ByteArray(idx+3))
            store.upsert(row); row
        }
        val payload=AnimeOfflinePayload(9,"1",1,"E1",ruleName="gone",requestUri="",customCacheKey="anime:9:1",isHls=false)
        val anime=OfflineDownloadItem("anime:9:1",AnimeDomainId,"9","F","1","E1",state=DownloadState.RESOLVING,
                      localRef=KtorApiJson.encodeToString(payload))
        store.upsert(anime)
        suspend fun snapshot()=items.map{ val x=store.findById(it.id)!!; x.state.name+"/"+x.downloadedBytes }
        println("coldShelf="+store.observeAll(null).first().size+" state="+snapshot())
        manager.ensureReconciled()
        println("afterReconcile="+snapshot())
        assertEquals(DownloadState.QUEUED,store.findById(items[0].id)!!.state)
        app.animeOfflineManager.pause(anime.id)
        app.animeOfflineManager.resume(anime.id)
        println("animeAfterPauseResume="+store.findById(anime.id)!!.state)
        assertEquals(DownloadState.PAUSED,store.findById(anime.id)!!.state)
    }
}
```

## device/M41PlaybackProbe.kt

```kotlin
package io.github.red060324.kirastream.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Test
import org.junit.Assert.*

class M41PlaybackProbe {
    @Test fun playbackSignals() {
        val i = InstrumentationRegistry.getInstrumentation()
        val path=File(i.targetContext.cacheDir,"ks41.m4a")
        i.context.assets.open("sample_bili_offline.m4a").use { it.copyTo(path.outputStream()) }
        val connectedRoomCode:String?="test"
        val watchPartySyncController=WatchPartySyncController()
        val log=CopyOnWriteArrayList<String>()
        val played=CountDownLatch(1)
        lateinit var exoPlayer:ExoPlayer
        val watchPartyClient=object {
            fun sendSync(action:String, positionMs:Long) {
                log.add(action+"/"+exoPlayer.playbackState+"/"+exoPlayer.playWhenReady)
                if(action=="play")played.countDown()
            }
        }
        try {
          i.runOnMainSync {
            exoPlayer=ExoPlayer.Builder(i.targetContext).build()
            exoPlayer.addListener(object:Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (connectedRoomCode == null) return
                val now = System.currentTimeMillis()
                if (!watchPartySyncController.shouldBroadcastLocalEvent(now)) return
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                watchPartySyncController.onLocalUserEvent(now, isPlaying, pos)
                watchPartyClient.sendSync(
                    action = if (isPlaying) "play" else "pause",
                    positionMs = pos,
                )
            }

            })
            exoPlayer.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(path)))
            exoPlayer.prepare()
            exoPlayer.play()
          }
          assertTrue(played.await(5,TimeUnit.SECONDS))
          i.runOnMainSync {
              exoPlayer.togglePlayback()
              exoPlayer.togglePlayback()
              exoPlayer.seekTo(2300)
          }
          i.waitForIdleSync()
          i.runOnMainSync { exoPlayer.stop() }
          android.util.Log.i("KS41", "playbackEvents=$log")
          assertTrue("no explicit pause $log", log.any{it == "pause/3/false"})
          assertTrue("no false pause $log", log.any{it == "pause/2/true"})
        } finally {
          i.runOnMainSync { exoPlayer.release() }
          path.delete()
        }
    }
}
```

## 本次基线复核

在本次 Base c4098a8 执行上述命令。与 88036bc 相比，apps/android 和 services/api 目录均无差异。Robolectric 三项通过，日志与上表一致，真实模拟器也再次记录主动暂停和缓冲两种不同事件。Go 处理器用例启用 race 与外部链接，结果通过。未向线上写数据。
