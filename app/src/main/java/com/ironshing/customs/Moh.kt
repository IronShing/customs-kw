package com.ironshing.customs

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * MOH Kuwait drug-registration agent portal (q8dr.moh.gov.kw/AgentReg), the "invoice dashboard".
 * Login is username + password → JWT in `description`; the dashboard is one POST with that bearer token.
 * Endpoints and field names come from the portal's own login page and js/invoicedashboard.js.
 */
object Moh {
    private const val BASE = "https://q8dr.moh.gov.kw/AgentReg"
    const val DASHBOARD = "$BASE/invoicedashboard"
    const val LOGIN_PAGE = "$BASE/login"

    /** statusId 80 = "Closed" (seen with result "First Release"). */
    const val STATUS_CLOSED = "80"
    /** statusId 10 = the portal makes the Details button blink (agent action needed). */
    const val STATUS_ACTION = "10"
    /** fileStatusId 3 = the portal asks for a re-upload of the invoice files. */
    const val FILE_REUPLOAD = "3"

    data class Inv(
        val invId: String,
        val refNo: String,
        val desc: String,
        val origin: String,
        val items: String,
        val invoiceNo: String,
        val submitted: String,
        val statusId: String,
        val status: String,
        val result: String,
        val fileStatusId: String,
    ) {
        val closed get() = statusId == STATUS_CLOSED || status.equals("Closed", ignoreCase = true)
        val needsAction get() = statusId == STATUS_ACTION
        val needsUpload get() = fileStatusId == FILE_REUPLOAD
        /** Key for change detection: anything the agent would care about. */
        val state get() = listOf(statusId, status, result, fileStatusId).joinToString("|")
    }

    class LoginError(msg: String) : Exception(msg)

    fun login(user: String, password: String): String {
        val o = JSONObject(post("$BASE/Login?method=login", JSONObject().put("usrId", user).put("usrCd", password).toString()))
        if (o.optString("code") != "0") {
            val d = o.optString("description").ifBlank { "code ${o.optString("code")}" }
            throw LoginError(if (d == "norecords") "MOH login: wrong username or password" else "MOH login: $d")
        }
        val first = o.optJSONArray("elements")?.optJSONObject(0)
        if (first != null && first.optString("status") == "N") throw LoginError("MOH login: account not active")
        return o.optString("description").ifBlank { throw LoginError("MOH login: no token returned") }
    }

    fun dashboard(token: String): List<Inv> {
        val o = JSONObject(post("$BASE/Invoice?method=getOnlineInvDashboard", null, token))
        val a = o.optJSONArray("elements") ?: JSONArray()
        return (0 until a.length()).map { parse(a.getJSONObject(it)) }
    }

    fun fetch(user: String, password: String): List<Inv> = dashboard(login(user, password))

    fun parse(e: JSONObject): Inv {
        fun s(k: String) = e.opt(k)?.takeIf { it != JSONObject.NULL }?.toString()?.trim() ?: ""
        return Inv(
            invId = s("invId"), refNo = s("invRefNo").ifEmpty { s("invId") }, desc = s("invoiceDesc"),
            origin = s("originDesc"), items = s("noOfItems"), invoiceNo = s("invoiceNo"),
            submitted = s("submissionDate"), statusId = s("statusId"), status = s("statusDesc"),
            result = s("result"), fileStatusId = s("fileStatusId"),
        )
    }

    fun encode(inv: Inv): JSONObject = JSONObject().apply {
        put("invId", inv.invId); put("invRefNo", inv.refNo); put("invoiceDesc", inv.desc); put("originDesc", inv.origin)
        put("noOfItems", inv.items); put("invoiceNo", inv.invoiceNo); put("submissionDate", inv.submitted)
        put("statusId", inv.statusId); put("statusDesc", inv.status); put("result", inv.result); put("fileStatusId", inv.fileStatusId)
    }

    private fun post(url: String, body: String?, token: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json, text/plain, */*")
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0 Mobile Safari/537.36")
            c.setRequestProperty("Origin", "https://q8dr.moh.gov.kw")
            c.setRequestProperty("Referer", DASHBOARD)
            token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            c.outputStream.use { it.write((body ?: "").toByteArray()) }
            val code = c.responseCode
            if (code == 401) throw LoginError("MOH: session refused (401)")
            if (code !in 200..299) throw Exception("MOH: HTTP $code")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }
}
