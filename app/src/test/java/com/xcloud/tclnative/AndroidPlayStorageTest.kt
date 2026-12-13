package com.xcloud.tclnative

import com.xcloud.tclnative.catalog.GameLibrary
import com.xcloud.tclnative.settings.*
import com.xcloud.tclnative.signaling.ConsoleActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AndroidPlayStorageTest {
    @Test fun exportRoundTripPreservesUnselectedFieldsAndSeparatesFavorites() {
        val app = RuntimeEnvironment.getApplication()
        val account = "demo-owner"
        val library = GameLibrary(app, account)
        library.importFavorites(setOf("A"), true)
        val general = PlaybackSettingsStore(app)
        general.save(PlaybackSettings(microphone = true))
        val image = GameImageSettings(app,account,"A",general)
        image.useGame(true)
        image.update(image.read(),image.read().copy(sharpness = 77))
        val options = SessionOptionsStore(app, account)
        options.save("A", SessionOptions(maxBitrateKbps = 12000))
        val controls = ControllerProfileStore(app)
        val prefix = controls.gamePrefix(account, "A")
        controls.save("pad",ControllerProfile(leftSensitivity = 50))
        controls.save(prefix + "pad",ControllerProfile(leftSensitivity = 85,mapping = mapOf(4 to 8)))
        val backup = PortablePreferences(app,account,library,listOf("A"))
        val groups = BackupGroup.entries.toSet()
        val file = JSONObject(backup.export(groups).toString())
        assertFalse(file.toString().contains(account))
        assertFalse(file.getJSONObject("stream").has("microphone"))
        assertEquals(groups, backup.inspect(file).keys)
        val other = PortablePreferences(app,"second",GameLibrary(app,"second"),emptyList())
        assertFalse(BackupGroup.FAVORITES in other.inspect(file))
        library.importFavorites(setOf("B"),true)
        image.useGame(false)
        controls.reset(prefix + "pad")
        options.reset("A")
        assertEquals(50,controls.readFor("pad",prefix).leftSensitivity)
        backup.restore(file,groups - BackupGroup.STREAM,false)
        controls.invalidate()
        assertEquals(setOf("A","B"),library.favorites)
        assertEquals(85,controls.readFor("pad",prefix).leftSensitivity)
        assertEquals(77,image.read().sharpness)
        assertFalse(options.hasOverride("A"))
        backup.restore(file,groups,true)
        assertEquals(12000,options.read("A").maxBitrateKbps)
        assertEquals(setOf("A"),library.favorites)
        assertTrue(general.read().microphone)
    }

    @Test fun malformedImportsCannotOverwritePreferences() {
        val app = RuntimeEnvironment.getApplication()
        val library = GameLibrary(app, "demo")
        val backup = PortablePreferences(app,"demo",library,emptyList())
        val groups = BackupGroup.entries.toSet()
        val file = backup.export(groups)
        library.importFavorites(setOf("A"),true)
        file.getJSONObject("stream").put("microphone", true)
        assertThrows(IllegalArgumentException::class.java) { backup.restore(file,groups,true) }
        assertEquals(setOf("A"),library.favorites)
        assertThrows(IllegalArgumentException::class.java) { backup.inspect(backup.export(groups).put("version", 2)) }
    }

    @Test fun remotePreferencesAreScopedAndPowerCommandsRemainSeparate() {
        val store = RemotePlayProfileStore(RuntimeEnvironment.getApplication(), "demo")
        val remote = RemotePlayProfile(resolution = RemoteResolution.QHD, preferLan = true, screenOnly = true)
        store.save("console",remote)
        assertEquals(remote,store.read("console"))
        assertEquals(RemotePlayProfile(),store.read("other"))
        val rows = JSONArray()
        for (id in listOf("ABCD12345678", "ABCD12345678", "INVALID", "ZZZZ12345678")) {
            rows.put(JSONObject().put("oneStoreProductId", id).put("isGame", !id.startsWith("Z")))
        }
        val game = ConsoleActions.games(rows).single()
        val play = ConsoleActions.command("console",ConsoleActions.Action.OPEN,game)
        assertEquals(game.productId,play.getJSONArray("parameters").getJSONObject(0).getString("oneStoreProductId"))
        assertEquals("TurnOff", ConsoleActions.command("console",ConsoleActions.Action.OFF,null).getString("command"))
        assertThrows(IllegalArgumentException::class.java) { ConsoleActions.command("console",ConsoleActions.Action.ON,game) }
    }
}
