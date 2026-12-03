package com.ironshing.customs

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MohTest {
    // Shape copied from a real getOnlineInvDashboard element (values made up).
    private fun row(ref: String, statusId: Int, status: String, result: String = "", file: Int = 1) = JSONObject(
        """{"agentId":1,"fileStatusId":$file,"invId":42,"invRefNo":"$ref","invoiceDesc":"Samples","invoiceNo":"123",
           "invoiceType":5,"noOfItems":1,"originDesc":"China","result":"$result","statusDesc":"$status","statusId":$statusId,
           "submissionDate":"26/11/2026","mah":null}"""
    )

    @Test fun parsesNumbersAndNulls() {
        val i = Moh.parse(row("INV1", 80, "Closed", "First Release"))
        assertEquals("INV1", i.refNo); assertEquals("80", i.statusId); assertEquals("1", i.items)
        assertTrue(i.closed)
        assertEquals(i, Moh.parse(Moh.encode(i)))
    }

    @Test fun mergeFlagsNewChangedAndAction() {
        val a = Moh.parse(row("INV1", 20, "Under Review"))
        val (first, ch1) = Checker.mergeMoh(emptyList(), listOf(a), 1)
        assertEquals(Checker.MohKind.NEW, ch1.single().kind)

        val (_, same) = Checker.mergeMoh(first, listOf(a), 2)
        assertTrue(same.isEmpty())

        val upload = Moh.parse(row("INV1", 20, "Under Review", file = 3))
        val (second, ch2) = Checker.mergeMoh(first, listOf(upload), 3)
        assertEquals(Checker.MohKind.ACTION, ch2.single().kind)
        assertEquals(1L, second.single().firstSeen)

        val closed = Moh.parse(row("INV1", 80, "Closed", "First Release"))
        assertEquals(Checker.MohKind.CHANGED, Checker.mergeMoh(second, listOf(closed), 4).second.single().kind)

        // An invoice that drops off the dashboard is kept.
        assertEquals(1, Checker.mergeMoh(second, emptyList(), 5).first.size)
    }
}
