package com.ljyh.mei.source.core

import android.content.Intent
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.repeatOnLifecycle
import com.google.gson.JsonParser
import com.ljyh.mei.source.api.*
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

@OptIn(ExperimentalCoroutinesApi::class)
class ExternalMusicLinksTest {
    private val song = "https://y.music.163.com/m/song?id=3334010915&uct2=4AmaL11JAei47Mui3%2F0W9w%3D%3D&fx-wechatnew=t1&fx-wxqd=c&fx-wordtest=t1&fx-listentest=t3&H5_DownloadVIPGift=&playerUIModeId=328002&PlayerStyles_SynchronousSharing=t3&dlt=0846&app_version=9.4.60"

    @Test fun manifestKeepsLauncherSeparateAndRuntimeAcceptsEachDeclaredWebOrigin() {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        fun Element.children(name: String) = childNodes.let { nodes ->
            (0 until nodes.length).mapNotNull { nodes.item(it) as? Element }.filter { it.tagName == name }
        }
        fun Element.names(tag: String) = children(tag).map { it.getAttribute("android:name") }
        fun Element.values(key: String) = children("data").map { it.getAttribute("android:$key") }.filter(String::isNotEmpty).toSet()
        val app = xml.documentElement.children("application").single()
        assertFalse(app.hasAttribute("android:launchMode"))
        val main = app.children("activity").single { it.getAttribute("android:name") == ".MainActivity" }
        assertEquals("singleTask", main.getAttribute("android:launchMode"))
        val filters = main.children("intent-filter")
        val launcher = filters.single { Intent.ACTION_MAIN in it.names("action") }
        assertTrue(Intent.CATEGORY_LAUNCHER in launcher.names("category"))
        assertTrue(launcher.children("data").isEmpty())
        val web = filters.filter { Intent.CATEGORY_BROWSABLE in it.names("category") }
        assertEquals(2, web.size)
        assertEquals(setOf("music.163.com", "y.music.163.com"), web.single { it.values("pathPrefix").isEmpty() }.values("host"))
        assertEquals(setOf("st.music.163.com"), web.single { it.values("pathPrefix") == setOf("/listen-together") }.values("host"))
        for (filter in web) {
            assertEquals(listOf(Intent.ACTION_VIEW), filter.names("action"))
            assertTrue(Intent.CATEGORY_DEFAULT in filter.names("category"))
            assertEquals(setOf("https", "http"), filter.values("scheme"))
            for (host in filter.values("host")) for (scheme in filter.values("scheme")) {
                val links = ExternalMusicLinks()
                val path = filter.values("pathPrefix").singleOrNull() ?: "/m/song"
                val url = "$scheme://$host$path?id=1"
                links.receive(Intent.ACTION_VIEW, url)
                assertEquals(url, links.pendingViewUrl)
            }
        }
    }

    @Test fun normalizedOriginPreservesEncodedPathQueryAndFragment() {
        val links = ExternalMusicLinks()
        val suffix = "/m/s%2F?empty=&q=a%2Bb+'#/%E6%AD%8C"
        links.receive(Intent.ACTION_VIEW, "HTtPS://Y.MUSIC.163.COM:443$suffix")
        assertEquals("https://y.music.163.com$suffix", links.pendingViewUrl)
        links.receive(Intent.ACTION_VIEW, "HtTp://ST.MUSIC.163.COM:80/listen-together/invite?x=1#")
        assertEquals("http://st.music.163.com/listen-together/invite?x=1#", links.pendingViewUrl)
    }

    @Test fun bundledProviderOwnsEachDeclaredOriginAndResolvesSharedSong() {
        ZipFile(File("src/main/assets/music-sources/netease.meisource")).use { archive ->
            val manifest = archive.getInputStream(archive.getEntry("manifest.json")).bufferedReader().use {
                JsonParser.parseReader(it).asJsonObject
            }
            val hosts = manifest.getAsJsonArray("linkHosts").map { it.asString }.toSet()
            val network = manifest.getAsJsonObject("permissions").getAsJsonArray("network").map { it.asString }
            assertTrue(hosts.containsAll(listOf("music.163.com", "st.music.163.com", "y.music.163.com")))
            assertTrue(network.containsAll(hosts))

            // Execute the packaged public operation, not a copy of its parser. JVM tests have no Android JS engine.
            val runner = """
                const vm = require('node:vm'), context = vm.createContext({url: process.argv[1]});
                vm.runInContext(require('node:fs').readFileSync(0, 'utf8'), context, {timeout: 3000});
                const result = vm.runInContext("sourcePlugin['links.resolve']({url}, {})", context, {timeout: 3000});
                console.log(JSON.stringify(result));
            """.trimIndent()
            val node = ProcessBuilder("node", "-e", runner, song).redirectErrorStream(true).start()
            try {
                node.outputStream.use { out -> archive.getInputStream(archive.getEntry(manifest["entry"].asString)).use { it.copyTo(out) } }
                val output = node.inputStream.bufferedReader().use { it.readText() }
                assertEquals(output, 0, node.waitFor())
                val ref = JsonParser.parseString(output).asJsonObject.getAsJsonObject("result").getAsJsonObject("contentRef")
                assertEquals("netease", ref["providerId"].asString)
                assertEquals("track", ref["type"].asString)
                assertEquals("3334010915", ref["contentId"].asString)
            } finally { node.destroy() }
        }
    }

