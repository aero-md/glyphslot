package dev.aero.glyphslot.render

import dev.aero.glyphslot.engine.Blackjack
import dev.aero.glyphslot.engine.BlackjackEngine
import dev.aero.glyphslot.engine.Reels
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Le blackjack — le troisième jeu du toy.
 *
 * La table est coupée en deux par l'équateur du disque : **le croupier en
 * haut, le joueur en bas**, chaque carte écrite par sa valeur en 3 × 5. Sur
 * l'équateur, un filet ; pendant le tour du joueur il devient la barre du temps
 * de réflexion, pleine sur toute la largeur, qui se vide vers le centre. Vide,
 * le joueur reste.
 *
 * - Les figures valent 10 et s'écrivent 10 ; l'as s'écrit `A`.
 * - Deux colonnes entre deux cartes, une de plus qu'entre deux chiffres : sinon
 *   « 10 4 » se lit 104.
 * - Le 10 tient en cinq colonnes, son `1` réduit à un fût. Cinq cartes dont un
 *   10 font alors 21 colonnes resserrées à un blanc, exactement la largeur du
 *   disque à ces hauteurs. Au-delà, les premières cartes sortent par la gauche.
 * - La carte cachée est un bloc en demi-teinte. Elle se retourne en se
 *   resserrant sur sa colonne du milieu, puis la face s'ouvre.
 *
 * Le verdict : la main gagnante pulse, la perdante s'éteint à moitié ; à
 * égalité les deux baissent ensemble. Un blackjack ajoute l'anneau pulsé du
 * gain de la machine à sous. Un blackjack ou une main qui saute se dit aussi
 * **en toutes lettres, du côté où ça arrive** : BLACKJACK, trop large pour la
 * rangée, la traverse au verdict ; BUST, qui y tient, s'allume au centre et
 * s'éteint en fondu, dès que la carte qui fait sauter est vue.
 *
 * Au repos, une carte en contour et un « 21 » dedans — sans le contour, le 21
 * se confondrait avec un résultat de la roulette.
 *
 * Port de `src/routes/glyphslot/lib/blackjack.ts` (glyph-portal) : même rendu,
 * au point près. Sortie : IntArray(625), 0..255, 0 hors du disque — même
 * contrat que [MatrixRenderer].
 */
class BlackjackRenderer {

    private val size = Reels.SIZE
    private val cx = Reels.CENTER
    private val cy = Reels.CENTER

    private val g = FloatArray(size * size)
    private val out = IntArray(size * size)

    /** Colonnes disponibles pour une main, des deux côtés : le disque est symétrique. */
    private val left: Int
    private val right: Int

    /** La couronne extérieure, pour l'anneau du blackjack. */
    private val ring: IntArray = Disc.cells.filter { Disc.dist[it] >= Reels.RADIUS - 1.2 }.toIntArray()

    init {
        // La largeur d'une main est celle de la plus étroite de ses cinq rangées.
        var l = 0
        var r = size - 1
        for (row in 0 until GLYPH_H) {
            val y = cy + DEALER_DY + row
            var a = size
            var b = -1
            for (x in 0 until size) if (Disc.inside[y * size + x]) {
                a = min(a, x)
                b = max(b, x)
            }
            l = max(l, a)
            r = min(r, b)
        }
        left = l
        right = r
    }

    fun render(view: BlackjackEngine.View): IntArray {
        g.fill(0f)
        val k = ease(view.level)
        if (k > 0) when (view) {
            is BlackjackEngine.View.Logo -> logo(k)
            is BlackjackEngine.View.Table -> table(view.round, view.now, view.timer, k)
        }
        for (i in out.indices) {
            out[i] = if (Disc.inside[i]) (min(g[i], 1f) * 255).roundToInt() else 0
        }
        return out
    }

    /* --------------------------------------------------------------------- */

