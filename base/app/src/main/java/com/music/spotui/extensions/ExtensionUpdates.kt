package com.music.spotui.extensions

import app.myspoti.engine.BuildConfig
import app.myspoti.extensions.Archive
import app.myspoti.extensions.BlockList
import app.myspoti.extensions.Catalog
import app.myspoti.extensions.CodeDiff
import app.myspoti.extensions.CodeHost
import app.myspoti.extensions.Discovery
import app.myspoti.extensions.ExtensionException
import app.myspoti.extensions.ExtensionPackage
import app.myspoti.extensions.GitHub
import app.myspoti.extensions.GitHubRepo
import app.myspoti.extensions.Manifest
import app.myspoti.extensions.Origin
import app.myspoti.extensions.RepoIds
import app.myspoti.extensions.Snapshot
import app.myspoti.extensions.UpdateGate
import app.myspoti.host.android.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Extensions installed from GitHub: package downloads, the daily update check and [UpdateGate],
 * staging/accept/decline/revert, and the kill switch (`blocked.json`).
 *
 * The extension's copy on the phone is complete: a deleted or unreachable repository changes
 * nothing to what runs; the extension is only marked "source gone".
 */
object ExtensionUpdates {
    private const val DAY_MS = 24 * 3600 * 1000L
    private const val MAX_TEXT = 512 * 1024

    /** A package downloaded and read, with where it came from on GitHub (null: not from GitHub). */
    class Fetched(val zip: ByteArray, val pkg: ExtensionPackage, val origin: Origin?)

    /** What a check found, for the "Check for updates" button. */
    enum class Result {
        UP_TO_DATE, APPLIED, WAITING, REPO_CHANGED, NEEDS_OK, DECLINED,
        SOURCE_GONE, INCOMPATIBLE, BLOCKED, NOT_FROM_GITHUB, FAILED,
    }

    /** One HTTP answer: [status], bounded [body], redirect [location] when not followed, and [finalUrl]. */
    internal class Answer(val status: Int, val body: ByteArray?, val location: String?, val finalUrl: String)

    private val _blocks = MutableStateFlow(BlockList.EMPTY)
    val blocks: StateFlow<BlockList> = _blocks.asStateFlow()

    /** The ids being checked now (a spinner on the button). */
    val checking = MutableStateFlow<Set<String>>(emptySet())

    /** Ids whose Accept runs: a second tap meanwhile does nothing. */
    private val accepting = ConcurrentHashMap.newKeySet<String>()

    fun blocked(id: String, sha256: String?): Catalog.Block? = _blocks.value.blocks(id, sha256)

    // ── Downloads & host lookups ──

    internal fun get(
        url: String,
        max: Int,
        follow: Boolean = true,
        accept: String? = null,
        method: String = "GET",
        body: String? = null,
        token: String? = null,
    ): Answer = ExtensionUpdateHttp.get(url, max, follow, accept, method, body, token)

    internal fun cached(url: String, maxAgeMs: Long, max: Int = MAX_TEXT, force: Boolean = false): String? =
        ExtensionUpdateHttp.cached(url, maxAgeMs, max, force)

    private fun latestTag(repo: GitHubRepo): Pair<String?, String?> {
        val a = get(repo.latestRelease, MAX_TEXT, follow = false)
        return GitHub.tagFromLocation(a.location) to GitHub.repoOf(a.location)
    }

    /** [ref], with `HEAD` resolved to the default branch name where the host's raw URLs require one. */
    private fun concrete(repo: GitHubRepo, ref: String): String {
        if (ref != GitHubRepo.HEAD) return ref
        val api = repo.defaultBranchApi ?: return ref
        return runCatching { get(api, MAX_TEXT).body?.decodeToString()?.let(Discovery::parseDefaultBranch) }.getOrNull() ?: "main"
    }

    /** Numeric repository/owner ids from the host (null when unreachable: nothing is pinned then). */
    internal fun identity(repo: GitHubRepo): RepoIds? = runCatching {
        val accept = if (repo.host == CodeHost.GITHUB) "application/vnd.github+json" else null
        val a = get(Discovery.identityUrl(repo), MAX_TEXT, accept = accept)
        if (a.status in 200..299) a.body?.decodeToString()?.let { Discovery.parseIdentity(repo.host, it) } else null
    }.getOrNull()

    private class SourceGone : ExtensionException("its GitHub repository is gone")

