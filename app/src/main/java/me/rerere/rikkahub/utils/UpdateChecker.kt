package me.rerere.rikkahub.utils

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

const val XUYAN_REPOSITORY = "a01284614505-web/xuyan"
const val XUYAN_RELEASES = "https://github.com/a01284614505-web/xuyan/releases"
private const val RP_PLAY_PACKAGE = "app.xuyan.rpplay1"
private const val MAX_METADATA = 2 * 1024 * 1024L
private const val MAX_APK = 150 * 1024 * 1024L
private const val CHECK_INTERVAL = 6 * 60 * 60 * 1000L
private val tagPattern = Regex("""rp-play-v(\d+\.\d+\.\d+)-(\d+)(?:-[A-Za-z0-9._-]+)?""")
private val digestPattern = Regex("sha256:[a-fA-F0-9]{64}")

/** Only an explicitly chosen GitHub repository; never accept a host, credentials, query or traversal. */
internal fun normalizePublicUpdateRepository(value: String): String? {
    val input = value.trim()
    val fullName = if (input.startsWith("https://github.com/")) {
        val path = input.removePrefix("https://github.com/").removeSuffix("/")
        val segments = path.split('/')
        if (segments.size == 3 && segments[2] == "releases") segments.take(2).joinToString("/") else path
    } else input
    val parts = fullName.split('/')
    if (parts.size != 2) return null
    val (owner, repo) = parts
    if (!owner.matches(Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?"))) return null
    if (!repo.matches(Regex("[A-Za-z0-9_.-]{1,100}")) || repo == "." || repo == "..") return null
    return "$owner/$repo"
}

internal fun updateReleasePage(repo: String): String {
    require(normalizePublicUpdateRepository(repo) == repo)
    return "https://github.com/$repo/releases"
}

/** Central API boundary: nullable token is anonymous mode; tokens can only reach the original private repo. */
internal fun updateApiRequest(repository: String, endpoint: String, token: String?, accept: String, versionCode: String): Request {
    require(normalizePublicUpdateRepository(repository) == repository)
    require(endpoint.matches(Regex("""/releases\?per_page=50&page=[1-5]|/releases/assets/[1-9][0-9]*""")))
    require(token == null || (repository == XUYAN_REPOSITORY && validUpdateToken(token)))
    return Request.Builder().url("https://api.github.com/repos/$repository$endpoint")
        .header("Accept", accept)
        .apply { if (token != null) header("Authorization", "Bearer $token") }
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", "Xuyan RP Play $versionCode").build()
}

/** Public release asset URL derived from validated metadata, not a remote URL field. No credentials. */
internal fun publicReleaseAssetRequest(info: UpdateInfo, download: UpdateDownload): Request {
    require(normalizePublicUpdateRepository(info.sourceRepository) == info.sourceRepository)
    val parsed = tagPattern.matchEntire(info.tag) ?: error("无效版本标签")
    require(parsed.groupValues[1] == info.version && parsed.groupValues[2].toIntOrNull() == info.versionCode)
    require(download in info.downloads && download.name in listOf("arm64", "x86_64", "universal").map {
        "Xuyan-RP-Play-${info.version}-${info.versionCode}-$it.apk"
    })
    return Request.Builder().url("https://github.com/${info.sourceRepository}/releases/download/${info.tag}/${download.name}").get().build()
}

/** Match exactly the official release tag/path and expected APK name before constructing a mirror URL. */
internal fun matchesOfficialPublicAssetPath(path: String): Boolean {
    val prefix = "/$XUYAN_PUBLIC_REPOSITORY/releases/download/"
    if (!path.startsWith(prefix)) return false
    val pieces = path.removePrefix(prefix).split('/')
    if (pieces.size != 2) return false
    val tag = tagPattern.matchEntire(pieces[0]) ?: return false
    val version = tag.groupValues[1]
    val code = tag.groupValues[2].toIntOrNull() ?: return false
    return pieces[1] in listOf("arm64", "x86_64", "universal").map {
        "Xuyan-RP-Play-$version-$code-$it.apk"
    }
}

/** Separate update authorization: never reused by assistant tools, prompts or backup. */
private object UpdateCredential {
    private const val KEY = "xuyan.private.release.update.v1"
    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "release-update.enc"))
    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    @Synchronized fun read(context: Context): String? = runCatching {
        val encrypted = file(context).readFully()
        require(encrypted.size in 29..2048)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, encrypted.copyOfRange(0, 12)))
        cipher.doFinal(encrypted.copyOfRange(12, encrypted.size)).decodeToString().takeIf(::validUpdateToken)
    }.getOrNull()

    @Synchronized fun save(context: Context, token: String) {
        require(validUpdateToken(token)) { "Token 格式无效" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        val encrypted = cipher.iv + cipher.doFinal(token.encodeToByteArray())
        val atomic = file(context)
        val stream = atomic.startWrite()
        try {
            stream.write(encrypted)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    @Synchronized fun clear(context: Context) {
        val atomic = file(context)
        atomic.delete()
        check(!atomic.baseFile.exists()) { "更新授权文件无法删除" }
        // Without the encrypted file a retained KeyStore key carries no credential.
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(KEY) } }
    }
}

