package com.wangzan101.mika.settings

import com.wangzan101.mika.core.chatgpt.ChatGptAuth
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelEndpoint
import com.wangzan101.mika.core.model.ModelProtocol
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.PromptCaching
import com.wangzan101.mika.core.oauth.OpenRouterAuth
import com.wangzan101.mika.core.oauth.XaiAuth
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal object ModelConfigFile {
    private const val FORMAT = "shike-model-config"
    private const val VERSION = 1
    private const val MAX_BYTES = 512 * 1024
    private const val SALT_BYTES = 16
    private const val ITERATIONS = 600_000
    const val MIN_PASSWORD = 8
    const val MAX_PASSWORD = 128

    private val json = Json { prettyPrint = true }

    @Serializable
    class Contents(val settings: Settings, val keys: Map<String, String> = emptyMap())

    @Serializable
    data class Settings(val providers: List<Service>, val models: List<Model>, val uses: Uses)

    @Serializable
    data class Service(
        val id: String,
        val name: String,
        val kind: ProviderConfig.Kind,
        val baseUrl: String,
        val account: String? = null,
    ) {
        fun matches(provider: Provider): Boolean =
            ProviderConnection.keyOf(kind, baseUrl, name) == provider.key && account == provider.signIn

        fun asProvider(localId: String): Provider =
            Provider(localId, name, kind, baseUrl, models = emptyList(), signIn = account, savedUntested = true,
                sessionHeader = ProviderPresets.forBaseUrl(baseUrl)?.sessionHeader)
    }

    @Serializable
    data class Model(
        val id: String,
        val service: String,
        val name: String,
        val tools: Boolean,
        val vision: Boolean,
        val contextTokens: Int,
        val reasoning: Boolean,
        val caching: PromptCaching,
        val api: Endpoint? = null,
        val reasoningEfforts: List<String>? = null,
        val thinkingTypes: List<String>? = null,
    ) {
        fun capabilities() = Capabilities(tools, vision, contextTokens, reasoning, promptCaching = caching)

        fun asListed() = ListedModel(name, toolCalls = tools, vision = vision, contextTokens = contextTokens,
            reasoning = reasoning, endpoint = api?.asEndpoint(), reasoningEfforts = reasoningEfforts,
            thinkingTypes = thinkingTypes)
    }

    @Serializable
    data class Endpoint(val protocol: ModelProtocol, val url: String, val reasoningField: String? = null) {
        fun asEndpoint() = ModelEndpoint(protocol, url, reasoningField)
    }

    @Serializable
    data class Uses(
        val main: String? = null,
        val vision: String? = null,
        val visionUsesMain: Boolean = false,
        val light: String? = null,
        val fallbacks: List<String> = emptyList(),
        val efforts: Map<ModelRole, String> = emptyMap(),
    ) {
        val referenced: Set<String> get() = setOfNotNull(main, vision, light) + fallbacks

        fun mapTo(ids: Map<String, String>) = RoleChoices(
            main = main?.let(ids::getValue),
            vision = vision?.let { RoleChoice.Model(ids.getValue(it)) }
                ?: if (visionUsesMain) RoleChoice.SameAsMain else RoleChoice.Off,
            light = light?.let { RoleChoice.Model(ids.getValue(it)) } ?: RoleChoice.SameAsMain,
            mainFallbacks = fallbacks.map(ids::getValue),
            reasoningEfforts = efforts,
        )
    }

    @Serializable
    private data class Envelope(
        val format: String,
        val version: Int,
        val settings: Settings? = null,
        val salt: String? = null,
        val encrypted: String? = null,
    )

    sealed interface Document {
        class Plain(val contents: Contents) : Document
        class Locked internal constructor(internal val salt: ByteArray, internal val encrypted: ByteArray) : Document
    }

    enum class Error { TooLarge, Invalid, Version, Password }
    class InvalidFile(val reason: Error) : IllegalArgumentException()

    fun read(input: InputStream): Document {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_BYTES) throw InvalidFile(Error.TooLarge)
            output.write(buffer, 0, count)
        }
        val file = parse<Envelope>(output.toByteArray())
        checkFile(file.format == FORMAT)
        if (file.version != VERSION) throw InvalidFile(Error.Version)
        if (file.settings != null) {
            checkFile(file.salt == null && file.encrypted == null)
            return Document.Plain(Contents(file.settings).also(::validate))
        }
        val salt = decode(file.salt)
        val encrypted = decode(file.encrypted)
        checkFile(salt.size == SALT_BYTES && encrypted.size >= 28)
        return Document.Locked(salt, encrypted)
    }

    fun unlock(file: Document.Locked, password: CharArray): Contents {
        val plain = try {
            cipher(password, file.salt).decrypt(file.encrypted)
        } catch (_: GeneralSecurityException) {
            throw InvalidFile(Error.Password)
        }
        return try {
            parse<Contents>(plain).also(::validate)
        } finally {
            plain.fill(0)
        }
    }

    fun write(contents: Contents, password: CharArray?): ByteArray {
        validate(contents)
        val file = if (password == null) {
            checkFile(contents.keys.isEmpty())
            Envelope(FORMAT, VERSION, settings = contents.settings)
        } else {
            require(password.size in MIN_PASSWORD..MAX_PASSWORD)
            val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
            val plain = Json.encodeToString(contents).encodeToByteArray()
            val encrypted = try {
                cipher(password, salt).encrypt(plain)
            } finally {
                plain.fill(0)
            }
            Envelope(FORMAT, VERSION, salt = encode(salt), encrypted = encode(encrypted))
        }
        return json.encodeToString(file).encodeToByteArray().also {
            if (it.size > MAX_BYTES) throw InvalidFile(Error.TooLarge)
        }
    }

    private fun cipher(password: CharArray, salt: ByteArray): KeyCipher {
        val spec = PBEKeySpec(password, salt, ITERATIONS, 256)
        val derived = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        val key = try {
            SecretKeySpec(derived, "AES")
        } finally {
            derived.fill(0)
        }
        return AesGcmKeyCipher { key }
    }

    private inline fun <reified T> parse(bytes: ByteArray): T = try {
        Json.decodeFromString<T>(bytes.decodeToString(throwOnInvalidSequence = true))
    } catch (_: SerializationException) {
        throw InvalidFile(Error.Invalid)
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw InvalidFile(Error.Invalid)
    }

    private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun decode(value: String?): ByteArray = try {
        Base64.getDecoder().decode(value ?: throw InvalidFile(Error.Invalid))
    } catch (_: IllegalArgumentException) {
        throw InvalidFile(Error.Invalid)
    }

    private fun validate(contents: Contents) {
        val (services, models, uses) = contents.settings
        checkFile(services.size in 1..100 && models.size <= 10)
        val byId = services.associateBy(Service::id)
        checkFile(byId.size == services.size && models.map(Model::id).toSet().size == models.size)
        checkFile(services.distinctBy { ProviderConnection.keyOf(it.kind, it.baseUrl, it.name) to it.account }.size == services.size)
        checkFile(models.distinctBy { it.service to it.name }.size == models.size)
        for (service in services) {
            checkFile(validText(service.id, 128) && validText(service.name, 160))
            address(service.baseUrl)
            checkFile(when (service.kind) {
                ProviderConfig.Kind.ChatGpt -> service.account == null &&
                    service.name == ProviderStore.CHATGPT_NAME && service.baseUrl == ChatGptAuth.API_BASE
                ProviderConfig.Kind.Xai -> service.account == null &&
                    service.name == ProviderStore.XAI_NAME && service.baseUrl == XaiAuth.API_BASE
                else -> service.account == null || (service.account == ProviderStore.OPENROUTER_SIGN_IN &&
                    service.kind == ProviderConfig.Kind.OpenAiCompat && service.name == ProviderStore.OPENROUTER_NAME &&
                    service.baseUrl == OpenRouterAuth.API_BASE)
            })
        }
        for (model in models) {
            val service = byId[model.service] ?: throw InvalidFile(Error.Invalid)
            checkFile(validText(model.id, 128) && validText(model.name, 512) && model.contextTokens > 0)
            model.api?.let { endpoint ->
                checkFile(!service.accountBased && sameOrigin(endpoint.url, service.baseUrl))
                checkFile(endpoint.reasoningField == null || validText(endpoint.reasoningField, 80))
            }
            for (options in listOfNotNull(model.reasoningEfforts, model.thinkingTypes)) {
                checkFile(options.size <= 20 && options.all { validText(it, 80) })
            }
        }
        checkFile(uses.referenced == models.map(Model::id).toSet())
        checkFile(!(uses.visionUsesMain && uses.vision != null))
        checkFile(uses.fallbacks.size <= MAX_MAIN_FALLBACKS && uses.fallbacks.distinct() == uses.fallbacks && uses.main !in uses.fallbacks)
        checkFile(uses.efforts.values.all { validText(it, 80) })
        for ((id, key) in contents.keys) {
            checkFile(byId[id]?.accountBased == false && key.length in 1..8192 && key.all { it in '!'..'~' })
        }
    }

    fun sameOrigin(first: String, second: String): Boolean {
        val a = address(first)
        val b = address(second)
        return a.scheme == b.scheme && a.host == b.host && a.port == b.port
    }

    private fun address(value: String): okhttp3.HttpUrl {
        checkFile(validText(value, 2048) && '\\' !in value && '?' !in value && '#' !in value &&
            '@' !in value.substringAfter("://").substringBefore('/'))
        val url = value.toHttpUrlOrNull() ?: throw InvalidFile(Error.Invalid)
        checkFile(value.startsWith("${url.scheme}://", ignoreCase = true) && url.username.isEmpty() && url.password.isEmpty())
        return url
    }

    private fun validText(text: String, max: Int): Boolean =
        text.isNotBlank() && text == text.trim() && text.length <= max &&
            text.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

    private fun checkFile(ok: Boolean) {
        if (!ok) throw InvalidFile(Error.Invalid)
    }
}

internal val ModelConfigFile.Service.accountBased: Boolean
    get() = account != null || kind == ProviderConfig.Kind.ChatGpt || kind == ProviderConfig.Kind.Xai

internal val Provider.accountBased: Boolean
    get() = signIn != null || kind == ProviderConfig.Kind.ChatGpt || kind == ProviderConfig.Kind.Xai