    private fun table(r: BlackjackEngine.Round, now: Double, timer: Double?, k: Float) {
        val dealer = side(r, dealer = true, now = now)
        val player = side(r, dealer = false, now = now)

        hand(r.dealer, cy + DEALER_DY, now, r.revealAt, dealer.level * k)
        hand(r.player, cy + PLAYER_DY, now, null, player.level * k)
        dealer.text?.let { write(it, dealer.x, cy + DEALER_DY, dealer.alpha * k) }
        player.text?.let { write(it, player.x, cy + PLAYER_DY, player.alpha * k) }
        equator(timer, k)

        // L'anneau du blackjack court du verdict à la fin de la pulsation, texte
        // défilant compris : c'est lui qui tient la fête pendant que BLACKJACK passe.
        val te = now - r.outcomeAt
        if (r.verdict?.outcome == Blackjack.Outcome.BLACKJACK && te >= 0 && now < player.fxEnd) {
            val b = (0.5 * (0.5 + 0.5 * cos(te * PI * 6))).toFloat() * k
            for (i in ring) lift(i, b)
        }
    }

    /** Ce qu'une rangée affiche : ses cartes à `level`, ou le texte, bord gauche en `x`, à `alpha`. */
    private class Side(
        val level: Float,
        val text: String? = null,
        val x: Double = 0.0,
        val alpha: Float = 0f,
        val fxEnd: Double = Double.NEGATIVE_INFINITY,
    )

    /**
     * L'état d'une rangée selon le verdict. La gagnante — seulement celle du
     * joueur — pulse, la perdante s'éteint à moitié, l'égalité baisse les deux.
     * Quand le croupier gagne, c'est la main du joueur qui s'éteint, et ça suffit
     * à le dire.
     *
     * Une rangée qui a son texte le laisse passer d'abord ; ses cartes reviennent
     * ensuite directement dans leur état final, et pulsent à partir de là si
     * elles ont gagné.
     */
    private fun side(r: BlackjackEngine.Round, dealer: Boolean, now: Double): Side {
        val v = r.verdict ?: return Side(1f)

        val wins = !dealer &&
            (v.outcome == Blackjack.Outcome.WIN || v.outcome == Blackjack.Outcome.BLACKJACK)
        val end = when {
            v.outcome == Blackjack.Outcome.PUSH -> PUSH
            (v.outcome == Blackjack.Outcome.LOSE) == dealer -> 1f
            else -> LOSER
        }
        if (now >= r.calmAt) return Side(end)

        val b = bannerOf(r, if (dealer) r.dealer else r.player)
        if (b != null && now >= b.at) {
            val w = textWidth(b.text)
            val fits = w <= right - left + 1
            val s0 = b.at + BANNER_OUT
            val s1 = s0 + if (fits) TEXT_IN + TEXT_HOLD + TEXT_OUT else (size + w) / SCROLL_V
            if (now < s0) return Side(1f - ease((now - b.at) / BANNER_OUT), fxEnd = s1 + Blackjack.FX)
            if (now < s1) {
                val u = now - s0
                // creux au noir, pas de fondu enchaîné : les cartes sont éteintes
                // quand le texte s'allume, et il est éteint quand elles reviennent
                val alpha = when {
                    !fits -> 1f
                    u < TEXT_IN -> ease(u / TEXT_IN)
                    u < TEXT_IN + TEXT_HOLD -> 1f
                    else -> 1f - ease((u - TEXT_IN - TEXT_HOLD) / TEXT_OUT)
                }
                val x = if (fits) (cx - (w - 1) / 2.0).roundToInt().toDouble() else size - u * SCROLL_V
                return Side(0f, b.text, x, alpha, s1 + Blackjack.FX)
            }
            val back = ease((now - s1) / BANNER_IN)
            return Side(back * (if (wins) pulse(now - s1) else end), fxEnd = s1 + Blackjack.FX)
        }

        // Un texte part toujours au verdict ou avant : sans lui, ou avant lui,
        // la rangée suit le verdict.
        val te = now - r.outcomeAt
        val fxEnd = r.outcomeAt + Blackjack.FX
        if (te < 0) return Side(1f, fxEnd = fxEnd)
        val level = if (wins) pulse(te) else 1f - (1f - end) * ease(te / DIM_T)
        return Side(level, fxEnd = fxEnd)
    }