    @Test fun explicitIntentsCannotPassOtherActionsOriginsOrClipboardText() {
        val links = ExternalMusicLinks()
        links.receive(Intent.ACTION_SEND, song)
        for (url in listOf(null, "", "file://music.163.com/song?id=1", "https://music.163.com.example.org/",
            "https://music.163.com@example.org/", "https://example.org@music.163.com/", "https://music.163.com:444/",
            "http://music.163.com:443/", "https://music.163.com:80/", "https://@music.163.com/", "https://music.163.com:/",
            "https://st.music.163.com/m/song?id=1", "two links: $song $song", "$song%", song + "a".repeat(8192))) {
            links.receive(Intent.ACTION_VIEW, url)
            assertNull(links.pendingViewUrl)
            assertFalse(links.receivedView.value)
        }
    }

    private class Owner(override val id: String, host: String) : MusicProvider, SourceLinkCapability {
        override val displayName = id
        override val capabilities = setOf(SourceCapability.LINKS)
        override val linkHosts = setOf(host)
        val calls = mutableListOf<String>()
        override suspend fun resolveLink(url: String): SourceLinkTarget? { calls += url; return null }
    }

    @Test fun singleUrlIsNotScannedForMoreCandidates() = runTest {
        val music = Owner("music", "music.163.com")
        val other = Owner("other", "example.org")
        val preferences = SourcePreferences(object : DataStore<Preferences> {
            override val data = flowOf(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) = error("unexpected write")
        })
        val router = SourceLinkRouter(ProviderRegistry(listOf(music, other)), preferences)
        val url = "https://music.163.com/song?name=it's&id=42&text='https://example.org/song"
        assertNull(router.resolveUrl(url))
        assertEquals(listOf(url), music.calls)
        assertTrue(other.calls.isEmpty())
        router.resolve("clipboard text $url")
        assertEquals(listOf("https://example.org/song"), other.calls)
    }

    @Test fun sameUrlWarmClickSupersedesColdClickWaitingForPlayer() = runTest {
        val links = ExternalMusicLinks()
        val playerReady = CompletableDeferred<Unit>()
        val active = mutableListOf<() -> Boolean>()
        val played = mutableListOf<String>()
        links.receive(Intent.ACTION_VIEW, song)
        backgroundScope.launch {
            links.collectPending { request, current ->
                active += current
                playerReady.await()
                if (current()) played += (request as ExternalMusicLinks.Request.View).url
            }
        }
        runCurrent()
        assertTrue(active.single()())
        assertTrue(played.isEmpty())
        links.receive(Intent.ACTION_VIEW, song)
        assertFalse(active.single()())
        runCurrent()
        assertEquals(2, active.size)
        playerReady.complete(Unit)
        runCurrent()
        assertEquals(listOf(song), played)
        assertNull(links.pendingViewUrl)
    }

    @Test fun externalClickSupersedesConfirmedClipboardAndDismissesEvenAfterCompletion() = runTest {
        val links = ExternalMusicLinks()
        val target = SourceLinkTarget.Content(TrackRef("music", "123"))
        val clip = OwnedSourceLink(Owner("music", "music.163.com"), target, null)
        val gate = CompletableDeferred<Unit>()
        val opened = mutableListOf<ExternalMusicLinks.Request>()
        links.confirmClipboard(clip)
        backgroundScope.launch {
            links.collectPending { request, current ->
                if (request is ExternalMusicLinks.Request.Clipboard) gate.await()
                if (current()) opened += request
            }
        }
        runCurrent()
        links.receive(Intent.ACTION_VIEW, song)
        runCurrent()
        assertNull(links.pendingViewUrl)
        gate.complete(Unit)
        links.confirmClipboard(clip) // A stale dialog callback cannot take ownership back.
        runCurrent()
        assertTrue(links.receivedView.value)
        assertEquals(song, (opened.single() as ExternalMusicLinks.Request.View).url)
    }

    @Test fun stoppedRequestCannotCompleteAfterSaveAndConsumedRequestDoesNotReplay() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val owner = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this) }
            val original = ExternalMusicLinks()
            val gate = CompletableDeferred<Unit>()
            val opened = mutableListOf<String>()
            original.receive(Intent.ACTION_VIEW, song)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            val collector = launch {
                owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    original.collectPending { request, _ -> gate.await(); opened += (request as ExternalMusicLinks.Request.View).url }
                }
            }
            runCurrent()
            val saved = original.pendingViewUrl
            owner.lifecycle.currentState = Lifecycle.State.CREATED
            gate.complete(Unit)
            runCurrent()
            assertTrue(opened.isEmpty())
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            collector.join()
            val restored = ExternalMusicLinks()
            restored.receive(Intent.ACTION_VIEW, saved)
            backgroundScope.launch { restored.collectPending { request, _ -> opened += (request as ExternalMusicLinks.Request.View).url } }
            runCurrent()
            assertEquals(listOf(song), opened)
            val next = ExternalMusicLinks()
            next.receive(Intent.ACTION_VIEW, restored.pendingViewUrl)
            assertNull(next.pendingViewUrl)
        } finally { Dispatchers.resetMain() }
    }
}
