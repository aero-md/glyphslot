package dev.aero.glyphslot.engine

import kotlin.math.min
import kotlin.random.Random

/**
 * Blackjack — le troisième jeu du toy. Les règles et la chronologie d'une
 * main. Logique pure, testable JUnit, sans Android.
 *
 * **Un seul geste.** L'appui long change de jeu ; il ne reste que la secousse.
 * Elle distribue quand la table est libre, et tire une carte pendant le tour du
 * joueur. Rester, c'est ne rien faire : [DECIDE] secondes sans secousse et la
 * main est arrêtée. Pas de double, pas de split, pas d'assurance — il faudrait
 * un deuxième geste pour les demander.
 *
 * Règles :
 * - sabot sans fin : chaque carte est tirée au hasard sur les treize rangs ;
 * - l'as vaut 1 ou 11, les figures 10 ;
 * - le croupier regarde sous sa carte quand il montre un as ou un 10 — un
 *   blackjack du croupier se dévoile tout de suite, avant que le joueur ne
 *   tire pour rien ;
 * - il tire jusqu'à 16 et reste sur tous les 17, souples compris ;
 * - un joueur qui saute a perdu, le croupier ne joue pas ;
 * - un joueur à 21 s'arrête de lui-même.
 *
 * Port de `src/routes/glyphslot/lib/cards.ts` (glyph-portal) — mêmes
 * constantes, mêmes règles. Les deux se corrigent ensemble.
 */
object Blackjack {

    /** Valeur d'un rang (1 = as … 13 = roi) : l'as compte 1 ici, [total] le relève à 11 s'il le peut. */
    fun valueOf(rank: Int): Int = min(rank, 10)

    data class Total(val value: Int, val soft: Boolean)

    /** Total d'une main : un as compte 11 tant que la main ne saute pas — elle est alors « souple ». */
    fun total(ranks: List<Int>): Total {
        var sum = 0
        var ace = false
        for (r in ranks) {
            sum += valueOf(r)
            if (r == 1) ace = true
        }
        return if (ace && sum + 10 <= 21) Total(sum + 10, true) else Total(sum, false)
    }

    /** Blackjack : 21 en deux cartes. */
    fun isNatural(ranks: List<Int>): Boolean = ranks.size == 2 && total(ranks).value == 21

    /** Le croupier tire jusqu'à 16 et reste sur tous les 17. */
    fun dealerHits(ranks: List<Int>): Boolean = total(ranks).value < 17

    /** Sabot sans fin : treize rangs équiprobables. */
    fun drawRank(random: Random): Int = 1 + random.nextInt(13)

    enum class Outcome { BLACKJACK, WIN, PUSH, LOSE }

    /** Ce qui a décidé de la main — pour la dire en toutes lettres dans la préview. */
    enum class Reason { NATURAL, DEALER_NATURAL, BOTH_NATURAL, BUST, DEALER_BUST, HIGHER, LOWER, EQUAL }

    data class Verdict(val outcome: Outcome, val reason: Reason, val player: Int, val dealer: Int)

    fun judge(player: List<Int>, dealer: List<Int>): Verdict {
        val p = total(player).value
        val d = total(dealer).value
        val pn = isNatural(player)
        val dn = isNatural(dealer)
        fun v(o: Outcome, r: Reason) = Verdict(o, r, p, d)
        return when {
            pn && dn -> v(Outcome.PUSH, Reason.BOTH_NATURAL)
            pn -> v(Outcome.BLACKJACK, Reason.NATURAL)
            dn -> v(Outcome.LOSE, Reason.DEALER_NATURAL)
            p > 21 -> v(Outcome.LOSE, Reason.BUST)
            d > 21 -> v(Outcome.WIN, Reason.DEALER_BUST)
            p > d -> v(Outcome.WIN, Reason.HIGHER)
            p < d -> v(Outcome.LOSE, Reason.LOWER)
            else -> v(Outcome.PUSH, Reason.EQUAL)
        }
    }

    /* --- chronologie, en secondes ---------------------------------------- */

    /** Le contenu précédent — la carte « 21 » ou la main d'avant — s'éteint avant la donne. */
    const val CLEAR = 0.25

    /** Écart entre deux cartes de la donne : joueur, croupier, joueur, croupier face cachée. */
    const val DEAL = 0.4

    /** Une carte posée s'allume en tant de secondes. */
    const val CARD_IN = 0.15

    /**
     * Le temps de réflexion : sans secousse dans ce délai, le joueur reste. 4 s
     * et non 3 : le téléphone est retourné, il faut lire la main, compter, décider.
     */
    const val DECIDE = 4.0

    /** Le joueur arrêté, la carte cachée se retourne après ce délai… */
    const val REVEAL_AFTER = 0.5

    /** …en tant de secondes : le dos se resserre en une colonne, la face s'ouvre. */
    const val FLIP = 0.3

    /** Écart entre deux cartes tirées par le croupier — plus lent que la donne, c'est le suspense. */
    const val DRAW = 0.7

    /** Dernière carte posée → verdict. */
    const val SETTLE = 0.6

    /** Les effets du verdict : pulsation de la main gagnante, anneau pour un blackjack. */
    const val FX = 2.0

    /** Le verdict reste affiché tant de secondes, puis la table se rouvre — comme la roulette. */
    const val HOLD = 8.0

    /** Retour au repos : la main s'éteint… */
    const val DIP = 0.35

    /** …et la carte « 21 » revient. */
    const val RISE = 0.35
}
