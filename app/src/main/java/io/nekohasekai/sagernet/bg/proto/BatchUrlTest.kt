package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.ktx.Logs
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import libcore.BoxInstance
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
import moe.matsuri.nb4a.proxy.config.ConfigBean

/**
 * Batch url-test: put all eligible profiles into a single sing-box instance as
 * separate outbounds and test them concurrently by outbound tag.
 */
object BatchUrlTest {

    private const val RETEST_LIMIT = 32

    class Instance(val box: BoxInstance, val tags: Map<Long, String>)

    class Result(val latency: Int, val error: Throwable?)

    class Session {
        @Volatile
        var batchStarted = false
        val splitCount = AtomicInteger()
        val fallbackCount = AtomicInteger()
        val retried = AtomicInteger()
        val recovered = AtomicInteger()
        val batchFailures = AtomicInteger()
    }

    fun isEligible(profile: ProxyEntity): Boolean {
        val visited = HashSet<Long>()
        fun check(p: ProxyEntity): Boolean {
            if (!visited.add(p.id)) return true
            val bean = try {
                p.requireBean()
            } catch (_: Exception) {
                return false
            }
            // full config bean cannot be embedded into a shared box
            if (bean is ConfigBean && (bean.type ?: 0) == 0) return false
            // root custom config would be merged into the shared config and affect all nodes
            if (!bean.customConfigJson.isNullOrBlank()) return false
            if (p.needExternal()) return false
            if (bean is ChainBean) {
                val childIds = bean.proxies ?: return false
                for (proxyId in childIds) {
                    val child = SagerDatabase.proxyDao.getById(proxyId) ?: return false
                    if (!check(child)) return false
                }
            }
            val group = SagerDatabase.groupDao.getById(p.groupId)
            if (group != null) {
                for (id in longArrayOf(group.frontProxy, group.landingProxy)) {
                    if (id > 0) {
                        val hop = SagerDatabase.proxyDao.getById(id) ?: return false
                        if (!check(hop)) return false
                    }
                }
            }
            return true
        }
        return check(profile)
    }

    fun create(profiles: List<ProxyEntity>): Instance {
        val config = buildConfig(profiles.first(), true, extraTestProfiles = profiles.drop(1))
        val box = Libcore.newSingBoxInstance(config.config, LocalResolverImpl)
        try {
            box.start()
        } catch (e: Exception) {
            runCatching { box.close() }
            throw e
        }
        return Instance(box, config.profileTagMap)
    }

    private suspend fun testBatch(
        profiles: List<ProxyEntity>,
        link: String,
        timeout: Int,
        semaphore: Semaphore,
        session: Session,
        emit: ((ProxyEntity, Result) -> Unit)? = null
    ): List<Pair<ProxyEntity, Result>> = coroutineScope {
        if (profiles.isEmpty()) return@coroutineScope emptyList<Pair<ProxyEntity, Result>>()
        val instance = try {
            create(profiles)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.batchFailures.incrementAndGet()
            if (profiles.size == 1) {
                session.fallbackCount.incrementAndGet()
                val profile = profiles[0]
                Logs.w("batch url-test: fallback ${profile.displayName()}", e)
                val result = try {
                    Result(TestInstance(profile, link, timeout).doTest(), null)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ce: Exception) {
                    Result(0, ce)
                }
                emit?.invoke(profile, result)
                return@coroutineScope listOf(profile to result)
            }
            val mid = profiles.size / 2
            session.splitCount.incrementAndGet()
            Logs.w("batch url-test: split ${profiles.size} -> $mid + ${profiles.size - mid}: ${e.message}")
            val left = testBatch(profiles.subList(0, mid), link, timeout, semaphore, session, emit)
            val right = testBatch(profiles.subList(mid, profiles.size), link, timeout, semaphore, session, emit)
            return@coroutineScope left + right
        }
        try {
            session.batchStarted = true
            val tags = instance.tags
            val results = profiles.map { profile ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val result = try {
                            val tag = tags[profile.id]
                                ?: throw IllegalStateException("No outbound tag for profile ${profile.id}")
                            val latency = Libcore.urlTestOutbound(instance.box, tag, link, timeout)
                            Result(latency, null)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result(0, e)
                        }
                        emit?.invoke(profile, result)
                        profile to result
                    }
                }
            }.awaitAll()
            results
        } finally {
            runCatching { instance.box.close() }
        }
    }

    /**
     * First pass tests every eligible profile in a shared box (bisecting on bad
     * outbounds). Failures are retried as a smaller batch with a higher timeout
     * when the failure count is small; otherwise the group is likely full of
     * dead nodes and a retest would just waste time. Final results are emitted
     * once per profile; retests replace the first-pass error.
     */
    suspend fun runAll(
        profiles: List<ProxyEntity>,
        link: String,
        timeout: Int,
        concurrency: Int,
        session: Session,
        onResult: (ProxyEntity, Int, Throwable?) -> Unit
    ) = coroutineScope {
        if (profiles.isEmpty()) return@coroutineScope
        session.batchStarted = true
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))

        val first = testBatch(profiles, link, timeout, semaphore, session) { profile, result ->
            runCatching { onResult(profile, result.latency, result.error) }
        }

        val timeoutLike = first.filter { (profile, result) ->
            val msg = result.error?.message?.lowercase() ?: ""
            result.error != null && (msg.contains("timeout") || msg.contains("deadline"))
        }.map { it.first.id }.toSet()
        val retestProfiles = profiles.filter { it.id in timeoutLike }.take(RETEST_LIMIT)
        if (retestProfiles.isNotEmpty()) {
            session.retried.set(retestProfiles.size)
            val retestTimeout = maxOf(timeout * 2, 3000).coerceAtMost(8000)
            Logs.w("batch url-test: retry ${retestProfiles.size} slow/failed profiles with ${retestTimeout}ms")
            testBatch(retestProfiles, link, retestTimeout, semaphore, session) { profile, result ->
                if (result.error == null) session.recovered.incrementAndGet()
                runCatching { onResult(profile, result.latency, result.error) }
            }
        }
    }
}
