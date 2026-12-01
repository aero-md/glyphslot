package dev.aero.glyphslot.engine

import dev.aero.glyphslot.engine.Blackjack.CLEAR
import dev.aero.glyphslot.engine.Blackjack.DEAL
import dev.aero.glyphslot.engine.Blackjack.DECIDE
import dev.aero.glyphslot.engine.Blackjack.DIP
import dev.aero.glyphslot.engine.Blackjack.DRAW
import dev.aero.glyphslot.engine.Blackjack.FLIP
import dev.aero.glyphslot.engine.Blackjack.HOLD
import dev.aero.glyphslot.engine.Blackjack.REVEAL_AFTER
import dev.aero.glyphslot.engine.Blackjack.RISE
import dev.aero.glyphslot.engine.Blackjack.SETTLE
import kotlin.random.Random

/**
 * La table de blackjack. Machine à états pure, temps injecté (secondes,
 * monotone), hasard injecté — comme [RouletteEngine].
 *
 * ```
 * REPOS ──secousse──▶ DONNE ──▶ JOUEUR ──(sauté, 21, ou DECIDE s sans secousse)──▶ CROUPIER ──▶ VERDICT
 *   ▲                   │          ▲ │                                                            │
 *   │                   │          └─┘ secousse : une carte, le temps repart                       │
 *   │                   └──(blackjack d'un côté ou de l'autre)──────────────▶ CROUPIER             │
 *   └──────────────────────────────(HOLD s, puis retour)───────────────────────────────────────────┘
 * ```
 *
 * Comme la roulette, tout ce qui ne dépend pas du joueur est **tiré d'avance**
 * et posé sur une chronologie : la donne au moment de la secousse, la main du
 * croupier au moment où le joueur s'arrête. L'image ne fait que relire cette
 * chronologie à l'instant `now`.
 *
 * On redistribue **dès le verdict posé**, sans attendre la fin des effets —
 * la règle des deux autres jeux.
 *
 * Port de la classe `BlackjackTable` de `cards.ts` (glyph-portal).
 */
class BlackjackEngine(private val random: Random = Random.Default) {

    enum class Phase { IDLE, DEAL, PLAYER, DEALER, RESULT }

    /** Une carte sur la table : son rang (1 = as … 13 = roi), et l'instant où elle y arrive. */
    data class Card(val rank: Int, val at: Double)

    /**
     * Une main, de la donne au verdict. Les instants sont absolus, sur l'horloge
     * de la table. Une main n'est plus modifiée une fois son verdict posé : la
     * suivante en crée une neuve, et l'image de la précédente peut s'éteindre
     * pendant que la nouvelle se prépare.
     */
    class Round internal constructor(
        /** Début du tour du joueur, une fois la donne posée. */
        val turnAt: Double,
    ) {
        internal val playerCards = ArrayList<Card>(8)
        internal val dealerCards = ArrayList<Card>(8)

        val player: List<Card> get() = playerCards

        /** La deuxième carte du croupier est la carte cachée. */
        val dealer: List<Card> get() = dealerCards

        /** Fin du temps de réflexion en cours. */
        var deadline = turnAt + DECIDE
            internal set

        /** Le joueur s'est arrêté (resté, sauté, 21, ou blackjack) — +∞ tant qu'il joue. */
        var doneAt = Double.POSITIVE_INFINITY
            internal set

        /** La carte cachée se retourne — +∞ tant qu'elle reste cachée. */
        var revealAt = Double.POSITIVE_INFINITY
            internal set

        /** Le verdict tombe. */
        var outcomeAt = Double.POSITIVE_INFINITY
            internal set

        var verdict: Blackjack.Verdict? = null
            internal set

        /**
         * À partir de là, plus d'effets — ni texte, ni pulsation, ni anneau : la
         * main reste dans son état final. +∞ sauf quand on quitte la table, voir
         * [rest].
         */
        var calmAt = Double.POSITIVE_INFINITY
            internal set

        internal fun playerRanks() = playerCards.map { it.rank }
        internal fun dealerRanks() = dealerCards.map { it.rank }
    }

    /**
     * Ce qu'il y a à dessiner — voir `BlackjackRenderer`. `level` est linéaire,
     * de 0 à 1 : au renderer de l'adoucir.
     */
    sealed interface View {
        val level: Double

        /** La table au repos : la carte « 21 ». */
        data class Logo(override val level: Double) : View

