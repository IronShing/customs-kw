package com.ironshing.customs

import android.content.Context

/**
 * Fetches every declaration for the saved commercial registration numbers and merges it into the store,
 * then (when a login is saved) the MOH agent-portal invoice dashboard.
 */
object Checker {
    enum class Kind { NEW, CHANGED, RELEASED }
    data class Change(val dec: Dec, val kind: Kind)
    enum class MohKind { NEW, CHANGED, ACTION }
    data class MohChange(val inv: MohInv, val kind: MohKind)
    data class Outcome(
        val decs: List<Dec>, val changes: List<Change>, val error: String?,
        val moh: List<MohInv> = emptyList(), val mohChanges: List<MohChange> = emptyList(), val mohError: String? = null,
    )

    private val lock = Any()

    fun run(c: Context): Outcome = synchronized(lock) {
        val old = Store.load(c)
        val found = linkedMapOf<String, Pair<Epa.Row, String>>()
        val en = mutableMapOf<String, Epa.Row>()
        val ar = Epa.Session()
        val eng = Epa.Session(english = true)
        var error: String? = null
        for (cr in Store.crs(c)) {
            try {
                ar.search(cr = cr).forEach { found[it.number] = it to cr }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                continue
            }
            runCatching { eng.search(cr = cr) }.getOrNull()?.forEach { en[it.number] = it }
        }
        // A pending declaration the commercial-registration list no longer shows is looked up by its own number.
        if (error == null) {
            for (d in old) {
                if (d.released || d.row.number in found) continue
                runCatching { ar.search(dec = d.row.number) }.getOrNull()
                    ?.firstOrNull { it.number == d.row.number }?.let { found[it.number] = it to d.cr }
                runCatching { eng.search(dec = d.row.number) }.getOrNull()
                    ?.firstOrNull { it.number == d.row.number }?.let { en[it.number] = it }
            }
        }
        val now = System.currentTimeMillis()
        val (decs, changes) = merge(old, found.values.toList(), en, now)
        Store.save(c, decs)
        Store.setResult(c, now, error)
        val (moh, mohChanges, mohError) = runMoh(c, now)
        Outcome(decs, changes, error, moh, mohChanges, mohError)
    }

    private fun runMoh(c: Context, now: Long): Triple<List<MohInv>, List<MohChange>, String?> {
        val old = Store.loadMoh(c)
        if (!Store.hasMoh(c)) return Triple(old, emptyList(), null)
        return try {
            val (invs, changes) = mergeMoh(old, Moh.fetch(Store.mohUser(c), Store.mohPassword(c)), now)
            Store.saveMoh(c, invs)
            Store.setMohError(c, null)
            Triple(invs, changes, null)
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            Store.setMohError(c, msg)
            Triple(old, emptyList(), msg)
        }
    }

    /** Invoices the dashboard no longer lists are kept (as last seen) so finished ones stay in the history. */
    fun mergeMoh(old: List<MohInv>, found: List<Moh.Inv>, now: Long): Pair<List<MohInv>, List<MohChange>> {
        val byRef = old.associateByTo(linkedMapOf()) { it.inv.refNo }
        val changes = mutableListOf<MohChange>()
        for (inv in found) {
            val prev = byRef[inv.refNo]
            val m = MohInv(inv, prev?.firstSeen ?: now, now)
            byRef[inv.refNo] = m
            val nowAction = inv.needsAction || inv.needsUpload
            when {
                prev == null -> changes += MohChange(m, if (nowAction) MohKind.ACTION else MohKind.NEW)
                prev.inv.state == inv.state -> {}
                nowAction && !(prev.inv.needsAction || prev.inv.needsUpload) -> changes += MohChange(m, MohKind.ACTION)
                else -> changes += MohChange(m, MohKind.CHANGED)
            }
        }
        return byRef.values.toList() to changes
    }

    fun merge(old: List<Dec>, found: List<Pair<Epa.Row, String>>, en: Map<String, Epa.Row>, now: Long): Pair<List<Dec>, List<Change>> {
        val byNumber = old.associateByTo(linkedMapOf()) { it.row.number }
        val changes = mutableListOf<Change>()
        for ((row, cr) in found) {
            val prev = byNumber[row.number]
            val e = en[row.number]
            val same = prev != null && prev.row.status == row.status && prev.row.lab == row.lab
            val released = Store.isReleased(row.status)
            val dec = Dec(
                row = row, cr = cr,
                statusEn = e?.status ?: prev?.statusEn?.takeIf { same },
                sectionEn = e?.section ?: prev?.sectionEn,
                labEn = e?.lab ?: prev?.labEn?.takeIf { same },
                firstSeen = prev?.firstSeen ?: now,
                checked = now,
                releasedAt = if (released) prev?.releasedAt?.takeIf { it > 0 } ?: now else 0,
            )
            byNumber[row.number] = dec
            when {
                prev == null -> changes += Change(dec, Kind.NEW)
                released && !prev.released -> changes += Change(dec, Kind.RELEASED)
                !same -> changes += Change(dec, Kind.CHANGED)
            }
        }
        return byNumber.values.toList() to changes
    }
}