internal fun validUpdateToken(token: String) =
    token.isNotBlank() && token.length <= 1024 && token.none { it.isWhitespace() || it.isISOControl() }

@Serializable
internal data class GitHubReleaseAsset(
    val id: Long = 0,
    val name: String = "",
    val size: Long = 0,
    val state: String = "",
    val digest: String? = null,
)

@Serializable
internal data class GitHubRelease(
    @SerialName("tag_name") val tag: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
    val body: String? = null,
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

data class UpdateDownload(
    val assetId: Long,
    val name: String,
    val bytes: Long,
    val sha256: String,
)

data class UpdateInfo(
    val version: String,
    val versionCode: Int,
    val tag: String,
    val prerelease: Boolean,
    val publishedAt: String,
    val changelog: String,
    val downloads: List<UpdateDownload>,
    val sourceRepository: String = XUYAN_REPOSITORY,
    val metadataRoute: UpdateRoute = UpdateRoute.DIRECT,
    val metadataNotice: String? = null,
)

data class VerifiedUpdateFile(val file: File, val route: UpdateRoute, val notice: String? = null)

/** Select only valid RP Play assets, comparing Android version codes (201 and 202 are both 3.3.1). */
internal fun chooseUpdate(releases: List<GitHubRelease>, installed: Int, previews: Boolean, abis: List<String>): UpdateInfo? =
    releases.asSequence().filter { !it.draft && (previews || !it.prerelease) && !it.publishedAt.isNullOrBlank() }
        .mapNotNull { release ->
            val tag = tagPattern.matchEntire(release.tag) ?: return@mapNotNull null
            val version = tag.groupValues[1]
            val code = tag.groupValues[2].toIntOrNull()?.takeIf { it > installed } ?: return@mapNotNull null
            val prefix = "Xuyan-RP-Play-$version-$code-"
            val supported = buildList {
                if ("arm64-v8a" in abis) add("arm64")
                if ("x86_64" in abis) add("x86_64")
                if (isNotEmpty()) add("universal")
            }
            val downloads = supported.mapNotNull { architecture ->
                val asset = release.assets.singleOrNull { it.name == "$prefix$architecture.apk" } ?: return@mapNotNull null
                val digest = asset.digest?.takeIf(digestPattern::matches) ?: return@mapNotNull null
                if (asset.id <= 0 || asset.state != "uploaded" || asset.size !in 1..MAX_APK) return@mapNotNull null
                UpdateDownload(asset.id, asset.name, asset.size, digest.removePrefix("sha256:").lowercase())
            }
            if (downloads.isEmpty()) return@mapNotNull null
            UpdateInfo(version, code, release.tag, release.prerelease, requireNotNull(release.publishedAt),
                release.body.orEmpty().take(32_000), downloads)
        }.maxByOrNull { it.versionCode }

/** The primary is authoritative for "no update"; a mirror miss is not proof nothing newer exists. */
internal fun selectRoutedUpdate(
    result: RoutedUpdate<List<GitHubRelease>>, config: UpdatePreferences, installed: Int, abis: List<String>,
): UpdateInfo? {
    val selected = chooseUpdate(result.value, installed, config.includePrerelease, abis)
    if (selected == null && result.route == UpdateRoute.MIRROR) {
        throw UpdateFailure(UpdateFailureKind.MIRROR_NO_MATCH, directFailure = result.directFailure, mirrorAttempted = true)
    }
    return selected?.copy(sourceRepository = config.repository, metadataRoute = result.route,
        metadataNotice = result.directFailure?.let { "${it.message}已改用第三方镜像检查，信息可能有延迟。" })
}

/** Asset name is only a hint; check the actual archive's native library directories. */
internal fun matchesReleaseAbi(file: File, name: String, deviceAbis: List<String>): Boolean {
    val supported = deviceAbis.toSet().intersect(setOf("arm64-v8a", "x86_64"))
    val declared = when {
        name.endsWith("-arm64.apk") -> setOf("arm64-v8a")
        name.endsWith("-x86_64.apk") -> setOf("x86_64")
        name.endsWith("-universal.apk") -> supported
        else -> return false
    }
    val usable = supported.intersect(declared)
    if (usable.isEmpty()) return false
    return runCatching {
        ZipFile(file).use { zip ->
            val native = zip.entries().asSequence().filter { !it.isDirectory }.mapNotNull {
                val parts = it.name.split('/')
                if (parts.size == 3 && parts[0] == "lib" && parts[2].endsWith(".so")) parts[1] else null
            }.toSet()
            // Java-only APKs have no native architecture requirement; otherwise at least
            // one declared ABI must really be present.
            native.isEmpty() || native.any { it in usable }
        }
    }.getOrDefault(false)
}

/** Recheck the stored bytes when handing off to the installer; never trust a stale file path. */
internal suspend fun matchesReleaseDigest(file: File, download: UpdateDownload): Boolean {
    if (download.bytes !in 1..MAX_APK || file.length() != download.bytes ||
        !digestPattern.matches("sha256:${download.sha256}")) return false
    val digest = MessageDigest.getInstance("SHA-256")
    var bytes = 0L
    return try {
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                bytes += n
                if (bytes > download.bytes) return false
                digest.update(buffer, 0, n)
            }
        }
        bytes == download.bytes && hex(digest.digest()).equals(download.sha256, ignoreCase = true)
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }
}

