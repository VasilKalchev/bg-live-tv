package io.github.vasilkalchev.bglivetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FreshPassTest {
    private fun pass(exp: Int) = "hdntl=exp=$exp~acl=*~data=hdntl~hmac=ab$exp"
    private fun query(n: Int, exp: Int) = "https://cdn.btv.bg/ssai/btv/stream1_$n.ts?${pass(exp)}&x=1"
    private fun path(n: Int, exp: Int) = "https://cdn.btv.bg/${pass(exp)}/ssai/btv/stream1_$n.ts"
    private val ad = "https://dai.google.com/linear/0.ts?${pass(999)}"

    @Test fun findsTheNewestPassOfTheProgramme() {
        assertEquals(pass(300), FreshPass.newestPass(listOf(query(1, 100), path(2, 300), query(3, 200), ad)))
        assertNull(FreshPass.newestPass(listOf(ad, "https://cdn.btv.bg/a.ts")))
    }

    @Test fun renewsAnOlderPassAndNothingElse() {
        assertEquals(query(1, 300), FreshPass.renew(query(1, 100), pass(300)))
        assertEquals(path(1, 300), FreshPass.renew(path(1, 100), pass(300)))
        assertEquals(query(1, 400), FreshPass.renew(query(1, 400), pass(300)))
        assertEquals(ad, FreshPass.renew(ad, pass(1000)))
        assertEquals(query(1, 100), FreshPass.renew(query(1, 100), null))
    }
}