    /**
     * Fetches the complete extension from [repo]: at [ref] when given, else the newest release
     * (asset or archive), else the default branch archive.
     */
    suspend fun fromGitHub(
        repo: GitHubRepo,
        ref: String? = null,
        tag: Boolean = false,
        expectSha: String? = null,
    ): Fetched = withContext(Dispatchers.IO) {
        var at = ref
        var isTag = tag
        var movedTo: String? = null
        if (at == null) latestTag(repo).let { (t, r) -> at = t; isTag = t != null; movedTo = r }
        var asset = false
        var answer: Answer? = null
        val tagRef = at
        if (isTag && tagRef != null) {
            answer = repo.releaseAsset(tagRef)?.let { get(it, GitHub.MAX_ARCHIVE) }?.takeIf { it.status in 200..299 }
            asset = answer != null
        }
        if (answer == null) {
            answer = get(repo.archive(at ?: concrete(repo, GitHubRepo.HEAD), isTag), GitHub.MAX_ARCHIVE)
            if (answer.status == 404) throw SourceGone()
            if (answer.status !in 200..299) throw ExtensionException("${repo.host.label} answered ${answer.status}")
        }
        val raw = answer.body ?: throw ExtensionException("${repo.host.label} sent nothing")
        val zip = Archive.toPackage(raw)
        if (expectSha != null && ExtensionPackage.sha256(raw) != expectSha.lowercase() && ExtensionPackage.sha256(zip) != expectSha.lowercase()) {
            throw ExtensionException("the package is not the one the store lists (sha256 differs)")
        }
        val pkg = ExtensionPackage.read(zip)
        val from = movedTo ?: GitHub.repoOf(answer.finalUrl) ?: repo.slug
        val ids = identity(GitHubRepo.parse(from) ?: repo)
        Fetched(
            zip,
            pkg,
            Origin(
                from,
                at ?: GitHubRepo.HEAD,
                isTag,
                commit = if (asset) null else Archive.commit(raw),
                asset = asset,
                repoId = ids?.repo,
                ownerId = ids?.owner,
            ),
        )
    }

    // ── Periodic & manual update checks ──

