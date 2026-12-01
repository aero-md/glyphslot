package dev.aero.glyphslot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.aero.glyphslot.engine.Blackjack
import dev.aero.glyphslot.engine.BlackjackEngine
import dev.aero.glyphslot.engine.Game
import dev.aero.glyphslot.engine.Reels
import dev.aero.glyphslot.engine.Roulette
import dev.aero.glyphslot.engine.RouletteEngine
import dev.aero.glyphslot.engine.SlotEngine
import dev.aero.glyphslot.engine.Table
import dev.aero.glyphslot.render.BlackjackRenderer
import dev.aero.glyphslot.render.MatrixRenderer
import dev.aero.glyphslot.render.RouletteRenderer
import dev.aero.glyphslot.toy.Shaker
import kotlinx.coroutines.delay

/**
 * Préview Compose 25×25 : mêmes moteurs + mêmes renderers que le toy,
 * pour itérer sans retourner le téléphone. La secousse marche ici aussi.
 */
class MainActivity : ComponentActivity() {

    /** Branché par l'écran : la secousse lance le jeu affiché, comme sur le toy. */
    internal var onShake: () -> Unit = {}
    private var shaker: Shaker? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shaker = Shaker(this) { onShake() }
        setContent { PreviewScreen(this) }
    }

    override fun onResume() {
        super.onResume()
        shaker?.start()
    }

    override fun onPause() {
        shaker?.stop()
        super.onPause()
    }
}

private const val STATUS_IDLE = "Secouer le téléphone pour lancer"
private const val STATUS_DEAL = "Secouer le téléphone pour distribuer"

private fun gameName(g: Game) = when (g) {
    Game.SLOT -> "Machine à sous"
    Game.ROULETTE -> "Roulette"
    Game.BLACKJACK -> "Blackjack"
}

/** Un total « 7/17 » quand il est souple. */
private fun handText(t: Blackjack.Total) = if (t.soft) "${t.value - 10}/${t.value}" else "${t.value}"

private fun verdictText(v: Blackjack.Verdict): String = when (v.reason) {
    Blackjack.Reason.NATURAL -> "Blackjack !"
    Blackjack.Reason.BOTH_NATURAL -> "Blackjack des deux côtés : égalité"
    Blackjack.Reason.DEALER_NATURAL -> "Blackjack du croupier : perdu"
    Blackjack.Reason.BUST -> "${v.player} : sauté, perdu"
    Blackjack.Reason.DEALER_BUST -> "Le croupier saute à ${v.dealer} : gagné"
    Blackjack.Reason.HIGHER -> "${v.player} contre ${v.dealer} : gagné"
    Blackjack.Reason.LOWER -> "${v.player} contre ${v.dealer} : perdu"
    Blackjack.Reason.EQUAL -> "${v.player} partout : égalité"
}