    /** Une carte prête à poser : sa trame, la colonne seule à allumer (ou −1), sa luminosité. */
    private class Slot(val glyph: Array<String>, val only: Int, val b: Float, val at: Double)

    /**
     * Une main, centrée sur sa rangée. `revealAt` : l'instant où la deuxième
     * carte se retourne — null pour le joueur, qui n'en cache pas.
     */
    private fun hand(
        cards: List<BlackjackEngine.Card>,
        y: Int,
        now: Double,
        revealAt: Double?,
        k: Float,
    ) {
        val slots = ArrayList<Slot>(cards.size)
        cards.forEachIndexed { i, c ->
            if (c.at > now) return@forEachIndexed
            val b = ease((now - c.at) / Blackjack.CARD_IN) * k
            if (revealAt != null && i == 1) {
                val u = (now - revealAt) / Blackjack.FLIP
                // Le retournement : le dos se resserre sur sa colonne du milieu,
                // la face s'ouvre depuis la sienne.
                when {
                    u < 0 -> slots += Slot(BACK_GLYPH, -1, b * BACK, c.at)
                    u < 1.0 / 3 -> slots += Slot(BACK_GLYPH, 1, b * BACK, c.at)
                    else -> {
                        val f = faceOf(c.rank)
                        slots += Slot(f, if (u < 2.0 / 3) (f[0].length - 1) / 2 else -1, b, c.at)
                    }
                }
                return@forEachIndexed
            }
            slots += Slot(faceOf(c.rank), -1, b, c.at)
        }
        if (slots.isEmpty()) return

        val avail = right - left + 1
        fun width(s: List<Slot>, gap: Int) = s.sumOf { it.glyph[0].length + gap } - gap
        /* Deux colonnes entre deux cartes : à une, « 10 4 » se lit 104 et
           « 4 A 4 » un mot. Une seule quand la main ne tient plus autrement. */
        fun gapOf(s: List<Slot>) = if (width(s, CARD_GAP) <= avail) CARD_GAP else 1
        fun center(w: Int) = (cx - (w - 1) / 2.0).roundToInt()

        // Trop large même serrée : les premières cartes sortent par la gauche,
        // un point dit qu'il y en a d'autres. Au-delà de cinq cartes — rare,
        // jamais exclu.
        var from = 0
        var gap = gapOf(slots)
        var x0: Int
        if (width(slots, gap) <= avail) {
            x0 = center(width(slots, gap))
            // La main se recentre en glissant quand une carte arrive, pas d'un bond.
            val u = (now - slots.last().at) / Blackjack.CARD_IN
            if (slots.size > 1 && u < 1) {
                val prev = slots.subList(0, slots.size - 1)
                val before = center(width(prev, gapOf(prev)))
                x0 = (before + (x0 - before) * ease(u)).roundToInt()
            }
        } else {
            gap = 1
            while (from < slots.size - 1 && width(slots.subList(from, slots.size), gap) + 2 > avail) from++
            val xm = center(width(slots.subList(from, slots.size), gap) + 2)
            put(xm, y + 2, BACK * k)
            x0 = xm + 2
        }

        var x = x0
        for (s in from until slots.size) {
            val slot = slots[s]
            for (row in slot.glyph.indices) for (c in slot.glyph[row].indices) {
                if (slot.only >= 0 && c != slot.only) continue
                if (slot.glyph[row][c] == '1') put(x + c, y + row, slot.b)
            }
            x += slot.glyph[0].length + gap
        }
    }

