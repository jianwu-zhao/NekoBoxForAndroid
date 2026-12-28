package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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

    class Instance(val box: BoxInstance, val tags: Map<Long, String>)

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

    /**
     * Test all eligible profiles. If the shared config fails to build (a bad or
     * unsupported outbound), bisect until the offending profile is isolated, so
     * the rest of the group keeps the fast path. A single bad profile falls back
     * to the classic per-profile test and its error is recorded.
     */
    suspend fun runAll(
        profiles: List<ProxyEntity>,
        link: String,
        timeout: Int,
        concurrency: Int,
        onResult: (ProxyEntity, Int, Throwable?) -> Unit
    ) = coroutineScope {
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))

        suspend fun runGroup(group: List<ProxyEntity>) {
            if (group.isEmpty()) return
            val instance = try {
                create(group)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (group.size == 1) {
                    val profile = group[0]
                    Logs.w("batch url-test: cannot build shared config for ${profile.displayName()}", e)
                    // single bad profile: fall back to per-profile test so it is still tested
                    try {
                        val result = TestInstance(profile, link, timeout).doTest()
                        runCatching { onResult(profile, result, null) }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ce: Exception) {
                        runCatching { onResult(profile, 0, ce) }
                    }
                    return
                }
                val mid = group.size / 2
                Logs.w("batch url-test: split ${group.size} -> $mid + ${group.size - mid}: ${e.message}")
                coroutineScope {
                    launch { runGroup(group.subList(0, mid)) }
                    launch { runGroup(group.subList(mid, group.size)) }
                }
                return
            }
            try {
                val tags = instance.tags
                coroutineScope {
                    for (profile in group) {
                        launch(Dispatchers.IO) {
                            semaphore.withPermit {
                                val latency = try {
                                    val tag = tags[profile.id]
                                        ?: throw IllegalStateException("No outbound tag for profile ${profile.id}")
                                    Libcore.urlTestOutbound(instance.box, tag, link, timeout)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    runCatching { onResult(profile, 0, e) }
                                    return@withPermit
                                }
                                runCatching { onResult(profile, latency, null) }
                            }
                        }
                    }
                }
            } finally {
                runCatching { instance.box.close() }
            }
        }

        runGroup(profiles)
    }
}