@Composable
private fun PreviewScreen(activity: MainActivity) {
    val table = remember { Table() }
    val slotRenderer = remember { MatrixRenderer() }
    val rouletteRenderer = remember { RouletteRenderer() }
    val blackjackRenderer = remember { BlackjackRenderer() }
    var frame by remember { mutableStateOf(IntArray(Reels.SIZE * Reels.SIZE)) }
    var status by remember { mutableStateOf(STATUS_IDLE) }
    // La secousse et le changement de jeu ne sont pas pris aux mêmes moments :
    // au blackjack, pendant le tour du joueur, on tire mais on ne quitte pas.
    var canLaunch by remember { mutableStateOf(true) }
    var canSwitch by remember { mutableStateOf(true) }
    var bjPhase by remember { mutableStateOf(BlackjackEngine.Phase.IDLE) }
    var bjVerdict by remember { mutableStateOf<Blackjack.Verdict?>(null) }
    var game by remember { mutableStateOf(table.game) }

    fun now() = System.nanoTime() / 1e9

    LaunchedEffect(Unit) {
        while (true) {
            val now = now()
            frame = when (table.game) {
                Game.SLOT -> {
                    val snap = table.slot.update(now)
                    table.slot.drainEvents().forEach { event ->
                        when (event) {
                            is SlotEngine.Event.ReelStopped ->
                                if (event.index < 2) status = "Rouleau ${event.index + 1} arrêté…"

                            is SlotEngine.Event.SpinFinished -> {
                                slotRenderer.onResult(event.result)
                                status = when (event.result) {
                                    SlotEngine.ResultType.JACKPOT -> "JACKPOT 777"
                                    SlotEngine.ResultType.WIN -> "Trois symboles identiques"
                                    SlotEngine.ResultType.LOSE -> "Pas de combinaison. Relance !"
                                }
                            }

                            SlotEngine.Event.ResultEnded -> Unit
                        }
                    }
                    slotRenderer.render(snap).copyOf()
                }

                Game.ROULETTE -> {
                    val view = table.roulette.update(now)
                    table.roulette.drainEvents().forEach { event ->
                        status = when (event) {
                            is RouletteEngine.Event.Bounce -> "Rebond ${event.n}…"
                            is RouletteEngine.Event.Landed -> {
                                val color = when (event.color) {
                                    Roulette.Color.RED -> "rouge"
                                    Roulette.Color.BLACK -> "noir"
                                    Roulette.Color.ZERO -> "zéro"
                                }
                                "${event.result} $color, après ${event.hops} rebond" +
                                    if (event.hops > 1) "s" else ""
                            }
                        }
                    }
                    rouletteRenderer.render(view).copyOf()
                }

                Game.BLACKJACK -> {
                    val bj = table.blackjack
                    val view = bj.update(now)
                    bj.drainEvents().forEach { event ->
                        if (event is BlackjackEngine.Event.Finished) bjVerdict = event.verdict
                    }
                    bjPhase = bj.phase(now)
                    val r = bj.current
                    status = when (bjPhase) {
                        BlackjackEngine.Phase.IDLE -> STATUS_DEAL
                        BlackjackEngine.Phase.DEAL -> "Distribution…"
                        BlackjackEngine.Phase.PLAYER -> {
                            val shown = r!!.player.filter { it.at <= now }.map { it.rank }
                            "${handText(Blackjack.total(shown))} — secouer pour tirer, attendre pour rester"
                        }

                        BlackjackEngine.Phase.DEALER -> "Le croupier joue…"
                        BlackjackEngine.Phase.RESULT -> bjVerdict?.let { verdictText(it) } ?: STATUS_DEAL
                    }
                    blackjackRenderer.render(view).copyOf()
                }
            }
            canLaunch = table.canLaunch(now)
            canSwitch = table.canSwitch(now)
            delay(33)
        }
    }

    fun launch() {
        if (table.launch(now())) status = "Lancement…"
    }

    fun forceSlot(force: SlotEngine.ResultType) {
        if (table.slot.spin(now(), force)) status = "Lancement…"
    }

    fun forceRoulette(force: Roulette.Color) {
        if (table.roulette.launch(now(), force)) status = "Lancement…"
    }

    /** Une donne forcée : un blackjack du joueur, ou du croupier. */
    fun forceBlackjack(player: Boolean) {
        val ten = 10 + kotlin.random.Random.nextInt(4)
        val low = { 2 + kotlin.random.Random.nextInt(8) }
        // une carte basse en face : l'autre côté ne peut pas avoir de blackjack
        val rig = if (player) intArrayOf(1, low(), ten, low()) else intArrayOf(low(), 1, low(), ten)
        if (table.canSwitch(now())) table.blackjack.shake(now(), rig)
    }

    fun switchGame() {
        if (table.switch(now())) {
            game = table.game
            status = if (game == Game.BLACKJACK) STATUS_DEAL else STATUS_IDLE
        }
    }

    activity.onShake = { launch() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0B))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = when (game) {
                Game.SLOT -> "GLYPH SLOT"
                Game.ROULETTE -> "GLYPH SLOT · ROULETTE"
                Game.BLACKJACK -> "GLYPH SLOT · BLACKJACK"
            },
            color = Color(0xFFE8E8E4),
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 6.sp,
        )
        Spacer(Modifier.height(24.dp))

        MatrixPreview(frame)

        Spacer(Modifier.height(20.dp))
        Text(
            text = status,
            color = if ("JACKPOT" in status || status.startsWith("Blackjack !")) {
                Color(0xFFD71921)
            } else {
                Color(0xFFB8B8BE)
            },
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.height(20.dp))

        val turn = game == Game.BLACKJACK && bjPhase == BlackjackEngine.Phase.PLAYER
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // pendant le tour du joueur, la secousse tire une carte : le bouton le dit
            DemoButton(if (turn) "Tirer" else "Secouer", enabled = canLaunch) { launch() }
            // l'appui long du toy : jeu suivant
            val next = Game.entries[(game.ordinal + 1) % Game.entries.size]
            DemoButton(gameName(next), enabled = canSwitch) { switchGame() }
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (game) {
                Game.SLOT -> {
                    DemoButton("Forcer ×3", enabled = canSwitch) { forceSlot(SlotEngine.ResultType.WIN) }
                    DemoButton("Forcer 777", enabled = canSwitch) { forceSlot(SlotEngine.ResultType.JACKPOT) }
                }

                Game.ROULETTE -> {
                    DemoButton("Rouge", enabled = canSwitch) { forceRoulette(Roulette.Color.RED) }
                    DemoButton("Noir", enabled = canSwitch) { forceRoulette(Roulette.Color.BLACK) }
                    DemoButton("Zéro", enabled = canSwitch) { forceRoulette(Roulette.Color.ZERO) }
                }

                // une donne forcée n'a de sens que table libre
                Game.BLACKJACK -> {
                    DemoButton("Blackjack", enabled = canSwitch) { forceBlackjack(player = true) }
                    DemoButton("BJ croupier", enabled = canSwitch) { forceBlackjack(player = false) }
                }
            }
        }
    }
}

@Composable
private fun MatrixPreview(frame: IntArray) {
    Canvas(
        modifier = Modifier
            .size(320.dp)
            .background(Color(0xFF0B0B0D), CircleShape)
    ) {
        val cell = size.width / Reels.SIZE
        val led = cell * 0.66f
        val inset = (cell - led) / 2
        for (y in 0 until Reels.SIZE) {
            for (x in 0 until Reels.SIZE) {
                val dx = x - Reels.CENTER
                val dy = y - Reels.CENTER
                if (dx * dx + dy * dy > Reels.RADIUS * Reels.RADIUS) continue
                val topLeft = Offset(x * cell + inset, y * cell + inset)
                drawRect(
                    color = Color.White.copy(alpha = 0.05f),
                    topLeft = topLeft,
                    size = Size(led, led),
                )
                val v = frame[y * Reels.SIZE + x]
                if (v > 5) {
                    drawRect(
                        color = Color(0xFFF8F8F4).copy(alpha = v / 255f),
                        topLeft = topLeft,
                        size = Size(led, led),
                    )
                }
            }
        }
    }
}

@Composable
private fun DemoButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color(0xFF1E1E22),
            contentColor = Color(0xFF9C9CA3),
            disabledContainerColor = Color(0xFF141416),
            disabledContentColor = Color(0xFF55555C),
        ),
    ) {
        Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    }
}
