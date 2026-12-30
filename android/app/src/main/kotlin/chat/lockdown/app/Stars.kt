package chat.lockdown.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope

/** Star positions of the brand's sky: x, y (0..1 of the area), radius in dp, alpha, 1 for a four-point spark. */
private val STARS = floatArrayOf(
    0.6182f, 0.7376f, 8.3f, 0.93f, 1f, 0.9058f, 0.0373f, 8.3f, 0.91f, 1f, 0.8854f, 0.12f, 5.86f, 0.89f, 1f,
    0.5711f, 0.0216f, 5.98f, 0.98f, 1f, 0.7553f, 0.1656f, 5.49f, 0.9f, 1f, 0.1413f, 0.0105f, 5.73f, 0.8f, 1f,
    0.9434f, 0.5386f, 5.72f, 0.99f, 1f, 0.6833f, 0.9584f, 6.05f, 0.84f, 1f, 0.6711f, 0.3408f, 1.7f, 0.59f, 0f,
    0.3231f, 0.4815f, 0.86f, 0.84f, 0f, 0.0415f, 0.7455f, 0.82f, 0.74f, 0f, 0.0643f, 0.1864f, 1.02f, 0.73f, 0f,
    0.107f, 0.3435f, 1.81f, 0.52f, 0f, 0.1626f, 0.6859f, 0.98f, 0.37f, 0f, 0.2476f, 0.5923f, 1.3f, 0.56f, 0f,
    0.4549f, 0.9906f, 1.87f, 0.58f, 0f, 0.1051f, 0.2763f, 1.75f, 0.53f, 0f, 0.775f, 0.7701f, 1.53f, 0.73f, 0f,
    0.4862f, 0.765f, 1.12f, 0.82f, 0f, 0.5451f, 0.2551f, 1.31f, 0.76f, 0f, 0.3558f, 0.8368f, 1.56f, 0.84f, 0f,
    0.1791f, 0.8307f, 1.32f, 0.7f, 0f, 0.7694f, 0.5795f, 1.26f, 0.66f, 0f, 0.7641f, 0.6344f, 0.83f, 0.43f, 0f,
    0.385f, 0.6098f, 1.06f, 0.8f, 0f, 0.4136f, 0.1219f, 1.21f, 0.37f, 0f, 0.6092f, 0.1019f, 1.17f, 0.64f, 0f,
    0.1231f, 0.5647f, 0.95f, 0.66f, 0f, 0.876f, 0.378f, 1.05f, 0.5f, 0f, 0.7709f, 0.2501f, 0.97f, 0.84f, 0f,
    0.6393f, 0.6021f, 0.93f, 0.73f, 0f, 0.3665f, 0.7408f, 0.84f, 0.48f, 0f, 0.4573f, 0.9093f, 1.4f, 0.36f, 0f,
    0.7675f, 0.429f, 1.58f, 0.67f, 0f, 0.1566f, 0.4788f, 1.35f, 0.52f, 0f, 0.6934f, 0.0568f, 1.04f, 0.67f, 0f,
    0.5964f, 0.4897f, 1.21f, 0.38f, 0f, 0.107f, 0.1314f, 1.06f, 0.79f, 0f, 0.4813f, 0.3263f, 0.83f, 0.71f, 0f,
    0.9544f, 0.6622f, 0.95f, 0.66f, 0f, 0.36f, 0.2397f, 1.48f, 0.52f, 0f, 0.7502f, 0.0092f, 1.78f, 0.66f, 0f,
    0.6403f, 0.4319f, 0.81f, 0.38f, 0f, 0.8833f, 0.4914f, 0.86f, 0.47f, 0f, 0.5687f, 0.3788f, 1.6f, 0.81f, 0f,
    0.2347f, 0.1224f, 0.9f, 0.74f, 0f, 0.9371f, 0.724f, 1.09f, 0.76f, 0f, 0.2939f, 0.0711f, 1.41f, 0.36f, 0f,
    0.2415f, 0.4302f, 1.16f, 0.36f, 0f, 0.5811f, 0.8212f, 0.9f, 0.62f, 0f, 0.4367f, 0.4424f, 1.83f, 0.62f, 0f,
    0.9636f, 0.8342f, 1.48f, 0.55f, 0f, 0.3813f, 0.0187f, 1.45f, 0.44f, 0f, 0.3194f, 0.3849f, 1.57f, 0.55f, 0f,
    0.3944f, 0.1837f, 1.79f, 0.81f, 0f, 0.9102f, 0.2338f, 1.72f, 0.59f, 0f, 0.4602f, 0.6774f, 0.89f, 0.55f, 0f,
    0.0371f, 0.8225f, 1.46f, 0.42f, 0f, 0.2468f, 0.9128f, 0.83f, 0.44f, 0f, 0.1262f, 0.0717f, 0.9f, 0.38f, 0f
)

/** Draws the stars, leaving out any for which [skip] is true, so none sits behind text or the logo. */
fun DrawScope.stars(skip: (Offset) -> Boolean = { false }) {
    for (i in STARS.indices step 5) {
        val at = Offset(STARS[i] * size.width, STARS[i + 1] * size.height)
        if (skip(at)) continue
        val c = Color.White.copy(alpha = STARS[i + 3]); val r = STARS[i + 2] * density
        if (STARS[i + 4] == 0f) drawCircle(c, r, at) else drawPath(Path().apply {
            val k = r * .16f
            moveTo(at.x, at.y - r); quadraticTo(at.x + k, at.y - k, at.x + r, at.y); quadraticTo(at.x + k, at.y + k, at.x, at.y + r)
            quadraticTo(at.x - k, at.y + k, at.x - r, at.y); quadraticTo(at.x - k, at.y - k, at.x, at.y - r); close()
        }, c)
    }
}