        /**
         * Une main. `now` est l'instant de l'image — figé quand une main s'éteint
         * avant la suivante —, `timer` le temps de réflexion restant de 1 à 0,
         * ou null hors du tour du joueur.
         */
        data class Table(
            val round: Round,
            val now: Double,
            val timer: Double?,
            override val level: Double,
        ) : View
    }

    sealed interface Event {
        /** Une carte posée — tick haptique. */
        data class Dealt(val toPlayer: Boolean, val rank: Int, val hidden: Boolean) : Event

        /** Le temps de réflexion est écoulé : le joueur reste. */
        data object Stood : Event

        /** La carte cachée se retourne. */
        data class Revealed(val rank: Int) : Event

        /** Le verdict. */
        data class Finished(
            val verdict: Blackjack.Verdict,
            val player: List<Int>,
            val dealer: List<Int>,
        ) : Event
    }

    private var round: Round? = null

    /** Ce qui était à l'écran quand la donne est partie, et qui s'éteint d'abord. */
    private var fadeFrom: View? = null
    private var fadeStart = 0.0

    /** Fin de ce fondu : la première carte arrive là. */
    private var fadeEnd = 0.0

    private var shownPlayer = 0
    private var shownDealer = 0
    private var revealed = false
    private var finished = false
    private val events = mutableListOf<Event>()

    /** La main en cours ou la dernière jouée, ou null — pour la préview. */
    val current: Round? get() = round

    fun phase(now: Double): Phase {
        advance(now)
        val r = round ?: return Phase.IDLE
        return when {
            now < r.turnAt -> Phase.DEAL
            r.doneAt == Double.POSITIVE_INFINITY -> Phase.PLAYER
            now < r.outcomeAt -> Phase.DEALER
            now < r.outcomeAt + HOLD + DIP + RISE -> Phase.RESULT
            else -> Phase.IDLE
        }
    }

    /** La secousse est-elle prise ? Table libre, verdict posé, ou tour du joueur. */
    fun canShake(now: Double): Boolean = when (phase(now)) {
        Phase.IDLE, Phase.RESULT, Phase.PLAYER -> true
        else -> false
    }

    /** Peut-on quitter la table ? Pas en pleine main : elle disparaîtrait sans verdict. */
    fun canSwitch(now: Double): Boolean = when (phase(now)) {
        Phase.IDLE, Phase.RESULT -> true
        else -> false
    }

    /**
     * La secousse : distribue si la table est libre, tire une carte pendant le
     * tour du joueur. False si refusée — pendant la donne ou le jeu du croupier.
     *
     * `rig` force les quatre cartes de la donne — joueur, croupier, joueur,
     * carte cachée — pour les boutons de forçage de la préview.
     */
    fun shake(now: Double, rig: IntArray? = null): Boolean = when (phase(now)) {
        Phase.PLAYER -> hit(now)
        Phase.IDLE, Phase.RESULT -> {
            deal(now, rig)
            true
        }

        else -> false
    }

    /**
     * Pose la table au repos avant de changer de jeu : les effets du verdict
     * sont coupés — on ne retrouve pas une main qui pulse encore. Sans effet en
     * pleine main, que [canSwitch] refuse de toute façon.
     */
    fun rest(now: Double) {
        advance(now)
        val r = round
        if (r != null && now >= r.outcomeAt) r.calmAt = minOf(r.calmAt, now)
        fadeFrom = null
    }

    fun update(now: Double): View {
        advance(now)
        val r = round

        val f = fadeFrom
        if (f != null && now < fadeEnd) {
            val level = f.level * ((fadeEnd - now) / (fadeEnd - fadeStart))
            return when (f) {
                is View.Logo -> f.copy(level = level)
                is View.Table -> f.copy(level = level)
            }
        }
        fadeFrom = null

        if (r == null) return View.Logo(1.0)

        if (r.verdict != null && now >= r.outcomeAt + HOLD) {
            val tb = now - r.outcomeAt - HOLD
            if (tb < DIP) return View.Table(r, now, null, 1 - tb / DIP)
            if (tb < DIP + RISE) return View.Logo((tb - DIP) / RISE)
            round = null
            return View.Logo(1.0)
        }

        val timer =
            if (r.doneAt == Double.POSITIVE_INFINITY && now >= r.turnAt) {
                ((r.deadline - now) / DECIDE).coerceIn(0.0, 1.0)
            } else {
                null
            }
        return View.Table(r, now, timer, 1.0)
    }