    /** Once at launch, then every 6 hours while running: refresh the kill switch and due updates. */
    suspend fun daily() {
        while (true) {
            try {
                refreshBlocks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("ext: blocked.json not read: ${e.message}")
            }
            try {
                checkAll(force = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("ext: periodic update check failed: ${e.message}")
            }
            delay(6 * 3600 * 1000L)
        }
    }

    /** Every extension from GitHub or built-ins not checked for a day ([force]: all of them). */
    suspend fun checkAll(force: Boolean) {
        val now = System.currentTimeMillis()
        Extensions.registry.value.extensions
            .filter { (it.origin != null || BuiltinExtensions.contains(it.id)) && (force || now - it.lastCheck > DAY_MS) }
            .forEach { check(it.id, manual = force) }
    }

    /** Checks for a newer version of [id], applying harmless updates or staging gated ones. */
    suspend fun check(id: String, manual: Boolean): Result = withContext(Dispatchers.IO) {
        val e = Extensions.registry.value.find(id) ?: return@withContext Result.FAILED
        if (BuiltinExtensions.contains(id)) {
            checking.value = checking.value + id
            try {
                val result = try {
                    BuiltinExtensions.check(id, manual)
                } catch (c: CancellationException) {
                    throw c
                } catch (ex: Exception) {
                    Extensions.log(id, "built-in update failed: ${ex.message}")
                    Result.FAILED
                }
                if (result != Result.FAILED) {
                    Extensions.update { r -> r.find(id)?.let { r.put(it.copy(lastCheck = System.currentTimeMillis())) } ?: r }
                }
                return@withContext result
            } finally {
                checking.value = checking.value - id
            }
        }
        val origin = e.origin ?: return@withContext Result.NOT_FROM_GITHUB
        val repo = origin.gitHub() ?: return@withContext Result.NOT_FROM_GITHUB
        checking.value = checking.value + id
        try {
            val result = try {
                checkOnce(e, origin, repo, manual)
            } catch (c: CancellationException) {
                throw c
            } catch (_: SourceGone) {
                Extensions.update { r -> r.find(id)?.let { r.put(it.copy(sourceGone = true)) } ?: r }
                if (!e.sourceGone) {
                    Extensions.log(id, "its GitHub repository ${origin.repo} is gone: it keeps running from the copy on the phone")
                }
                Result.SOURCE_GONE
            } catch (ex: Exception) {
                Extensions.log(id, "update check failed: ${ex.message ?: ex}")
                Result.FAILED
            }
            if (result != Result.FAILED) {
                Extensions.update { r -> r.find(id)?.let { r.put(it.copy(lastCheck = System.currentTimeMillis())) } ?: r }
            }
            result
        } finally {
            checking.value = checking.value - id
        }
    }

    private suspend fun checkOnce(e: InstalledExtension, origin: Origin, repo: GitHubRepo, manual: Boolean): Result {
        val id = e.id
        val (tag, movedTo) = latestTag(repo)
        val ref = tag ?: if (origin.tag) GitHubRepo.HEAD else origin.ref
        val manifestAnswer = get(repo.raw(concrete(repo, ref), "manifest.json"), MAX_TEXT)
        if (manifestAnswer.status == 404 && tag == null) throw SourceGone()
        val listed = manifestAnswer.body?.let { runCatching { Manifest.parse(it.decodeToString()) }.getOrNull() }
        val head = tag == null
        if (e.sourceGone) Extensions.update { r -> r.find(id)?.let { r.put(it.copy(sourceGone = false)) } ?: r }
        if (listed != null) {
            if (listed.versionCode < e.versionCode || (listed.versionCode == e.versionCode && !head)) return Result.UP_TO_DATE
            if (listed.versionCode > e.versionCode) {
                if (!manual && listed.versionCode == e.declinedVersionCode) return Result.DECLINED
                if (e.pendingUpdate?.kept?.versionCode == listed.versionCode) return Result.NEEDS_OK
            }
        }
        val f = fromGitHub(repo, tag ?: ref, tag = tag != null).let { fetched ->
            movedTo?.let { Fetched(fetched.zip, fetched.pkg, fetched.origin?.copy(repo = it)) } ?: fetched
        }
        val m = f.pkg.manifest
        if (m.versionCode < e.versionCode || (m.versionCode == e.versionCode && (!head || f.pkg.sha256 == e.sha256))) {
            return Result.UP_TO_DATE
        }
        if (!manual && m.versionCode == e.declinedVersionCode && (e.declinedSha == null || e.declinedSha == f.pkg.sha256)) {
            return Result.DECLINED
        }
        if (blocked(m.id, f.pkg.sha256) != null) return Result.BLOCKED
        val compatEntry = Catalog.Entry(
            m.id, m.name, m.version, m.versionCode, m.apiVersion, m.author,
            url = "", sha256 = "", minAppVersion = m.minAppVersion,
        )
        if (!compatEntry.compatible(BuildConfig.VERSION_NAME)) return Result.INCOMPATIBLE
        val running = Extensions.pkg(id)
        var accepted = e.accepted ?: Extensions.manifest(id)?.let { Snapshot.of(it, origin.repo) } ?: return Result.FAILED
        // Installs from before code and repository identity were pinned: pin now without re-asking.
        if (accepted.scriptSha == null || accepted.repoId == null) {
            val ids = if (accepted.repoId == null) {
                origin.repoId?.let { RepoIds(it, origin.ownerId.orEmpty()) }?.takeIf { it.owner.isNotEmpty() } ?: identity(repo)
            } else null
            accepted = accepted.copy(
                scriptSha = accepted.scriptSha ?: running?.script?.let(Snapshot::scriptHash),
                repoId = accepted.repoId ?: ids?.repo,
                ownerId = accepted.ownerId ?: ids?.owner,
            )
            Extensions.update { r -> r.find(id)?.let { r.put(it.copy(accepted = accepted)) } ?: r }
        }
        val next = Snapshot.of(m, f.origin?.repo, f.pkg.script, f.origin)
        val code = CodeDiff.of(running?.let { mapOf(it.manifest.main to it.script) }.orEmpty(), mapOf(m.main to f.pkg.script))
        val now = System.currentTimeMillis()
        val firstSeen = if (manual) null else if (e.seenSha == f.pkg.sha256 && e.seenAt > 0) e.seenAt else now
        val kept = KeptVersion(m.version, m.versionCode, f.pkg.sha256, f.origin)
        return when (val d = UpdateGate.decide(accepted, next, code, firstSeen, now)) {
            is UpdateGate.Decision.Block -> {
                Extensions.update { r -> r.find(id)?.let { r.put(it.copy(updateBlocked = d.reason, pendingUpdate = null)) } ?: r }
                File(Extensions.dir, "$id/staging.zip").delete()
                Extensions.log(id, "update from ${origin.repo} refused: repository changed owner (${d.reason})")
                Result.REPO_CHANGED
            }
            is UpdateGate.Decision.Wait -> {
                Extensions.update { r -> r.find(id)?.let { r.put(it.copy(updateBlocked = null, seenSha = f.pkg.sha256, seenAt = firstSeen ?: now)) } ?: r }
                Extensions.log(id, "${m.version} seen: applied by itself after 24 h")
                Result.WAITING
            }
            UpdateGate.Decision.Apply -> {
                val plan = updatePlan(m, e, accepted.toManifest()) ?: return Result.UP_TO_DATE
                Extensions.install(f.zip, f.pkg, Grants.replacing(m, plan.refused), e.source, origin = f.origin, accepted = false)
                val pinned = accepted.copy(scriptSha = next.scriptSha ?: accepted.scriptSha)
                Extensions.update { r ->
                    r.find(id)?.let { r.put(it.copy(accepted = pinned, pendingUpdate = null, updateBlocked = null, seenSha = null, seenAt = 0)) } ?: r
                }
                Extensions.log(id, "updated by itself to ${m.version}: it asks nothing new (${code.lines} lines changed)")
                Result.APPLIED
            }
            is UpdateGate.Decision.Ask -> {
                Extensions.writeBytesAtomically(File(Extensions.dir, "$id/staging.zip"), f.zip)
                Extensions.update { r ->
                    r.find(id)?.let { r.put(it.copy(updateBlocked = null, pendingUpdate = PendingUpdate(kept, d.changes, m.changelog))) } ?: r
                }
                Extensions.log(id, "${m.version} waits for your OK: ${d.changes.joinToString { "${it.kind.name.lowercase()} ${it.key}" }}")
                Result.NEEDS_OK
            }
        }
    }

    private fun updatePlan(m: Manifest, e: InstalledExtension, installed: Manifest?): InstallPlan.Update? =
        when (val plan = InstallPlan.of(m, e, installed)) {
            is InstallPlan.Update -> plan
            is InstallPlan.NotNewer -> if (m.versionCode == e.versionCode) {
                (InstallPlan.of(m, e.copy(versionCode = e.versionCode - 1), installed) as? InstallPlan.Update)?.copy(from = e)
            } else null
            is InstallPlan.Fresh -> null
        }

    private fun staged(id: String): ExtensionPackage? {
        val e = Extensions.registry.value.find(id) ?: return null
        val p = e.pendingUpdate ?: return null
        val bytes = runCatching { File(Extensions.dir, "$id/staging.zip").readBytes() }.getOrNull() ?: return null
        return runCatching { ExtensionPackage.read(bytes) }.getOrNull()?.takeIf { it.sha256 == p.kept.sha256 }
    }

    /** Accepts the staged update of [id] and installs it as the new accepted snapshot. */
    suspend fun accept(id: String) = withContext(Dispatchers.IO) {
        if (!accepting.add(id)) {
            AppLog.d("ext $id: update Accept ignored: already running")
            return@withContext
        }
        try {
            val e = Extensions.registry.value.find(id) ?: run {
                AppLog.d("ext $id: update Accept: not installed")
                return@withContext
            }
            val wanted = e.pendingUpdate?.kept?.version
            e.updateBlocked?.let {
                Extensions.log(id, "update to $wanted not accepted: the repository changed owner ($it)")
                throw ExtensionException("update refused: the repository changed owner")
            }
            val p = staged(id) ?: run {
                Extensions.update { r -> r.find(id)?.let { r.put(it.copy(pendingUpdate = null)) } ?: r }
                Extensions.log(id, "update to $wanted not accepted: the staged package is missing or changed")
                throw ExtensionException("the update is no longer on the phone: check again")
            }
            val accepted = e.accepted?.toManifest() ?: Extensions.manifest(id)
            val plan = updatePlan(p.manifest, e, accepted) ?: run {
                Extensions.update { r -> r.find(id)?.let { r.put(it.copy(pendingUpdate = null)) } ?: r }
                File(Extensions.dir, "$id/staging.zip").delete()
                Extensions.log(id, "update to ${p.manifest.version} (${p.manifest.versionCode}) not accepted: not newer than ${e.version} (${e.versionCode})")
                throw ExtensionException("this version is not newer than the one installed: check again")
            }
            val grant = Grants.replacing(p.manifest, plan.refused)
            val zip = File(Extensions.dir, "$id/staging.zip").readBytes()
            try {
                Extensions.install(
                    zip, p, grant, e.source,
                    clashes = Extensions.clashes(p.manifest),
                    origin = e.pendingUpdate?.kept?.origin,
                    accepted = true,
                )
            } catch (c: CancellationException) {
                throw c
            } catch (ex: Exception) {
                Extensions.log(id, "update to ${p.manifest.version} accepted but failed: ${ex.message ?: ex}")
                throw ex
            }
            Extensions.update { r -> r.find(id)?.let { r.put(it.copy(pendingUpdate = null)) } ?: r }
            Extensions.log(id, "update to ${p.manifest.version} accepted and installed")
        } finally {
            accepting.remove(id)
        }
    }

    /** "Keep current": drops the staged version and declines it until a newer version arrives. */
    fun keepCurrent(id: String) {
        val e = Extensions.registry.value.find(id) ?: return
        File(Extensions.dir, "$id/staging.zip").delete()
        Extensions.update { r ->
            r.find(id)?.let {
                r.put(
                    it.copy(
                        pendingUpdate = null,
                        declinedVersionCode = e.pendingUpdate?.kept?.versionCode ?: it.declinedVersionCode,
                        declinedSha = e.pendingUpdate?.kept?.sha256 ?: it.declinedSha,
                    ),
                )
            } ?: r
        }
        Extensions.log(id, "kept ${e.version}: ${e.pendingUpdate?.kept?.version} declined")
    }

    /** Reverts [id] to `previous.zip`, swapping the current package into `previous.zip`. */
    suspend fun revert(id: String) = withContext(Dispatchers.IO) {
        val e = Extensions.registry.value.find(id) ?: return@withContext
        val prev = e.previous ?: throw ExtensionException("no previous version on the phone")
        val folder = File(Extensions.dir, id)
        val bytes = runCatching { File(folder, "previous.zip").readBytes() }
            .getOrElse { throw ExtensionException("the previous version is missing") }
        val p = ExtensionPackage.read(bytes)
        if (p.manifest.id != id) throw ExtensionException("the previous package belongs to another extension")
        BuiltinExtensions.verify(p)
        if (p.sha256 != prev.sha256) throw ExtensionException("the previous version changed on the phone")
        blocked(id, p.sha256)?.let { throw ExtensionException("blocked by Revera: ${it.reason.ifBlank { "no reason given" }}") }
        val refused = Extensions.manifest(id)?.let { Grants.refused(e, it) }.orEmpty()
        Extensions.stop(id)
        val current = File(folder, "package.zip").readBytes()
        Extensions.writeBytesAtomically(File(folder, "package.zip"), bytes)
        Extensions.writeBytesAtomically(File(folder, "previous.zip"), current)
        Extensions.packages[id] = p
        val now = e.copy(
            version = prev.version,
            versionCode = prev.versionCode,
            sha256 = prev.sha256,
            origin = prev.origin ?: e.origin,
            granted = Grants.replacing(p.manifest, refused),
            previous = KeptVersion(e.version, e.versionCode, e.sha256, e.origin),
            declinedVersionCode = maxOf(e.declinedVersionCode, e.versionCode),
        )
        Extensions.update { it.put(now) }
        Extensions.log(id, "reverted ${e.version} → ${prev.version}")
        Extensions.start(now)
    }

    // ── Kill switch ──

    private val blocksFile get() = File(Extensions.dir, "cache/blocked.json")

    /** Loads the last cached blocklist at launch before the network answers. */
    fun readCachedBlocks() {
        runCatching { _blocks.value = BlockList.parse(blocksFile.readText()) }
    }

    /** Refreshes `blocked.json` (daily or when [force]) and disables matching extensions. */
    suspend fun refreshBlocks(force: Boolean = false) = withContext(Dispatchers.IO) {
        val f = blocksFile
        if (force || !f.isFile || System.currentTimeMillis() - f.lastModified() > DAY_MS) {
            val a = get(GitHub.BLOCKED_URL, MAX_TEXT)
            if (a.status != 404 && a.status !in 200..299) throw ExtensionException("GitHub answered ${a.status}")
            val text = a.body?.decodeToString().orEmpty()
            _blocks.value = BlockList.of(a.status, text)
            writeAtomically(f, if (a.status == 404) "{}" else text)
        }
        Extensions.registry.value.extensions.forEach { e ->
            blocked(e.id, e.sha256)?.let { b ->
                if (e.enabled) Extensions.disable(e.id, "blocked by Revera: ${b.reason.ifBlank { "no reason given" }}")
            }
        }
    }
}
