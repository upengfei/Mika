package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.ModelRole
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class ModelConfigTransferTest {
    @get:Rule val tmp = TemporaryFolder()

    private val localKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val caps = Capabilities(toolCalls = true, vision = false, contextTokens = 64_000, reasoning = false)
    private val kind = ProviderConfig.Kind.OpenAiCompat
    private val base = "https://example.test/v1"
    private val password = "migration-password".toCharArray()

    private fun store(dir: File = tmp.newFolder()) = ProviderStore(dir, AesGcmKeyCipher { localKey })

    private fun configuredStore(): ProviderStore = store().apply {
        val service = connect("Example", kind, base, "test-manual-api-key", listOf(
            ListedModel("main", endpoint = ModelEndpoint(ModelProtocol.Responses, "https://example.test/responses/v1")),
            ListedModel("vision"), ListedModel("light"), ListedModel("backup"),
        ))
        use(ModelRole.Main, service.id, "main", caps)
        use(ModelRole.Vision, service.id, "vision", caps)
        use(ModelRole.Light, service.id, "light", caps)
        setMainFallback(0, ensureConfigId(service.id, "backup", caps))
        connectOpenRouter("test-openrouter-account-key", emptyList())
    }

    @Test fun plainExportExcludesSecretsAndRestoresUsesWithoutKey() = runTest {
        val source = configuredStore()
        val file = ModelConfigFile.write(source.exportModelConfig(includeKeys = false), password = null)
        assertFalse(file.decodeToString().contains("test-manual-api-key"))
        val document = ModelConfigFile.read(file.inputStream()) as ModelConfigFile.Document.Plain
        assertTrue(document.contents.keys.isEmpty())

        val dir = tmp.newFolder()
        val target = store(dir)
        val plan = target.prepareModelImport(document.contents)
        assertTrue(target.providers.value.isEmpty())
        val outcome = target.testAndImportModelConfig(plan)
        assertTrue(outcome.saved)
        assertEquals(List(4) { ModelImportCheck.NoKey }, outcome.checks.values.toList())
        val loaded = store(dir)
        assertEquals("main", loaded.configFor(ModelRole.Main)?.model)
        assertEquals("vision", loaded.configFor(ModelRole.Vision)?.model)
        assertEquals("light", loaded.configFor(ModelRole.Light)?.model)
        assertEquals("backup", loaded.configById(loaded.roles.value.mainFallbacks.single())?.model)
        assertNull(loaded.apiKey(loaded.roles.value.main!!))
        assertTrue(loaded.untestedMainProvider()?.savedUntested == true)
        assertEquals(ModelProtocol.Responses, loaded.untestedMainProvider()?.models?.first()?.endpoint?.protocol)
    }

    @Test fun encryptedExportKeepsManualKeysAndExcludesAccountKeys() {
        val file = ModelConfigFile.write(configuredStore().exportModelConfig(includeKeys = true), password)
        assertFalse(file.decodeToString().contains("test-manual-api-key"))
        val document = ModelConfigFile.read(file.inputStream()) as ModelConfigFile.Document.Locked
        val error = assertThrows(ModelConfigFile.InvalidFile::class.java) {
            ModelConfigFile.unlock(document, "wrong-password".toCharArray())
        }
        assertEquals(ModelConfigFile.Error.Password, error.reason)
        val contents = ModelConfigFile.unlock(document, password)
        assertEquals(listOf("test-manual-api-key"), contents.keys.values.toList())

        val dir = tmp.newFolder()
        val target = store(dir)
        val plan = target.prepareModelImport(contents)
        assertTrue(target.saveModelImport(plan, emptySet()))
        val loaded = store(dir)
        assertEquals("test-manual-api-key", loaded.apiKey(loaded.roles.value.main!!))
        assertNull(loaded.providerKey(loaded.openRouterAccount()!!.id))
        loaded.setDailyTokenBudget(loaded.mainProviderId()!!, 123L)
        assertEquals("test-manual-api-key", store(dir).let { it.providerKey(it.mainProviderId()!!) })
    }

    @Test fun keepsLocalKeyAndRejectsStalePreview() {
        val source = configuredStore()
        val target = store()
        val local = target.connect("Example", kind, base, "local-api-key", listOf(ListedModel("local-model")))
        val plan = target.prepareModelImport(source.exportModelConfig(includeKeys = true))
        assertTrue(plan.importedKeys.isEmpty())
        assertEquals("local-api-key", target.modelImportKey(plan, local.id))
        target.updateProviderKey(local.id, "updated-local-key")
        assertFalse(target.saveModelImport(plan, emptySet()))
        val fresh = target.prepareModelImport(source.exportModelConfig(includeKeys = true))
        assertTrue(target.saveModelImport(fresh, emptySet()))
        assertEquals("updated-local-key", target.providerKey(local.id))
        assertEquals(1, target.providers.value.count { it.name == "Example" })
        assertTrue(target.provider(local.id)!!.models!!.any { it.id == "local-model" })
    }

    @Test fun rejectsCredentialsInPlainFileAndDifferentOriginModelEndpoint() {
        val contents = configuredStore().exportModelConfig(includeKeys = false)
        val plain = ModelConfigFile.write(contents, null).decodeToString().replaceFirst("{", """{"keys":{"id":"key"},""")
        assertThrows(ModelConfigFile.InvalidFile::class.java) { ModelConfigFile.read(plain.byteInputStream()) }
        val settings = contents.settings
        val redirected = settings.models.map { model ->
            model.copy(api = model.api?.copy(url = "https://somewhere-else.test/v1"))
        }
        assertThrows(ModelConfigFile.InvalidFile::class.java) {
            ModelConfigFile.write(ModelConfigFile.Contents(settings.copy(models = redirected)), null)
        }
    }

    @Test fun testsBeforeSavingAndDoesNotFollowRedirects() = runBlocking {
        MockWebServer().use { server ->
            MockWebServer().use { redirected ->
                val source = store().apply {
                    val service = connect("Example", kind, server.url("/v1").toString(), "test-key", listOf(ListedModel("main")))
                    use(ModelRole.Main, service.id, "main", caps)
                }
                val target = store()
                val plan = target.prepareModelImport(source.exportModelConfig(includeKeys = true))
                assertEquals(0, server.requestCount)
                server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", redirected.url("/capture")))
                val failed = target.testAndImportModelConfig(plan)
                assertFalse(failed.saved)
                assertEquals(ModelImportCheck.Failed, failed.checks.values.single())
                assertTrue(target.providers.value.isEmpty())
                assertEquals(0, redirected.requestCount)

                server.enqueue(MockResponse().setBody("""
                    {"id":"probe","choices":[{"index":0,"message":{"role":"assistant","tool_calls":[
                    {"id":"call-1","type":"function","function":{"name":"get_time","arguments":"{}"}}]},
                    "finish_reason":"tool_calls"}]}
                """.trimIndent()))
                val passed = target.testAndImportModelConfig(plan)
                assertTrue(passed.saved)
                assertEquals(ModelImportCheck.Connected, passed.checks.values.single())
                assertEquals("test-key", target.apiKey(target.roles.value.main!!))
            }
        }
    }
}