internal fun safeReleaseRedirect(url: HttpUrl): Boolean =
    url.scheme == "https" && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() &&
        url.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")

data class UpdatePreferences(
    val authorized: Boolean,
    val includePrerelease: Boolean,
    val automatic: Boolean,
    val revision: Long = 0,
    val requested: Boolean = false,
    val publicRepository: String? = null,
    val usePublicMirror: Boolean = true,
) {
    val repository: String get() = publicRepository ?: XUYAN_REPOSITORY
    val releasePage: String get() = updateReleasePage(repository)
}

/** Explicitly selected public GitHub repository or fixed private source; user-initiated verified APK download. */
class UpdateChecker(
    private val context: Context,
    appScope: AppScope,
) {
    private val prefs = context.getSharedPreferences("xuyan-release-update", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.MINUTES).retryOnConnectionFailure(false).build()
    // Metadata calls are small; do not wait for the APK timeout before trying the public fallback.
    private val metadataClient = client.newBuilder().connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()
    private val downloadMutex = Mutex()
    val supported: Boolean = BuildConfig.XUYAN_UPDATES_ENABLED && !BuildConfig.IS_PLAY_STORE &&
        BuildConfig.APPLICATION_ID == RP_PLAY_PACKAGE
    private val initialSource = resolveInitialUpdateSource(
        supported = supported,
        enabled = prefs.getBoolean("enabled", true),
        hasExplicitEnabled = prefs.contains("enabled"),
        savedPublicRepositoryInput = prefs.getString("publicRepository", null),
        hasPrivateCredential = supported && prefs.getString("publicRepository", null) == null &&
            UpdateCredential.read(context) != null,
    )
    private val _preferences = MutableStateFlow(UpdatePreferences(
        authorized = initialSource.authorized,
        includePrerelease = prefs.getBoolean("preview", true),
        automatic = prefs.getBoolean("automatic", true),
        publicRepository = initialSource.publicRepository,
        usePublicMirror = prefs.getBoolean("publicMirror", true),
    ))
    val preferences: StateFlow<UpdatePreferences> = _preferences

    @Synchronized fun authorize(token: String) {
        check(supported)
        UpdateCredential.save(context, token.trim())
        check(prefs.edit().remove("publicRepository").putBoolean("enabled", true).commit())
        publish(authorized = true, requested = true, publicRepository = null)
    }

    // Explicit shortcut only. Keep the encrypted credential until disconnect.
    @Synchronized fun useOfficialPublicSource() {
        check(supported)
        check(prefs.edit().putString("publicRepository", XUYAN_PUBLIC_REPOSITORY)
            .putBoolean("enabled", true).commit())
        publish(authorized = true, requested = true, publicRepository = XUYAN_PUBLIC_REPOSITORY)
    }

    @Synchronized fun usePublicSource(repository: String) {
        check(supported)
        val normalized = normalizePublicUpdateRepository(repository) ?: error("无效的 GitHub 仓库")
        // Public mode must not depend on Android Keystore. Clear an existing private credential first.
        UpdateCredential.clear(context)
        check(prefs.edit().putString("publicRepository", normalized).putBoolean("enabled", true).commit())
        publish(authorized = true, requested = true, publicRepository = normalized)
    }

    @Synchronized fun disconnect() {
        check(prefs.edit().remove("publicRepository").putBoolean("enabled", false).commit())
        publish(authorized = false, publicRepository = null)
        UpdateCredential.clear(context)
    }

    @Synchronized fun setPreview(include: Boolean) {
        prefs.edit().putBoolean("preview", include).apply()
        publish(preview = include, requested = true)
    }

    @Synchronized fun setAutomatic(enable: Boolean) {
        prefs.edit().putBoolean("automatic", enable).apply()
        publish(automatic = enable, requested = enable)
    }

    @Synchronized fun setPublicMirror(enable: Boolean) {
        prefs.edit().putBoolean("publicMirror", enable).apply()
        publish(usePublicMirror = enable, requested = true)
    }

    @Synchronized fun refresh() = publish(requested = true)

    /** Reserved entry point for a future trusted push adapter. A signal is only an invalidation hint. */
    @Synchronized fun onReleaseSignal() {
        val config = _preferences.value
        if (supported && config.authorized && config.automatic) publish(requested = true)
    }

    private fun publish(
        authorized: Boolean = _preferences.value.authorized,
        preview: Boolean = _preferences.value.includePrerelease,
        automatic: Boolean = _preferences.value.automatic,
        requested: Boolean = false,
        publicRepository: String? = _preferences.value.publicRepository,
        usePublicMirror: Boolean = _preferences.value.usePublicMirror,
    ) {
        _preferences.value = UpdatePreferences(authorized, preview, automatic, _preferences.value.revision + 1,
            requested, publicRepository, usePublicMirror)
    }

    val updateState: StateFlow<UiState<UpdateInfo?>> = preferences.flatMapLatest { config ->
        flow {
            if (!supported || !config.authorized || (!config.automatic && !config.requested)) {
                emit(UiState.Idle)
                return@flow
            }
            do {
                emit(UiState.Loading)
                try {
                    emit(UiState.Success(fetchLatest(config)))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: UpdateFailure) {
                    // UpdateFailure is composed exclusively from fixed reasons and numeric HTTP status.
                    emit(UiState.Error(e))
                } catch (_: Exception) {
                    // Never pass exception text (possibly URLs or headers) into UI/logs.
                    emit(UiState.Error(IllegalStateException("无法检查续演更新，请核对网络及仓库读取权限。")))
                }
                if (!config.automatic) break
                delay(CHECK_INTERVAL)
            } while (true)
        }.flowOn(Dispatchers.IO)
    }.stateIn(appScope, SharingStarted.Eagerly, UiState.Idle)

    private fun tokenFor(config: UpdatePreferences): String? {
        check(config.authorized && preferences.value.revision == config.revision)
        return if (config.publicRepository != null) null else UpdateCredential.read(context) ?: error("授权失效")
    }

    private fun request(config: UpdatePreferences, endpoint: String, token: String?, accept: String) =
        updateApiRequest(config.repository, endpoint, token, accept, BuildConfig.VERSION_CODE.toString())

    private suspend fun fetchLatest(config: UpdatePreferences): UpdateInfo? {
        val token = tokenFor(config)
        val eligible = canUseUpdateMirror(config, token)
        val result = withUpdateFallback<List<GitHubRelease>>(eligible, metadata = true) { route ->
            // The deadline is for the whole listing (not five unbounded page requests).
            val releases = withTimeoutOrNull(if (route == UpdateRoute.DIRECT) 12_000L else 25_000L) {
                val all = mutableListOf<GitHubRelease>()
                // Do not use /latest: it excludes preview builds and does not compare Android version codes.
                for (page in 1..5) {
                    checkCurrent(config, token)
                    val direct = request(config, "/releases?per_page=50&page=$page", token, "application/vnd.github+json")
                    val routed = if (route == UpdateRoute.MIRROR) officialMirrorRequest(direct) else direct
                    val entries = metadataClient.newCall(routed).consumeUpdateResponse { response ->
                        checkUpdateHttp(response)
                        val source = response.body.source()
                        if (source.request(MAX_METADATA + 1)) throw UpdateFailure(UpdateFailureKind.METADATA)
                        try {
                            json.decodeFromString<List<GitHubRelease>>(source.buffer.readUtf8()).also { entries ->
                                if (entries.size > 50 || entries.any { it.tag.isBlank() }) {
                                    throw UpdateFailure(UpdateFailureKind.METADATA)
                                }
                            }
                        } catch (_: SerializationException) {
                            throw UpdateFailure(UpdateFailureKind.METADATA)
                        } catch (_: IllegalArgumentException) {
                            throw UpdateFailure(UpdateFailureKind.METADATA)
                        }
                    }
                    all += entries
                    if (entries.size < 50) break
                }
                all
            } ?: throw UpdateFailure(UpdateFailureKind.TIMEOUT)
            checkCurrent(config, token)
            releases
        }
        return selectRoutedUpdate(result, config, BuildConfig.VERSION_CODE.toInt(), Build.SUPPORTED_ABIS.toList())
    }

    private fun checkCurrent(config: UpdatePreferences, token: String?) {
        if (preferences.value.revision != config.revision || tokenFor(config) != token) {
            throw UpdateFailure(UpdateFailureKind.CHANGED)
        }
    }

    private fun <T> storage(block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        throw UpdateFailure(UpdateFailureKind.STORAGE)
    }

    private fun consumeApk(response: Response, file: File, download: UpdateDownload) {
        checkUpdateHttp(response)
        val body = response.body
        val size = body.contentLength()
        if (size >= 0 && size != download.bytes) throw UpdateFailure(UpdateFailureKind.VERIFICATION)
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        // Do not recreate a temp file after coroutine cancellation has removed it.
        val output = storage { Files.newOutputStream(file.toPath(), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING) }
        try {
            body.byteStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    bytes += n
                    if (bytes > download.bytes || bytes > MAX_APK) throw UpdateFailure(UpdateFailureKind.VERIFICATION)
                    digest.update(buffer, 0, n)
                    storage { output.write(buffer, 0, n) }
                }
            }
        } finally {
            storage { output.close() }
        }
        if (bytes != download.bytes || hex(digest.digest()) != download.sha256) {
            throw UpdateFailure(UpdateFailureKind.VERIFICATION)
        }
    }

    private suspend fun fetchApk(request: Request, file: File, download: UpdateDownload) {
        val redirect = client.newCall(request).consumeUpdateResponse { response ->
            if (response.code in setOf(301, 302, 303, 307, 308)) {
                response.header("Location")?.let { location -> runCatching { location.toHttpUrl() }.getOrNull() }
                    ?.takeIf(::safeReleaseRedirect) ?: throw UpdateFailure(UpdateFailureKind.REDIRECT)
            } else {
                consumeApk(response, file, download)
                null
            }
        }
        if (redirect != null) {
            // Never forward PAT or mirror headers to a signed asset host. Only one validated HTTPS hop.
            client.newCall(Request.Builder().url(redirect).get().build()).consumeUpdateResponse { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) throw UpdateFailure(UpdateFailureKind.REDIRECT)
                consumeApk(response, file, download)
            }
        }
    }

    /** Download only a current trusted metadata asset, verify digest, app id, version and installed signer. */
    suspend fun downloadVerified(info: UpdateInfo, download: UpdateDownload): VerifiedUpdateFile = downloadMutex.withLock {
        withContext(Dispatchers.IO) {
            check(supported && info.versionCode > BuildConfig.VERSION_CODE.toInt())
            val config = preferences.value
            val token = tokenFor(config)
            check(info.sourceRepository == config.repository)
            val latest = fetchLatest(config)
            if (latest == null || latest.tag != info.tag || latest.versionCode != info.versionCode ||
                download !in latest.downloads) throw UpdateFailure(UpdateFailureKind.CHANGED)
            val dir = File(context.cacheDir, "verified-release").apply { mkdirs() }
            // Only strictly parsed names from the selected trusted release are accepted.
            val file = storage { File.createTempFile("xuyan-", ".apk", dir) }
            try {
                val direct = if (config.publicRepository != null) publicReleaseAssetRequest(latest, download)
                    else request(config, "/releases/assets/${download.assetId}", token, "application/octet-stream")
                val result = withUpdateFallback(canUseUpdateMirror(config, token), metadata = false) { route ->
                    checkCurrent(config, token)
                    fetchApk(if (route == UpdateRoute.MIRROR) officialMirrorRequest(direct) else direct, file, download)
                    checkCurrent(config, token)
                    if (!matchesReleaseAbi(file, download.name, Build.SUPPORTED_ABIS.toList())) {
                        throw UpdateFailure(UpdateFailureKind.VERIFICATION)
                    }
                    try {
                        verifyPackage(file, info.versionCode)
                    } catch (_: Exception) {
                        throw UpdateFailure(UpdateFailureKind.VERIFICATION)
                    }
                }
                VerifiedUpdateFile(file, result.route, result.directFailure?.let { "${it.message}已改用第三方镜像下载。" })
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyPackage(file: File, expectedCode: Int) {
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: error("无法解析 APK")
        fun code(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        fun signers(info: PackageInfo): Set<String> =
            (if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures)
                .orEmpty().map { hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet()
        check(archive.packageName == RP_PLAY_PACKAGE && installed.packageName == RP_PLAY_PACKAGE)
        check(code(archive) == expectedCode.toLong() && code(archive) > code(installed))
        val original = signers(installed)
        check(original.isNotEmpty() && original == signers(archive)) { "APK 签名不匹配" }
    }

    /** Explicit second user action; the system installer still requires confirmation. */
    suspend fun openVerifiedInstaller(activityContext: Context, file: File, info: UpdateInfo, download: UpdateDownload) {
        check(supported)
        val config = preferences.value
        check(info.sourceRepository == config.repository && download in info.downloads)
        val token = tokenFor(config)
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "verified-release").canonicalFile
            check(file.canonicalFile.parentFile == dir)
            check(matchesReleaseDigest(file, download)) { "APK 校验值不匹配" }
            check(matchesReleaseAbi(file, download.name, Build.SUPPORTED_ABIS.toList())) { "APK 架构不匹配" }
            verifyPackage(file, info.versionCode)
            check(preferences.value.revision == config.revision && tokenFor(config) == token)
        }
        check(context.packageManager.canRequestPackageInstalls()) { "请先允许续演安装未知应用" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        activityContext.startActivity(intent)
    }
}

private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

/**
 * 版本号值类，封装版本号字符串并提供比较功能
 *
 * 支持完整的 SemVer 规范：MAJOR.MINOR.PATCH[-prerelease][+build]
 * - 预发布版本优先级低于正式版：1.0.0-alpha < 1.0.0
 * - 预发布标识符按段逐个比较：数字按数值比较，字符串按字典序比较
 * - 预发布标识符优先级：alpha < beta < rc（通过字典序自然满足）
 * - build metadata（+号后面的部分）不影响优先级比较
 */
@JvmInline
value class Version(val value: String) : Comparable<Version> {

    private fun parse(): ParsedVersion {
        // 去掉 build metadata（+号后面的部分）
        val withoutBuild = value.split("+").first()
        // 分离主版本号和预发布标识符
        val hyphenIndex = withoutBuild.indexOf('-')
        val (coreStr, prereleaseStr) = if (hyphenIndex >= 0) {
            withoutBuild.substring(0, hyphenIndex) to withoutBuild.substring(hyphenIndex + 1)
        } else {
            withoutBuild to null
        }
        val core = coreStr.split(".").map { it.toIntOrNull() ?: 0 }
        val prerelease = prereleaseStr?.split(".")
        return ParsedVersion(core, prerelease)
    }

    override fun compareTo(other: Version): Int {
        val a = this.parse()
        val b = other.parse()

        // 先比较主版本号
        val maxLen = maxOf(a.core.size, b.core.size)
        for (i in 0 until maxLen) {
            val ap = if (i < a.core.size) a.core[i] else 0
            val bp = if (i < b.core.size) b.core[i] else 0
            if (ap != bp) return ap.compareTo(bp)
        }

        // 主版本号相同时比较预发布标识符
        // 有预发布标识符的版本优先级低于没有的：1.0.0-alpha < 1.0.0
        return when {
            a.prerelease == null && b.prerelease == null -> 0
            a.prerelease != null && b.prerelease == null -> -1
            a.prerelease == null && b.prerelease != null -> 1
            else -> comparePrerelease(a.prerelease!!, b.prerelease!!)
        }
    }

    companion object {
        fun compare(version1: String, version2: String): Int {
            return Version(version1).compareTo(Version(version2))
        }

        private fun comparePrerelease(a: List<String>, b: List<String>): Int {
            val maxLen = maxOf(a.size, b.size)
            for (i in 0 until maxLen) {
                // 字段少的优先级更低：1.0.0-alpha < 1.0.0-alpha.1
                if (i >= a.size) return -1
                if (i >= b.size) return 1

                val aNum = a[i].toIntOrNull()
                val bNum = b[i].toIntOrNull()

                val cmp = when {
                    // 都是字：按数值比较
                    aNum != null && bNum != null -> aNum.compareTo(bNum)
                    // 数字优先级低于字符串
                    aNum != null -> -1
                    bNum != null -> 1
                    // 都是字符串：按字典序比较
                    else -> a[i].compareTo(b[i])
                }
                if (cmp != 0) return cmp
            }
            return 0
        }
    }
}

private data class ParsedVersion(
    val core: List<Int>,
    val prerelease: List<String>?,
)

// 扩展操作符函数，使比较更直观
operator fun String.compareTo(other: Version): Int = Version(this).compareTo(other)
operator fun Version.compareTo(other: String): Int = this.compareTo(Version(other))