    /** Récupère et vide les événements accumulés depuis le dernier appel. */
    fun drainEvents(): List<Event> {
        val out = events.toList()
        events.clear()
        return out
    }

    /* --------------------------------------------------------------------- */

    private fun deal(now: Double, rig: IntArray?) {
        // Ce qui est à l'écran s'éteint d'abord, depuis la luminosité où il en
        // est : un retour au repos à mi-course ne repart pas de zéro. L'image de
        // la main précédente est figée — son `now` ne bouge plus.
        val shown = update(now)
        fadeFrom = if (shown.level > 0) shown else null
        fadeStart = now
        fadeEnd = now + CLEAR * shown.level

        val t0 = fadeEnd
        fun pick(i: Int) = rig?.getOrNull(i) ?: Blackjack.drawRank(random)
        val r = Round(turnAt = t0 + 4 * DEAL)
        // l'ordre de la donne : joueur, croupier, joueur, carte cachée
        val p1 = pick(0)
        val d1 = pick(1)
        val p2 = pick(2)
        val d2 = pick(3)
        r.playerCards += Card(p1, t0)
        r.dealerCards += Card(d1, t0 + DEAL)
        r.playerCards += Card(p2, t0 + 2 * DEAL)
        r.dealerCards += Card(d2, t0 + 3 * DEAL)
        round = r
        shownPlayer = 0
        shownDealer = 0
        revealed = false
        finished = false

        // Un blackjack, d'un côté ou de l'autre, se règle sans tour du joueur :
        // le croupier regarde sous sa carte quand il montre un as ou un 10, et
        // un blackjack du joueur n'a rien à tirer.
        if (Blackjack.isNatural(r.playerRanks()) || Blackjack.isNatural(r.dealerRanks())) {
            r.doneAt = r.turnAt
            r.revealAt = r.dealerCards[1].at + REVEAL_AFTER
            r.outcomeAt = r.revealAt + FLIP + SETTLE
            r.verdict = Blackjack.judge(r.playerRanks(), r.dealerRanks())
        }
    }

    private fun hit(now: Double): Boolean {
        val r = round!!
        r.playerCards += Card(Blackjack.drawRank(random), now)
        val p = Blackjack.total(r.playerRanks()).value
        when {
            p > 21 -> finish(now, dealerPlays = false)
            p == 21 -> finish(now, dealerPlays = true)
            else -> r.deadline = now + DECIDE
        }
        return true
    }

    /**
     * Le joueur s'arrête à `at`. S'il n'a pas sauté, le croupier joue : toute sa
     * main est tirée maintenant et posée sur la chronologie.
     */
    private fun finish(at: Double, dealerPlays: Boolean) {
        val r = round!!
        r.doneAt = at
        r.revealAt = at + REVEAL_AFTER
        var t = r.revealAt + FLIP
        if (dealerPlays) {
            while (Blackjack.dealerHits(r.dealerRanks())) {
                t += DRAW
                r.dealerCards += Card(Blackjack.drawRank(random), t)
            }
        }
        r.outcomeAt = t + SETTLE
        r.verdict = Blackjack.judge(r.playerRanks(), r.dealerRanks())
    }

    /** Fait avancer la main jusqu'à `now` : fin du temps de réflexion, événements. */
    private fun advance(now: Double) {
        val r = round ?: return

        // Le temps de réflexion écoulé : le joueur reste. Le croupier part de
        // l'échéance, pas de l'image qui l'a constatée — une image en retard ne
        // décale pas la suite.
        if (r.doneAt == Double.POSITIVE_INFINITY && now >= r.turnAt && now >= r.deadline) {
            finish(r.deadline, dealerPlays = true)
            events += Event.Stood
        }

        while (shownPlayer < r.playerCards.size && r.playerCards[shownPlayer].at <= now) {
            val c = r.playerCards[shownPlayer++]
            events += Event.Dealt(toPlayer = true, rank = c.rank, hidden = false)
        }
        while (shownDealer < r.dealerCards.size && r.dealerCards[shownDealer].at <= now) {
            val k = shownDealer++
            events += Event.Dealt(toPlayer = false, rank = r.dealerCards[k].rank, hidden = k == 1)
        }
        if (!revealed && now >= r.revealAt) {
            revealed = true
            events += Event.Revealed(r.dealerCards[1].rank)
        }
        val v = r.verdict
        if (!finished && v != null && now >= r.outcomeAt) {
            finished = true
            events += Event.Finished(v, r.playerRanks(), r.dealerRanks())
        }
    }
}