    /**
     * L'équateur : un filet, et pendant le tour du joueur la barre du temps de
     * réflexion. Elle se vide **vers le centre**, symétrique : sur un disque, une
     * barre qui se vide par un bout finit sur une LED isolée au bord, loin de
     * l'œil ; celle-ci finit au milieu, entre les deux mains. Ses extrémités sont
     * anticrénelées — la barre fond, elle ne saute pas de LED en LED.
     */
    private fun equator(timer: Double?, k: Float) {
        val y = cy
        val h = if (timer == null) 0.0 else timer * sqrt(Reels.RADIUS * Reels.RADIUS - (y - cy) * (y - cy))
        for (x in 0 until size) {
            val i = y * size + x
            if (!Disc.inside[i]) continue
            val dx = abs(x - cx).toDouble()
            val cover = (min(dx + 0.5, h) - max(dx - 0.5, -h)).coerceIn(0.0, 1.0)
            lift(i, max(TRACK.toDouble(), cover).toFloat() * k)
        }
    }

    /** La table au repos : une carte en contour, un 21 dedans. */
    private fun logo(k: Float) {
        for (y in cy - LOGO_HH..cy + LOGO_HH) for (x in cx - LOGO_HW..cx + LOGO_HW) {
            val edgeX = x == cx - LOGO_HW || x == cx + LOGO_HW
            val edgeY = y == cy - LOGO_HH || y == cy + LOGO_HH
            // coins arrondis : la cellule d'angle reste éteinte
            if (edgeX && edgeY) continue
            if (edgeX || edgeY) put(x, y, BACK * k)
        }

        val text = "21"
        val w = text.length * (DIGIT_W + 1) - 1
        var x = (cx - (w - 1) / 2.0).roundToInt()
        val y0 = (cy - (DIGIT_H - 1) / 2.0).roundToInt()
        for (ch in text) {
            val rows = Sprites.DIGITS.getValue(ch)
            for (r in 0 until DIGIT_H) for (c in 0 until DIGIT_W) {
                if (rows[r][c] == '1') put(x + c, y0 + r, k)
            }
            x += DIGIT_W + 1
        }
    }

    /** Le texte, bord gauche en `x` — arrondi à la colonne : un texte tramé bave. */
    private fun write(text: String, x: Double, y: Int, k: Float) {
        if (k <= 0f) return
        var px = x.roundToInt()
        for (ch in text) {
            val glyph = LETTERS.getValue(ch)
            for (r in glyph.indices) for (c in glyph[r].indices) {
                if (glyph[r][c] == '1') put(px + c, y + r, k)
            }
            px += glyph[0].length + 1
        }
    }

    private fun lift(i: Int, b: Float) {
        if (b > g[i]) g[i] = b
    }

    private fun put(x: Int, y: Int, b: Float) {
        if (x < 0 || y < 0 || x >= size || y >= size) return
        val i = y * size + x
        if (Disc.inside[i]) lift(i, b)
    }

    private class Banner(val text: String, val at: Double)

    /**
     * Le texte d'une main, s'il y en a un : BLACKJACK au verdict pour deux
     * cartes qui font 21, BUST un temps après la carte qui fait sauter — la
     * dernière, une main qui saute s'arrête là. La main entière est déjà tirée,
     * mais rien ne s'affiche avant que sa dernière carte ne soit posée.
     */
    private fun bannerOf(r: BlackjackEngine.Round, cards: List<BlackjackEngine.Card>): Banner? {
        if (r.verdict == null) return null
        val ranks = cards.map { it.rank }
        if (Blackjack.isNatural(ranks)) return Banner("BLACKJACK", r.outcomeAt)
        if (Blackjack.total(ranks).value > 21) return Banner("BUST", cards.last().at + BUST_BEAT)
        return null
    }

    private fun ease(x: Double): Float {
        val u = x.coerceIn(0.0, 1.0)
        return (u * u * (3 - 2 * u)).toFloat()
    }

    /**
     * La pulsation de la main gagnante, `te` secondes après son départ. cos et
     * non sin : elle part du plein et y revient, sans saut à la fin.
     */
    private fun pulse(te: Double): Float =
        if (te < Blackjack.FX) (0.3 + 0.7 * (0.5 + 0.5 * cos(te * PI * 6))).toFloat() else 1f

