package dev.ringlab.app.design.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.ringlab.app.design.ChainLinkState
import dev.ringlab.app.design.ChainNode
import dev.ringlab.app.design.ChainNodeState
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType

/**
 * The gesture chain ring -> phone -> action (treatment 1d): where the chain breaks is visible. A node that works is
 * filled, a waiting one outlined, a broken one dashed; a link is solid, dotted (paused) or dashed (broken).
 * [nodes] has one more entry than [links].
 */
@Composable
fun ChainStatus(
    nodes: List<ChainNode>,
    links: List<ChainLinkState>,
    modifier: Modifier = Modifier,
    icons: List<ImageVector> = listOf(RlIcons.Ring, RlIcons.Phone, RlIcons.Bolt),
) {
    val c = Rl.colors
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        nodes.forEachIndexed { i, node ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(38.dp)
                        .then(
                            when (node.state) {
                                ChainNodeState.OK -> Modifier.background(c.ink, CircleShape)
                                ChainNodeState.WAITING -> Modifier.border(1.5.dp, c.ink2, CircleShape)
                                ChainNodeState.BROKEN -> Modifier.dashedBorder(c.ink3, 1.5.dp, 19.dp)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        icons.getOrElse(i) { RlIcons.Bolt }, contentDescription = null,
                        tint = if (node.state == ChainNodeState.OK) c.bg else c.ink2, modifier = Modifier.size(20.dp),
                    )
                }
                Text(
                    node.label, style = RlType.chipSmall, color = c.ink,
                    modifier = Modifier.padding(top = 6.dp), textAlign = TextAlign.Center,
                )
                Text(node.sub, style = RlType.secondarySmall, color = c.ink2, textAlign = TextAlign.Center)
            }
            if (i < nodes.lastIndex) {
                val link = links.getOrElse(i) { ChainLinkState.DASHED }
                Canvas(Modifier.padding(top = 18.dp).width(30.dp).height(2.dp)) {
                    val y = size.height / 2
                    val w = 2.dp.toPx()
                    when (link) {
                        ChainLinkState.SOLID -> drawLine(c.ink, Offset(0f, y), Offset(size.width, y), w)
                        ChainLinkState.DOTTED -> drawLine(
                            c.ink2, Offset(w / 2, y), Offset(size.width, y), w, cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(0.01f, 2 * w)),
                        )
                        ChainLinkState.DASHED -> drawLine(
                            c.ink3, Offset(0f, y), Offset(size.width, y), w,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3 * w, 2 * w)),
                        )
                    }
                }
            }
        }
    }
}
