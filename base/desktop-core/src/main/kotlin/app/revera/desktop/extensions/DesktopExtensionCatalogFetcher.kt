/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.myspoti.extensions.Archive
import app.myspoti.extensions.BlockList
import app.myspoti.extensions.Catalog
import app.myspoti.extensions.CodeHost
import app.myspoti.extensions.Discovery
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.GitHub
import app.myspoti.extensions.GitHubRepo
import app.myspoti.extensions.Manifest
import app.myspoti.extensions.Rating
import app.myspoti.extensions.SafeNet
import app.revera.desktop.contracts.DesktopPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

internal data class DesktopDiscoveryFetchResult(
    val entries: List<Catalog.Entry>,
    val ratings: Map<String, Rating>,
    val partialError: String?,
)

/**
 * Safe HTTPS transport, response caching, and package extraction for the Desktop Extension Catalog.
 * Mirrors mobile Revera's `ExtensionUpdates` / `ExtensionStore` discovery and repository formats.
 */
internal class DesktopExtensionCatalogFetcher(
    private val paths: DesktopPaths,
    httpClient: OkHttpClient? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val allowPlainHttpForTests: Boolean = false,
    private val discoverySearchUrlOverride: ((CodeHost) -> String?)? = null,
    private val ratingsUrlOverride: String? = null,
    private val blockedUrlOverride: String? = null,
    private val remoteSearchUrlOverride: ((String) -> String?)? = null,
    private val directRepoManifestUrlOverride: ((GitHubRepo, String) -> String?)? = null,
) {
    internal data class HttpAnswer(
        val status: Int,
        val body: ByteArray?,
        val location: String?,
        val finalUrl: String,
    )

    private val client: OkHttpClient = httpClient ?: SafeNet.client.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val cacheDir: File
        get() = File(paths.cacheDir, "extension-catalog")

    fun validateEndpointUrl(rawUrl: String): HttpUrl {
        val parsed = rawUrl.trim().toHttpUrlOrNull()
            ?: throw ExtensionException("Invalid repository or package URL")
        val schemeOk = parsed.scheme == "https" || (allowPlainHttpForTests && parsed.scheme == "http")
        if (!schemeOk || parsed.host.isBlank()) {
            throw ExtensionException("An HTTPS address is required")
        }
        if (!allowPlainHttpForTests) {
            SafeNet.checkUrlHost(parsed.host)
        }
        return parsed
    }

    suspend fun fetchCatalogIndex(indexUrl: String, force: Boolean): Catalog = withContext(dispatcher) {
        val text = fetchCachedText(
            url = indexUrl,
            maxAgeMs = INDEX_CACHE_MS,
            maxBytes = MAX_INDEX_BYTES,
            force = force,
        ) ?: throw ExtensionException("Catalog index returned HTTP 404")
        Catalog.parse(text)
    }

    suspend fun fetchBlockList(force: Boolean): BlockList = withContext(dispatcher) {
        val url = blockedUrlOverride ?: GitHub.BLOCKED_URL
        val cacheFile = File(cacheDir, "blocked.json")
        if (!force && cacheFile.isFile && System.currentTimeMillis() - cacheFile.lastModified() < BLOCKS_CACHE_MS) {
            return@withContext runCatching { BlockList.parse(cacheFile.readText(Charsets.UTF_8)) }
                .getOrDefault(BlockList.EMPTY)
        }
        val answer = runCatching { get(url, MAX_TEXT_BYTES) }.getOrNull()
            ?: return@withContext runCatching {
                if (cacheFile.isFile) BlockList.parse(cacheFile.readText(Charsets.UTF_8)) else BlockList.EMPTY
            }.getOrDefault(BlockList.EMPTY)
        if (answer.status != 404 && answer.status !in 200..299) {
            return@withContext runCatching {
                if (cacheFile.isFile) BlockList.parse(cacheFile.readText(Charsets.UTF_8)) else BlockList.EMPTY
            }.getOrDefault(BlockList.EMPTY)
        }
        val text = answer.body?.decodeToString().orEmpty()
        val parsed = runCatching { BlockList.of(answer.status, text) }.getOrDefault(BlockList.EMPTY)
        runCatching {
            cacheDir.mkdirs()
            DesktopAtomicFiles.writeText(cacheFile, if (answer.status == 404) "{}" else text)
        }
        parsed
    }

    suspend fun fetchCommunityDiscovery(
        force: Boolean,
        languageTag: String,
    ): DesktopDiscoveryFetchResult = withContext(dispatcher) {
        val failedHosts = mutableListOf<String>()
        val found = coroutineScope {
            CodeHost.entries.map { host ->
                async {
                    val searchUrl = discoverySearchUrlOverride?.invoke(host) ?: Discovery.searchUrl(host)
                    try {
                        val body = fetchCachedText(
                            url = searchUrl,
                            maxAgeMs = Discovery.CACHE_MS,
                            maxBytes = MAX_SEARCH_BYTES,
                            force = force,
                        ) ?: throw ExtensionException("${host.label} search returned 404")
                        Discovery.parse(host, body)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        synchronized(failedHosts) {
                            failedHosts.add("${host.label}: ${e.message ?: e.javaClass.simpleName}")
                        }
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        if (found.isEmpty() && failedHosts.size == CodeHost.entries.size) {
            throw ExtensionException(failedHosts.joinToString("; "))
        }

        val gate = Semaphore(MANIFEST_CONCURRENCY)
        val entries = coroutineScope {
            found.map { repoFound ->
                async {
                    gate.withPermit {
                        fetchManifestEntry(repoFound, languageTag = languageTag, force = force)
                    }
                }
            }.awaitAll().filterNotNull().distinctBy { it.id }
        }

        val githubSlugs = found.filter { it.host == CodeHost.GITHUB }.map { it.fullName }.toSet()
        val ratingsUrl = ratingsUrlOverride ?: Discovery.RATINGS_URL
        val ratings = if (githubSlugs.isNotEmpty()) {
            runCatching {
                fetchCachedText(
                    url = ratingsUrl,
                    maxAgeMs = Discovery.CACHE_MS,
                    maxBytes = MAX_SEARCH_BYTES,
                    force = force,
                )?.let { Discovery.parseRatings(it, githubSlugs) }
            }.getOrNull().orEmpty()
        } else {
            emptyMap()
        }

        DesktopDiscoveryFetchResult(
            entries = entries,
            ratings = ratings,
            partialError = failedHosts.takeIf { it.isNotEmpty() }?.joinToString("; "),
        )
    }

    /**
     * Searches GitHub/GitLab/Codeberg directly by repository reference (`owner/repo` or URL)
     * or searches GitHub for Revera/Myspoti extension repositories matching [rawQuery] whose
     * root `manifest.json` parses and validates cleanly.
     */
    suspend fun searchRemoteRepositories(
        rawQuery: String,
        languageTag: String,
    ): List<Catalog.Entry> = withContext(dispatcher) {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2) return@withContext emptyList()

        val directRepo = DesktopExtensionSearch.extractDirectRepoReference(trimmed)
        if (directRepo != null) {
            val branch = concreteBranch(directRepo, GitHubRepo.HEAD)
            val syntheticFound = Discovery.Found(
                fullName = "${directRepo.owner}/${directRepo.name}",
                owner = Discovery.Owner(login = directRepo.owner.substringBefore('/')),
                htmlUrl = directRepo.page,
                defaultBranch = branch,
                host = directRepo.host,
            )
            val directEntry = fetchManifestEntry(syntheticFound, languageTag = languageTag, force = false)
            return@withContext listOfNotNull(directEntry)
        }

        val terms = DesktopExtensionSearch.remoteSearchTerms(trimmed)
        if (terms.length < 2) return@withContext emptyList()

        val candidateRepos = LinkedHashMap<String, Discovery.Found>()
        val searchQueries = if (remoteSearchUrlOverride != null) {
            listOf(terms)
        } else {
            listOf(
                "$terms myspoti in:name,description,readme archived:false",
                "$terms revera in:name,description,readme archived:false",
            )
        }

        var lastError: Exception? = null
        for (searchExpr in searchQueries) {
            val url = remoteSearchUrlOverride?.invoke(searchExpr) ?: buildGitHubRemoteSearchUrl(searchExpr)
            try {
                val body = fetchCachedText(
                    url = url,
                    maxAgeMs = REMOTE_SEARCH_CACHE_MS,
                    maxBytes = MAX_SEARCH_BYTES,
                    force = false,
                ) ?: continue
                val found = Discovery.parseSearch(body)
                for (repoFound in found) {
                    val key = repoFound.repo?.slug ?: repoFound.fullName
                    candidateRepos.putIfAbsent(key, repoFound)
                }
                if (candidateRepos.size >= MAX_REMOTE_CANDIDATES) break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (candidateRepos.isNotEmpty()) break
            }
        }

        if (candidateRepos.isEmpty() && lastError != null) {
            throw lastError
        }

        val gate = Semaphore(MANIFEST_CONCURRENCY)
        coroutineScope {
            candidateRepos.values.take(MAX_REMOTE_CANDIDATES).map { repoFound ->
                async {
                    gate.withPermit {
                        fetchManifestEntry(repoFound, languageTag = languageTag, force = false)
                    }
                }
            }.awaitAll().filterNotNull().distinctBy { it.id }
        }
    }

    private fun buildGitHubRemoteSearchUrl(expr: String): String {
        val encoded = URLEncoder.encode(expr, "UTF-8").replace("+", "%20")
        return "https://api.github.com/search/repositories?q=$encoded&sort=updated&order=desc&per_page=$MAX_REMOTE_CANDIDATES"
    }

    private fun fetchManifestEntry(
        repoFound: Discovery.Found,
        languageTag: String,
        force: Boolean,
    ): Catalog.Entry? {
        val repo = repoFound.repo ?: return null
        val branchCandidates = buildList {
            add(repoFound.defaultBranch)
            if (repoFound.defaultBranch == GitHubRepo.HEAD) {
                add("main")
                add("master")
            }
        }.distinct()
        for (branch in branchCandidates) {
            val manifestUrl = directRepoManifestUrlOverride?.invoke(repo, branch)
                ?: repo.raw(branch, "manifest.json")
            try {
                val manifestText = fetchCachedText(
                    url = manifestUrl,
                    maxAgeMs = Discovery.CACHE_MS,
                    maxBytes = MAX_TEXT_BYTES,
                    force = force,
                ) ?: continue
                val parsed = Manifest.parse(manifestText)
                if (parsed.problems().isNotEmpty()) return null
                val resolvedFound = if (branch == repoFound.defaultBranch) repoFound else repoFound.copy(defaultBranch = branch)
                return Discovery.entry(resolvedFound, parsed.localized(languageTag))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    suspend fun downloadFromGitHub(
        repo: GitHubRepo,
        expectSha: String? = null,
    ): ByteArray = withContext(dispatcher) {
        val latestAnswer = runCatching { get(repo.latestRelease, MAX_TEXT_BYTES, follow = false) }.getOrNull()
        val tag = GitHub.tagFromLocation(latestAnswer?.location)
        val movedSlug = GitHub.repoOf(latestAnswer?.location)
        val effectiveRepo = movedSlug?.let { GitHubRepo.parse(it) } ?: repo

        var rawBytes: ByteArray? = null
        if (tag != null) {
            val assetUrl = effectiveRepo.releaseAsset(tag)
            if (assetUrl != null) {
                val assetAns = runCatching { get(assetUrl, GitHub.MAX_ARCHIVE) }.getOrNull()
                if (assetAns != null && assetAns.status in 200..299 && assetAns.body != null) {
                    rawBytes = assetAns.body
                }
            }
            if (rawBytes == null) {
                val tagAns = runCatching { get(effectiveRepo.archive(tag, tag = true), GitHub.MAX_ARCHIVE) }.getOrNull()
                if (tagAns != null && tagAns.status in 200..299 && tagAns.body != null) {
                    rawBytes = tagAns.body
                }
            }
        }
        if (rawBytes == null) {
            val ref = concreteBranch(effectiveRepo, GitHubRepo.HEAD)
            val headAns = get(effectiveRepo.archive(ref, tag = false), GitHub.MAX_ARCHIVE)
            if (headAns.status == 404) {
                throw ExtensionException("${effectiveRepo.host.label} repository ${effectiveRepo.slug} was not found")
            }
            if (headAns.status !in 200..299 || headAns.body == null) {
                throw ExtensionException("${effectiveRepo.host.label} answered HTTP ${headAns.status}")
            }
            rawBytes = headAns.body
        }

        val zipBytes = Archive.toPackage(rawBytes)
        verifyExpectedSha(rawBytes, zipBytes, expectSha)
        ExtensionPackage.read(zipBytes)
        zipBytes
    }

    suspend fun downloadDirectZip(
        packageUrl: String,
        expectSha: String? = null,
    ): ByteArray = withContext(dispatcher) {
        val answer = get(packageUrl, GitHub.MAX_ARCHIVE)
        if (answer.status !in 200..299 || answer.body == null) {
            throw ExtensionException("Package download failed (HTTP ${answer.status})")
        }
        val raw = answer.body
        val zipBytes = Archive.toPackage(raw)
        verifyExpectedSha(raw, zipBytes, expectSha)
        ExtensionPackage.read(zipBytes)
        zipBytes
    }

    private fun verifyExpectedSha(rawBytes: ByteArray, zipBytes: ByteArray, expectSha: String?) {
        val wanted = expectSha?.trim()?.lowercase().orEmpty()
        if (wanted.isEmpty()) return
        val rawSha = ExtensionPackage.sha256(rawBytes)
        val zipSha = ExtensionPackage.sha256(zipBytes)
        if (rawSha != wanted && zipSha != wanted) {
            throw ExtensionException("Package checksum mismatch (expected $wanted)")
        }
    }

    private fun concreteBranch(repo: GitHubRepo, ref: String): String {
        if (ref != GitHubRepo.HEAD) return ref
        val apiUrl = repo.defaultBranchApi ?: return ref
        return runCatching {
            get(apiUrl, MAX_TEXT_BYTES).body?.decodeToString()?.let(Discovery::parseDefaultBranch)
        }.getOrNull() ?: "main"
    }

    private fun fetchCachedText(
        url: String,
        maxAgeMs: Long,
        maxBytes: Int,
        force: Boolean,
    ): String? {
        val file = File(cacheDir, ExtensionPackage.sha256(url.toByteArray(Charsets.UTF_8)).take(24) + ".cache")
        if (!force && file.isFile && System.currentTimeMillis() - file.lastModified() < maxAgeMs) {
            return file.readText(Charsets.UTF_8).ifEmpty { null }
        }
        val accept = if (url.startsWith("https://api.github.com/")) "application/vnd.github+json" else null
        val answer = try {
            get(url, maxBytes, follow = true, accept = accept)
        } catch (e: Exception) {
            if (file.isFile && !force) return file.readText(Charsets.UTF_8).ifEmpty { null }
            throw e
        }
        if (answer.status == 404) {
            runCatching {
                cacheDir.mkdirs()
                DesktopAtomicFiles.writeText(file, "")
            }
            return null
        }
        if (answer.status !in 200..299) {
            val rateLimited = answer.status == 403 || answer.status == 429
            if (file.isFile && (!force || rateLimited)) {
                return file.readText(Charsets.UTF_8).ifEmpty { null }
            }
            val host = runCatching { URI(url).host }.getOrNull() ?: "remote host"
            val hint = if (rateLimited) " (rate limited; try again in a few minutes)" else ""
            throw ExtensionException("$host answered HTTP ${answer.status}$hint")
        }
        val text = answer.body?.decodeToString().orEmpty()
        runCatching {
            cacheDir.mkdirs()
            DesktopAtomicFiles.writeText(file, text)
        }
        return text
    }

    internal fun get(
        url: String,
        maxBytes: Int,
        follow: Boolean = true,
        accept: String? = null,
    ): HttpAnswer {
        var currentUrl = validateEndpointUrl(url)
        var redirects = 0
        while (true) {
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "Revera-Extensions/1")
                .header("Cache-Control", "no-cache")
            if (!accept.isNullOrBlank()) {
                reqBuilder.header("Accept", accept)
            }
            client.newCall(reqBuilder.build()).execute().use { response ->
                val status = response.code
                val location = response.header("Location")
                if (follow && location != null && status in REDIRECT_CODES) {
                    if (++redirects > MAX_REDIRECTS) {
                        throw ExtensionException("Too many HTTP redirects")
                    }
                    val nextUrl = currentUrl.resolve(location)
                        ?: throw ExtensionException("Invalid redirect target")
                    currentUrl = validateEndpointUrl(nextUrl.toString())
                    return@use
                }
                val bodyBytes = if (status in 200..299) {
                    response.body.byteStream().use { stream ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = stream.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            if (out.size() > maxBytes) {
                                throw ExtensionException("Response exceeds ${maxBytes / 1024} KB limit")
                            }
                        }
                        out.toByteArray()
                    }
                } else {
                    null
                }
                return HttpAnswer(status, bodyBytes, location, currentUrl.toString())
            }
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val MAX_TEXT_BYTES = 512 * 1024
        private const val MAX_INDEX_BYTES = 1024 * 1024
        private const val MAX_SEARCH_BYTES = 2 * 1024 * 1024
        private const val INDEX_CACHE_MS = 15L * 60L * 1000L
        private const val REMOTE_SEARCH_CACHE_MS = 15L * 60L * 1000L
        private const val BLOCKS_CACHE_MS = 24L * 3600L * 1000L
        private const val MANIFEST_CONCURRENCY = 8
        private const val MAX_REMOTE_CANDIDATES = 12
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
