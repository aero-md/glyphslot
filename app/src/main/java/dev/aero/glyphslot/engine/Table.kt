package dev.aero.glyphslot.engine

import kotlin.random.Random

/** Les trois jeux du toy, dans l'ordre où l'appui long les fait défiler. */
enum class Game { SLOT, ROULETTE, BLACKJACK }

/**
 * La table : les trois jeux, et celui qui est à l'écran. Partagée par le toy et
 * la préview Compose, pour que les deux tiennent les mêmes règles.
 *
 * - **secousse** → lance le jeu courant — ou, au blackjack, distribue et tire ;
 * - **appui long** → passe au jeu suivant.
 *
 * Changer de jeu est refusé tant que le jeu courant tourne : ce serait faire
 * disparaître un résultat déjà tiré, ou une main sans verdict. Ça redevient
 * possible dès que le dernier rouleau est arrêté, que la bille est posée, ou
 * que la main est jugée.
 *
 * La secousse et l'appui long ne sont pas pris aux mêmes moments : pendant le
 * tour du joueur, au blackjack, la secousse tire une carte, mais on ne quitte
 * pas la table.
 */
class Table(random: Random = Random.Default, initial: Game = Game.SLOT) {

    val slot = SlotEngine(random)
    val roulette = RouletteEngine(random)
    val blackjack = BlackjackEngine(random)

    var game: Game = initial
        private set

    /** Le jeu courant prend-il une secousse à l'instant `now` ? */
    fun canLaunch(now: Double): Boolean = when (game) {
        Game.SLOT -> slot.canSpin(now)
        Game.ROULETTE -> roulette.canLaunch(now)
        Game.BLACKJACK -> blackjack.canShake(now)
    }

    /** Peut-on quitter le jeu courant à l'instant `now` ? */
    fun canSwitch(now: Double): Boolean = when (game) {
        Game.SLOT -> slot.canSpin(now)
        Game.ROULETTE -> roulette.canLaunch(now)
        Game.BLACKJACK -> blackjack.canSwitch(now)
    }

    /** Secousse : lance le jeu courant. False si refusé. */
    fun launch(now: Double): Boolean = when (game) {
        Game.SLOT -> slot.spin(now)
        Game.ROULETTE -> roulette.launch(now)
        Game.BLACKJACK -> blackjack.shake(now)
    }

    /**
     * Appui long : passe au jeu suivant. Le jeu quitté est d'abord posé au
     * repos — tirage conclu, effets coupés — pour qu'on le retrouve tel qu'on
     * l'a laissé, et pas au milieu d'un jackpot. False si refusé.
     */
    fun switch(now: Double): Boolean {
        if (!canSwitch(now)) return false
        // Les événements du jeu quitté sont jetés : ils ne sont relus qu'à son
        // retour, et un jackpot conclu par `rest` vibrerait alors des minutes
        // plus tard, au milieu de l'autre jeu.
        when (game) {
            Game.SLOT -> slot.rest(now).also { slot.drainEvents() }
            Game.ROULETTE -> roulette.rest(now).also { roulette.drainEvents() }
            Game.BLACKJACK -> blackjack.rest(now).also { blackjack.drainEvents() }
        }
        game = Game.entries[(game.ordinal + 1) % Game.entries.size]
        return true
    }
}