    companion object {
        /* niveaux */

        /** La carte cachée, le contour de la carte du repos : une carcasse. */
        const val BACK = 0.22f

        /** Le filet de l'équateur, et la piste de la barre une fois vidée. */
        const val TRACK = 0.05f

        /** La main qui a perdu, et les deux mains à égalité. */
        const val LOSER = 0.2f
        const val PUSH = 0.45f

        /** Le perdant s'éteint en tant de secondes. */
        const val DIM_T = 0.35

        /* géométrie, en cellules depuis le centre */

        /** Haut des cartes du croupier, et des cartes du joueur. */
        const val DEALER_DY = -7
        const val PLAYER_DY = 3
        const val GLYPH_H = 5

        /** Colonnes entre deux cartes, tant que la main tient. */
        const val CARD_GAP = 2

        /** Le contour de la carte du repos, en demi-largeur et demi-hauteur. */
        const val LOGO_HW = 7
        const val LOGO_HH = 9

        const val DIGIT_W = 5
        const val DIGIT_H = 7

        /* le texte */

        /**
         * Un texte qui tient dans la rangée — BUST, 15 colonnes sur 21 —
         * s'allume au centre, reste, s'éteint : lu d'un coup d'œil, là où un
         * défilement le ferait attendre lettre à lettre. Il ne défile que s'il
         * est plus large que la rangée — BLACKJACK, 35 colonnes.
         */
        const val TEXT_IN = 0.15
        const val TEXT_HOLD = 1.0
        const val TEXT_OUT = 0.2

        /** Vitesse du défilement, en colonnes par seconde : BLACKJACK traverse en 2,7 s. */
        const val SCROLL_V = 22.0

        /** Les cartes de la rangée s'éteignent avant que le texte entre… */
        const val BANNER_OUT = 0.2

        /** …et reviennent après qu'il est sorti. */
        const val BANNER_IN = 0.25

        /** La carte qui fait sauter reste vue tant de secondes avant que BUST ne la remplace. */
        const val BUST_BEAT = 0.5

        /* les cartes, en 3 × 5 — les chiffres de la police `F3` du portail */

        val ACE = arrayOf("010", "101", "111", "101", "101")
        val TEN = arrayOf("10111", "10101", "10101", "10101", "10111")
        val BACK_GLYPH = arrayOf("111", "111", "111", "111", "111")

        private val F3 = mapOf(
            2 to arrayOf("111", "001", "111", "100", "111"),
            3 to arrayOf("111", "001", "111", "001", "111"),
            4 to arrayOf("101", "101", "111", "001", "001"),
            5 to arrayOf("111", "100", "111", "001", "111"),
            6 to arrayOf("111", "100", "111", "101", "111"),
            7 to arrayOf("111", "001", "001", "010", "010"),
            8 to arrayOf("111", "101", "111", "101", "111"),
            9 to arrayOf("111", "101", "111", "001", "111"),
        )

        fun faceOf(rank: Int): Array<String> = when (val v = Blackjack.valueOf(rank)) {
            1 -> ACE
            10 -> TEN
            else -> F3.getValue(v)
        }

        /**
         * Capitales 3 × 5, à la hauteur des cartes : le texte passe sur la rangée
         * de la main sans toucher à l'autre moitié de la table. Le `A` est celui
         * de l'as.
         */
        val LETTERS = mapOf(
            'A' to ACE,
            'B' to arrayOf("110", "101", "110", "101", "110"),
            'C' to arrayOf("011", "100", "100", "100", "011"),
            'J' to arrayOf("001", "001", "001", "101", "010"),
            'K' to arrayOf("101", "101", "110", "101", "101"),
            'L' to arrayOf("100", "100", "100", "100", "111"),
            'S' to arrayOf("011", "100", "010", "001", "110"),
            'T' to arrayOf("111", "010", "010", "010", "010"),
            'U' to arrayOf("101", "101", "101", "101", "111"),
        )

        fun textWidth(s: String) = s.length * 4 - 1
    }
}
