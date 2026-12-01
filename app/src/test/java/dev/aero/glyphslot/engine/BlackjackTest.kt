package dev.aero.glyphslot.engine

import dev.aero.glyphslot.engine.Blackjack.CLEAR
import dev.aero.glyphslot.engine.Blackjack.DEAL
import dev.aero.glyphslot.engine.Blackjack.DECIDE
import dev.aero.glyphslot.engine.Blackjack.DIP
import dev.aero.glyphslot.engine.Blackjack.FLIP
import dev.aero.glyphslot.engine.Blackjack.HOLD
import dev.aero.glyphslot.engine.Blackjack.REVEAL_AFTER
import dev.aero.glyphslot.engine.Blackjack.RISE
import dev.aero.glyphslot.engine.Blackjack.SETTLE
import dev.aero.glyphslot.render.BlackjackRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BlackjackTest {

    /** Un hasard qui sort toujours les mêmes rangs, dans l'ordre. */
    private fun ranks(vararg r: Int) = object : Random() {
        var k = 0
        override fun nextBits(bitCount: Int): Int = error("non utilisé")
        override fun nextInt(until: Int): Int = r[k++ % r.size] - 1
    }

    private val turn = CLEAR + 4 * DEAL

    @Test
    fun `totaux - l as compte 11 tant que la main ne saute pas`() {
        assertEquals(Blackjack.Total(17, true), Blackjack.total(listOf(1, 6)))
        assertEquals(Blackjack.Total(17, false), Blackjack.total(listOf(1, 6, 13)))
        assertEquals(Blackjack.Total(12, true), Blackjack.total(listOf(1, 1)))
        assertEquals(Blackjack.Total(21, true), Blackjack.total(listOf(1, 1, 9)))
        assertTrue(Blackjack.isNatural(listOf(1, 12)))
        assertFalse(Blackjack.isNatural(listOf(1, 5, 5)))
    }

    @Test
    fun `verdicts`() {
        fun j(p: List<Int>, d: List<Int>) = Blackjack.judge(p, d)
        assertEquals(Blackjack.Outcome.WIN, j(listOf(10, 9), listOf(10, 8)).outcome)
        assertEquals(Blackjack.Reason.BUST, j(listOf(10, 9, 5), listOf(10, 8)).reason)
        // sauté, c'est perdu — même si le croupier aurait sauté lui aussi
        assertEquals(Blackjack.Outcome.LOSE, j(listOf(10, 9, 5), listOf(10, 6, 10)).outcome)
        assertEquals(Blackjack.Reason.DEALER_BUST, j(listOf(10, 7), listOf(10, 6, 10)).reason)
        assertEquals(Blackjack.Reason.BOTH_NATURAL, j(listOf(1, 13), listOf(10, 1)).reason)
        assertEquals(Blackjack.Outcome.BLACKJACK, j(listOf(1, 13), listOf(10, 5, 6)).outcome)
        assertEquals(Blackjack.Reason.DEALER_NATURAL, j(listOf(10, 5, 6), listOf(1, 10)).reason)
        assertEquals(Blackjack.Outcome.PUSH, j(listOf(10, 8), listOf(9, 9)).outcome)
    }

    @Test
    fun `sans secousse le joueur reste a l echeance, et la table revient au repos`() {
        val t = BlackjackEngine(ranks(7))
        assertTrue(t.update(0.0) is BlackjackEngine.View.Logo)
        t.shake(0.0, intArrayOf(10, 9, 6, 8)) // joueur 16, croupier 17

        // la carte « 21 » s'éteint d'abord
        val fading = t.update(0.1)
        assertTrue(fading is BlackjackEngine.View.Logo)
        assertEquals(1 - 0.1 / CLEAR, fading.level, 1e-9)

        assertEquals(BlackjackEngine.Phase.DEAL, t.phase(turn - 0.01))
        assertEquals(BlackjackEngine.Phase.PLAYER, t.phase(turn + 0.01))
        val v = t.update(turn + 1.5) as BlackjackEngine.View.Table
        assertEquals(1 - 1.5 / DECIDE, v.timer!!, 1e-9)
        assertFalse(t.canSwitch(turn + 1))

        val dealt = t.drainEvents().filterIsInstance<BlackjackEngine.Event.Dealt>()
        assertEquals(4, dealt.size)
        assertEquals(1, dealt.count { it.hidden })

        assertEquals(BlackjackEngine.Phase.DEALER, t.phase(turn + DECIDE + 0.01))
        val r = t.current!!
        // le croupier part de l'échéance, pas de l'image qui l'a constatée
        assertEquals(turn + DECIDE, r.doneAt, 1e-9)
        assertEquals(2, r.dealer.size) // 17 : il ne tire pas
        assertEquals(turn + DECIDE + REVEAL_AFTER + FLIP + SETTLE, r.outcomeAt, 1e-9)

        t.update(r.outcomeAt + 0.01)
        val end = t.drainEvents()
        assertTrue(end[0] is BlackjackEngine.Event.Stood)
        assertTrue(end[1] is BlackjackEngine.Event.Revealed)
        assertTrue(end[2] is BlackjackEngine.Event.Finished)
        assertTrue(t.canSwitch(r.outcomeAt + 0.01))

        val back = t.update(r.outcomeAt + HOLD + DIP / 2)
        assertTrue(back is BlackjackEngine.View.Table)
        assertEquals(0.5, back.level, 1e-9)
        assertTrue(t.update(r.outcomeAt + HOLD + DIP + RISE / 2) is BlackjackEngine.View.Logo)
        assertEquals(BlackjackEngine.View.Logo(1.0), t.update(r.outcomeAt + HOLD + DIP + RISE + 0.01))
        assertEquals(BlackjackEngine.Phase.IDLE, t.phase(r.outcomeAt + HOLD + DIP + RISE + 0.02))
    }

    @Test
    fun `tirer - saute, le croupier ne joue pas, on redonne des le verdict`() {
        val t = BlackjackEngine(ranks(13))
        t.shake(0.0, intArrayOf(10, 9, 6, 8)) // 16
        assertFalse(t.shake(turn - 0.1)) // pendant la donne
        assertTrue(t.shake(turn + 1))
        val r = t.current!!
        assertEquals(3, r.player.size)
        assertEquals(Blackjack.Reason.BUST, r.verdict?.reason)
        assertEquals(2, r.dealer.size)
        assertFalse(t.shake(turn + 1.1)) // la carte cachée se retourne
        assertTrue(t.shake(r.outcomeAt + 0.01))
    }

    @Test
    fun `tirer relance le temps, 21 s arrete seul`() {
        val t = BlackjackEngine(ranks(2))
        t.shake(0.0, intArrayOf(5, 9, 6, 8)) // 11
        t.shake(turn + 2.5) // 13
        assertEquals(turn + 2.5 + DECIDE, t.current!!.deadline, 1e-9)
        assertEquals(BlackjackEngine.Phase.PLAYER, t.phase(turn + DECIDE + 0.5))

        val t2 = BlackjackEngine(ranks(10))
        t2.shake(0.0, intArrayOf(5, 9, 6, 8)) // 11
        t2.shake(turn + 0.5) // 21
        assertEquals(turn + 0.5, t2.current!!.doneAt, 1e-9)
        assertEquals(BlackjackEngine.Phase.DEALER, t2.phase(turn + 0.6))
    }

    @Test
    fun `blackjack d un cote ou de l autre - pas de tour du joueur`() {
        val t = BlackjackEngine(ranks(5))
        t.shake(0.0, intArrayOf(1, 9, 13, 7))
        assertEquals(BlackjackEngine.Phase.DEALER, t.phase(turn + 0.01))
        assertEquals(Blackjack.Outcome.BLACKJACK, t.current!!.verdict?.outcome)

        val t2 = BlackjackEngine(ranks(5))
        t2.shake(0.0, intArrayOf(5, 1, 6, 12))
        assertEquals(Blackjack.Reason.DEALER_NATURAL, t2.current!!.verdict?.reason)
        assertEquals(BlackjackEngine.Phase.DEALER, t2.phase(turn + 0.01))
    }

    @Test
    fun `redonne pendant le retour - l ancienne main s eteint depuis son niveau`() {
        val t = BlackjackEngine(ranks(5))
        t.shake(0.0, intArrayOf(1, 9, 13, 7))
        val r = t.current!!
        val at = r.outcomeAt + HOLD + DIP / 2
        t.update(at - 0.01)
        assertTrue(t.shake(at))
        val v = t.update(at) as BlackjackEngine.View.Table
        assertTrue(v.round === r)
        assertEquals(0.5, v.level, 1e-9)
        val nv = t.update(at + CLEAR * 0.5 + 0.001) as BlackjackEngine.View.Table
        assertNotSame(r, nv.round)
    }

    @Test
    fun `statistiques plausibles en jouant comme le croupier`() {
        val t = BlackjackEngine(Random(42))
        val tally = IntArray(4)
        var now = 0.0
        val n = 50_000
        repeat(n) {
            t.shake(now)
            val r = t.current!!
            now = r.turnAt + 0.1
            while (t.phase(now) == BlackjackEngine.Phase.PLAYER &&
                Blackjack.total(r.player.map { it.rank }).value < 17
            ) {
                t.shake(now)
                now += 0.5
            }
            now = maxOf(now, r.deadline) + 0.01
            t.phase(now)
            now = r.outcomeAt + 0.01
            t.update(now)
            tally[r.verdict!!.outcome.ordinal]++
        }
        // blackjack ≈ 4,5 % (2 · 4/13 · 1/13, moins les doubles), perdues ≈ 49 %
        val bj = tally[Blackjack.Outcome.BLACKJACK.ordinal].toDouble() / n
        val lose = tally[Blackjack.Outcome.LOSE.ordinal].toDouble() / n
        assertTrue("blackjack $bj", bj in 0.040..0.051)
        assertTrue("perdues $lose", lose in 0.46..0.52)
    }

    @Test
    fun `table - l appui long fait defiler les trois jeux, pas en pleine main`() {
        // 2, 3, 4 en boucle : la machine à sous en tire trois à sa création, la
        // donne ne fait pas de blackjack, et le joueur a un tour
        val table = Table(ranks(2, 3, 4), initial = Game.ROULETTE)
        assertTrue(table.switch(0.0))
        assertEquals(Game.BLACKJACK, table.game)
        assertTrue(table.launch(1.0)) // donne
        val turnAt = table.blackjack.current!!.turnAt
        // tour du joueur : la secousse tire, l'appui long est refusé
        assertTrue(table.canLaunch(turnAt + 0.1))
        assertFalse(table.canSwitch(turnAt + 0.1))
        assertFalse(table.switch(turnAt + 0.1))
        val r = table.blackjack.current!!
        table.blackjack.update(turnAt + DECIDE + 0.01)
        val done = maxOf(r.outcomeAt, turnAt) + 20
        assertTrue(table.switch(done))
        assertEquals(Game.SLOT, table.game)
    }

    /* --- rendu --------------------------------------------------------- */

    private fun row(px: IntArray, y: Int) = (0 until Reels.SIZE).map { px[y * Reels.SIZE + it] }

    @Test
    fun `deux colonnes entre les cartes, 10 sur cinq colonnes`() {
        val t = BlackjackEngine(ranks(7))
        t.shake(0.0, intArrayOf(10, 9, 4, 8)) // joueur 10 4
        val px = BlackjackRenderer().render(t.update(turn + 0.5))
        // rangée du haut des cartes du joueur : le 10, deux blancs, le 4
        val top = row(px, Reels.CENTER + BlackjackRenderer.PLAYER_DY).map { if (it > 200) '1' else '.' }
        assertEquals("........1.111..1.1.......", top.joinToString(""))
    }

    @Test
    fun `BUST s allume au centre, sans les cartes`() {
        val t = BlackjackEngine(ranks(10))
        t.shake(0.0, intArrayOf(10, 6, 5, 10)) // 15
        val tb = turn + 1
        t.shake(tb) // 25
        val r = BlackjackRenderer()
        val y = Reels.CENTER + BlackjackRenderer.PLAYER_DY
        // texte plein : BUST, 15 colonnes centrées, et rien d'autre sur la rangée
        val full = row(r.render(t.update(tb + 1.3)), y).map { if (it > 200) '1' else if (it > 0) '?' else '.' }
        assertEquals(".....11..1.1..11.111.....", full.joinToString(""))
    }

    @Test
    fun `repos - carte en contour et 21`() {
        val px = BlackjackRenderer().render(BlackjackEngine.View.Logo(1.0))
        val lit = px.count { it > 0 }
        val digits = "21".sumOf { c -> dev.aero.glyphslot.render.Sprites.DIGITS.getValue(c).sumOf { r -> r.count { it == '1' } } }
        // contour 15 × 19 moins ses quatre coins
        assertEquals(digits + 2 * 15 + 2 * 19 - 4 - 4, lit)
    }
}
