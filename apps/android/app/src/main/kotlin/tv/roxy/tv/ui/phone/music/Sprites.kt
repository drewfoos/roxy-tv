package tv.roxy.tv.ui.phone.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import tv.roxy.tv.music.Sprite

/**
 * The themes' shapes (namida-themes.md §3), drawn once each into a small picture of its
 * cell's size: white on clear for the tinted ones (a particle's colour is laid on when it
 * is drawn), in their own colours for the pumpkin, the lanterns, the crescent and the
 * snowman. Described from the reference's geometry and drawn here (its art is not used).
 */
object Sprites {
    private val made = HashMap<Pair<Sprite, Int>, Bitmap>()

    /** [sprite]'s picture ([frame] for one that flaps). */
    @Synchronized
    fun of(sprite: Sprite, frame: Int = 0): Bitmap = made.getOrPut(sprite to frame) { draw(sprite, frame) }

    private fun paint(colour: Int = WHITE) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = colour }
    private fun stroke(width: Float, colour: Int = WHITE) = paint(colour).apply { style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private fun radial(cx: Float, cy: Float, r: Float, colours: IntArray, stops: FloatArray) = paint().apply { shader = RadialGradient(cx, cy, r, colours, stops, Shader.TileMode.CLAMP) }
    private fun cut() = paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private fun white(a: Float) = ((a * 255).toInt().coerceIn(0, 255) shl 24) or 0xFFFFFF
    private fun rgb(c: Int, a: Float = 1f) = ((a * 255).toInt().coerceIn(0, 255) shl 24) or (c and 0xFFFFFF)

    private const val WHITE = 0xFFFFFFFF.toInt()

    private fun draw(sprite: Sprite, frame: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(sprite.w, sprite.h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        when (sprite) {
            Sprite.DOT -> c.drawCircle(32f, 32f, 31f, radial(32f, 32f, 31f, intArrayOf(WHITE, WHITE, 0), floatArrayOf(0f, 0.92f, 1f)))
            Sprite.GLOW -> c.drawCircle(32f, 32f, 32f, radial(32f, 32f, 32f, intArrayOf(WHITE, white(0.4f), 0), floatArrayOf(0f, 0.4f, 1f)))
            Sprite.FLAKE -> flake(c)
            Sprite.SPARKLE -> sparkle(c)
            Sprite.LEAF -> leaf(c)
            Sprite.BULB -> {
                c.drawCircle(32f, 32f, 32f, radial(32f, 32f, 32f, intArrayOf(white(0.6f), white(0.2f), 0), floatArrayOf(0f, 0.45f, 1f)))
                c.drawCircle(32f, 32f, 11f, paint())
            }
            Sprite.PETAL -> petal(c)
            Sprite.STREAK -> c.drawLine(32f, 2f, 32f, 62f, stroke(3f).apply { shader = LinearGradient(32f, 2f, 32f, 62f, 0, WHITE, Shader.TileMode.CLAMP) })
            Sprite.BUBBLE -> {
                c.drawCircle(32f, 32f, 28f, radial(32f, 32f, 28f, intArrayOf(white(0.08f), white(0.25f), WHITE, 0), floatArrayOf(0f, 0.78f, 0.92f, 1f)))
                c.drawOval(RectF(18f, 16f, 30f, 24f), paint(white(0.85f)))
            }
            Sprite.BAT -> bat(c, lift = if (frame == 0) 1f else 0f)
            Sprite.GHOST -> ghost(c)
            Sprite.PUMPKIN -> pumpkin(c)
            Sprite.CRESCENT -> {
                c.drawCircle(64f, 64f, 64f, radial(64f, 64f, 64f, intArrayOf(rgb(0xFFE9A8, 0.33f), rgb(0xFFE9A8, 0.33f), 0), floatArrayOf(0f, 0.4f, 1f)))
                crescent(c, 64f, 64f, 42f, paint(rgb(0xFFE9A8)))
            }
            Sprite.SKULL -> skull(c)
            Sprite.SNOWMAN -> snowman(c)
            Sprite.JELLYFISH -> jellyfish(c)
            Sprite.FISH_RIGHT -> fish(c, mirrored = false)
            Sprite.FISH_LEFT -> fish(c, mirrored = true)
            Sprite.LANTERN -> lantern(c)
            Sprite.FANOUS -> fanous(c)
        }
        return bitmap
    }

    private fun flake(c: Canvas) {
        val p = stroke(3.4f)
        for (k in 0 until 6) {
            c.save()
            c.rotate(k * 60f, 32f, 32f)
            c.drawLine(32f, 32f, 32f, 6f, p)
            // Two branches 58% out, 9 long at 60 degrees to the arm.
            val by = 32f - 26f * 0.58f
            c.drawLine(32f, by, 32f - 9f * 0.866f, by - 9f * 0.5f, p)
            c.drawLine(32f, by, 32f + 9f * 0.866f, by - 9f * 0.5f, p)
            c.restore()
        }
    }

    private fun sparkle(c: Canvas) {
        c.drawCircle(32f, 32f, 30f, radial(32f, 32f, 30f, intArrayOf(white(0.44f), 0), floatArrayOf(0f, 1f)))
        val p = Path()
        val waist = 4.5f * 0.7071f
        p.moveTo(32f, 3f)
        p.lineTo(32f + waist, 32f - waist)
        p.lineTo(61f, 32f)
        p.lineTo(32f + waist, 32f + waist)
        p.lineTo(32f, 61f)
        p.lineTo(32f - waist, 32f + waist)
        p.lineTo(3f, 32f)
        p.lineTo(32f - waist, 32f - waist)
        p.close()
        c.drawPath(p, paint())
    }

    private fun leaf(c: Canvas) {
        val p = Path()
        p.moveTo(32f, 5f)
        p.cubicTo(52f, 14f, 60f, 40f, 32f, 56f)
        p.cubicTo(4f, 40f, 12f, 14f, 32f, 5f)
        p.close()
        c.drawPath(p, paint())
        val veins = stroke(2f, white(0.67f)).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        c.drawLine(32f, 12f, 32f, 52f, veins)
        c.drawLine(32f, 28f, 43f, 20f, veins)
        c.drawLine(32f, 38f, 21f, 30f, veins)
        c.drawLine(32f, 54f, 32f, 62f, stroke(2.6f))
    }

    private fun petal(c: Canvas) {
        val p = Path()
        p.moveTo(32f, 60f)
        p.cubicTo(10f, 44f, 14f, 12f, 27f, 5f)
        p.lineTo(32f, 13f)
        p.lineTo(37f, 5f)
        p.cubicTo(50f, 12f, 54f, 44f, 32f, 60f)
        p.close()
        c.drawPath(p, paint().apply { shader = LinearGradient(32f, 5f, 32f, 60f, WHITE, white(0.7f), Shader.TileMode.CLAMP) })
    }

    private fun bat(c: Canvas, lift: Float) {
        val p = paint()
        c.drawOval(RectF(54.5f, 52f, 73.5f, 84f), p)
        c.drawCircle(64f, 50f, 10f, p)
        for (side in listOf(-1f, 1f)) {
            val ear = Path()
            ear.moveTo(64f + side * 2f, 48f)
            ear.lineTo(64f + side * 11f, 48f)
            ear.lineTo(64f + side * 8f, 30f)
            ear.close()
            c.drawPath(ear, p)
            val shoulderY = if (lift > 0.5f) 60f else 62f
            val wing = Path()
            wing.moveTo(64f + side * 5f, shoulderY)
            wing.quadTo(64f + side * 30f, if (lift > 0.5f) 14f else 38f, 64f + side * 59f, if (lift > 0.5f) 34f else 84f)
            // Three scallops back to under the shoulder.
            val tipY = if (lift > 0.5f) 34f else 84f
            val endX = 64f + side * 8f
            val endY = shoulderY + 20f
            for (k in 1..3) {
                val fx = 64f + side * (59f - (59f - 8f) * k / 3f)
                val fy = tipY + (endY - tipY) * k / 3f
                val mx = 64f + side * (59f - (59f - 8f) * (k - 0.5f) / 3f)
                val my = tipY + (endY - tipY) * (k - 0.5f) / 3f - 8f
                wing.quadTo(mx, my, fx, fy)
            }
            wing.lineTo(endX, endY)
            wing.close()
            c.drawPath(wing, p)
        }
    }

    private fun ghost(c: Canvas) {
        val p = Path()
        p.moveTo(28f, 114f)
        p.lineTo(28f, 58f)
        p.cubicTo(28f, 6f, 100f, 6f, 100f, 58f)
        p.lineTo(100f, 114f)
        // A hem of three scallops.
        for (k in 1..3) {
            val x = 100f - 72f * k / 3f
            p.quadTo(x + 12f, 102f, x, 114f)
        }
        p.close()
        c.drawPath(p, paint())
        val hole = cut()
        c.drawOval(RectF(43.5f, 44.5f, 56.5f, 63.5f), hole)
        c.drawOval(RectF(71.5f, 44.5f, 84.5f, 63.5f), hole)
        c.drawOval(RectF(58.5f, 73f, 69.5f, 87f), hole)
    }

    private fun pumpkin(c: Canvas) {
        c.drawCircle(64f, 74f, 62f, radial(64f, 74f, 62f, intArrayOf(rgb(0xFFA63D, 0.33f), rgb(0xFFA63D, 0.33f), 0), floatArrayOf(0f, 0.45f, 1f)))
        val stem = Path()
        stem.moveTo(58f, 46f)
        stem.lineTo(58f, 40f)
        stem.quadTo(62f, 26f, 74f, 24f)
        stem.lineTo(76f, 28f)
        stem.quadTo(68f, 32f, 70f, 46f)
        stem.close()
        c.drawPath(stem, paint(rgb(0x5E7A2E)))
        c.drawOval(RectF(14f, 45f, 58f, 107f), paint(rgb(0xD9651A)))
        c.drawOval(RectF(70f, 45f, 114f, 107f), paint(rgb(0xD9651A)))
        c.drawOval(RectF(26f, 56f, 72f, 102f), paint(rgb(0xEE8125)))
        c.drawOval(RectF(56f, 56f, 102f, 102f), paint(rgb(0xEE8125)))
        c.drawOval(RectF(44f, 38.5f, 84f, 111.5f), paint(rgb(0xF79B3A)))
        val face = paint(rgb(0xFFE27A))
        for (side in listOf(-1f, 1f)) {
            val eye = Path()
            eye.moveTo(64f + side * 12f, 66f)
            eye.lineTo(64f + side * 30f, 66f)
            eye.lineTo(64f + side * 20f, 50f)
            eye.close()
            c.drawPath(eye, face)
        }
        val mouth = Path()
        mouth.moveTo(36f, 82f)
        var x = 36f
        var up = false
        while (x < 92f) {
            x += 7f
            mouth.lineTo(x.coerceAtMost(92f), if (up) 82f else 88f)
            up = !up
        }
        mouth.quadTo(64f, 124f, 36f, 82f)
        mouth.close()
        c.drawPath(mouth, face)
    }

    /** A disc of radius [r] less one of 0.905 r moved up and right: a crescent opening that way. */
    private fun crescent(c: Canvas, cx: Float, cy: Float, r: Float, p: Paint) {
        val outer = Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
        val inner = Path().apply { addCircle(cx + 0.43f * r, cy - 0.24f * r, 0.905f * r, Path.Direction.CW) }
        outer.op(inner, Path.Op.DIFFERENCE)
        c.drawPath(outer, p)
    }

    private fun skull(c: Canvas) {
        val p = paint()
        c.drawCircle(64f, 54f, 41f, p)
        c.drawRoundRect(RectF(42f, 70f, 86f, 114f), 11f, 11f, p)
        val hole = cut()
        c.drawOval(RectF(36f, 44f, 58f, 70f), hole)
        c.drawOval(RectF(70f, 44f, 92f, 70f), hole)
        val nose = Path()
        nose.moveTo(64f, 70f)
        nose.lineTo(71f, 84f)
        nose.lineTo(57f, 84f)
        nose.close()
        c.drawPath(nose, hole)
        val teeth = cut().apply { style = Paint.Style.STROKE; strokeWidth = 3f }
        c.drawLine(44f, 98f, 84f, 98f, teeth)
        for (tx in listOf(53f, 64f, 75f)) c.drawLine(tx, 92f, tx, 114f, teeth)
    }

    private fun snowman(c: Canvas) {
        val twig = stroke(3f, rgb(0x7A5232))
        c.drawLine(42f, 84f, 16f, 66f, twig)
        c.drawLine(22f, 70f, 18f, 60f, twig)
        c.drawLine(86f, 84f, 112f, 66f, twig)
        c.drawLine(106f, 70f, 110f, 60f, twig)
        val snow = paint(rgb(0xF7FBFF))
        val edge = stroke(2.4f, rgb(0xB9D3EA))
        c.drawCircle(64f, 94f, 30f, snow)
        c.drawCircle(64f, 94f, 30f, edge)
        c.drawCircle(64f, 50f, 21f, snow)
        c.drawCircle(64f, 50f, 21f, edge)
        val red = paint(rgb(0xE5484D))
        c.drawRect(RectF(45f, 64f, 83f, 74f), red)
        c.drawRect(RectF(72f, 70f, 82f, 92f), red)
        val coal = paint(rgb(0x2A2E38))
        c.drawRect(RectF(49f, 10f, 79f, 32f), coal)
        c.drawRect(RectF(40f, 29f, 88f, 35f), coal)
        c.drawRect(RectF(49f, 25f, 79f, 29f), red)
        c.drawCircle(57f, 46f, 2.6f, coal)
        c.drawCircle(71f, 46f, 2.6f, coal)
        c.drawCircle(64f, 88f, 3f, coal)
        c.drawCircle(64f, 100f, 3f, coal)
        val nose = Path()
        nose.moveTo(64f, 51f)
        nose.lineTo(82f, 55f)
        nose.lineTo(64f, 57f)
        nose.close()
        c.drawPath(nose, paint(rgb(0xF08A24)))
    }

    private fun jellyfish(c: Canvas) {
        c.drawCircle(64f, 48f, 62f, radial(64f, 48f, 62f, intArrayOf(white(0.35f), white(0.35f), 0), floatArrayOf(0f, 0.2f, 1f)))
        val tentacle = stroke(3f, white(0.6f))
        for ((k, x) in listOf(32f, 48f, 64f, 80f, 96f).withIndex()) {
            val end = if (k % 2 == 0) 112f else 122f
            val t = Path()
            t.moveTo(x, 60f)
            t.cubicTo(x + 7f, 60f + (end - 60f) / 3f, x - 7f, 60f + 2f * (end - 60f) / 3f, x, end)
            c.drawPath(t, tentacle)
        }
        val bell = Path()
        bell.moveTo(24f, 62f)
        bell.cubicTo(24f, 2f, 104f, 2f, 104f, 62f)
        for (k in 1..4) {
            val x = 104f - 80f * k / 4f
            bell.quadTo(x + 10f, 70f, x, 62f)
        }
        bell.close()
        c.drawPath(bell, paint().apply { shader = LinearGradient(64f, 14f, 64f, 70f, WHITE, white(0.6f), Shader.TileMode.CLAMP) })
    }

    private fun fish(c: Canvas, mirrored: Boolean) {
        if (mirrored) {
            c.save()
            c.scale(-1f, 1f, 64f, 32f)
        }
        val p = paint()
        c.drawOval(RectF(30f, 14f, 122f, 50f), p)
        val tail = Path()
        tail.moveTo(40f, 32f)
        tail.lineTo(6f, 8f)
        tail.quadTo(16f, 32f, 6f, 56f)
        tail.close()
        c.drawPath(tail, p)
        val fin = Path()
        fin.moveTo(62f, 17f)
        fin.quadTo(74f, -4f, 92f, 15f)
        fin.close()
        c.drawPath(fin, p)
        c.drawCircle(104f, 28f, 3.4f, cut())
        if (mirrored) c.restore()
    }

    private fun lantern(c: Canvas) {
        val gold = 0xFFB07A1E.toInt()
        c.drawLine(64f, 0f, 64f, 70f, stroke(2f, gold))
        c.drawCircle(64f, 76f, 6f, stroke(2.5f, gold))
        c.drawCircle(64f, 152f, 64f, radial(64f, 152f, 64f, intArrayOf(rgb(0xFFC65A, 0.4f), 0), floatArrayOf(0f, 1f)))
        val cap = Path()
        cap.moveTo(38f, 106f)
        cap.quadTo(64f, 74f, 90f, 106f)
        cap.close()
        c.drawPath(cap, paint(gold))
        val body = Path()
        body.moveTo(38f, 106f)
        body.lineTo(90f, 106f)
        body.lineTo(102f, 150f)
        body.lineTo(88f, 200f)
        body.lineTo(40f, 200f)
        body.lineTo(26f, 150f)
        body.close()
        c.drawPath(body, paint().apply { shader = RadialGradient(64f, 152f, 56f, intArrayOf(rgb(0xFFF3C4), rgb(0xFFC857), rgb(0xF08A24)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP) })
        val frame = stroke(3f, gold)
        c.drawPath(body, frame)
        c.drawLine(26f, 150f, 102f, 150f, frame)
        c.drawLine(64f, 106f, 64f, 200f, frame)
        c.drawLine(50f, 106f, 42f, 150f, frame)
        c.drawLine(42f, 150f, 52f, 200f, frame)
        c.drawLine(78f, 106f, 86f, 150f, frame)
        c.drawLine(86f, 150f, 76f, 200f, frame)
        val foot = Path()
        foot.moveTo(40f, 200f)
        foot.lineTo(88f, 200f)
        foot.lineTo(78f, 214f)
        foot.lineTo(50f, 214f)
        foot.close()
        c.drawPath(foot, paint(gold))
        c.drawLine(64f, 214f, 64f, 234f, stroke(2f, gold))
        c.drawOval(RectF(59.5f, 233.5f, 68.5f, 250.5f), paint(gold))
    }

    private fun fanous(c: Canvas) {
        val metal = paint().apply { shader = LinearGradient(20f, 0f, 108f, 0f, intArrayOf(0xFF9C6B1C.toInt(), 0xFFFFE08A.toInt(), 0xFFD9A441.toInt(), 0xFF9C6B1C.toInt()), floatArrayOf(0f, 0.35f, 0.6f, 1f), Shader.TileMode.CLAMP) }
        val light = 0xFFFFE9A8.toInt()
        c.drawLine(64f, 0f, 64f, 40f, stroke(2f, 0xFF9C6B1C.toInt()))
        c.drawCircle(64f, 49f, 8f, stroke(2.5f, 0xFFD9A441.toInt()))
        c.drawCircle(64f, 61f, 3.5f, metal)
        c.drawCircle(64f, 162f, 64f, radial(64f, 162f, 64f, intArrayOf(rgb(0xFFC65A, 0.35f), 0), floatArrayOf(0f, 1f)))
        val dome = Path()
        dome.moveTo(32f, 106f)
        dome.cubicTo(32f, 84f, 60f, 80f, 64f, 63f)
        dome.cubicTo(68f, 80f, 96f, 84f, 96f, 106f)
        dome.close()
        c.drawPath(dome, metal)
        crescent(c, 64f, 88f, 7f, paint(light))
        c.drawRoundRect(RectF(24f, 104f, 104f, 113f), 3f, 3f, metal)
        for (k in 0 until 7) c.drawCircle(30f + k * 11.3f, 115f, 4.5f, metal)
        // The glass: navy, lit from its foot.
        c.save()
        c.clipRect(30f, 116f, 98f, 206f)
        c.drawRect(30f, 116f, 98f, 206f, paint().apply { shader = LinearGradient(0f, 116f, 0f, 206f, 0xFF14204F.toInt(), 0xFF2A4594.toInt(), Shader.TileMode.CLAMP) })
        c.drawCircle(64f, 206f, 72f, radial(64f, 206f, 72f, intArrayOf(rgb(0xFFC65A, 0.7f), 0), floatArrayOf(0f, 1f)))
        c.restore()
        val lit = paint(light)
        crescent(c, 64f, 138f, 11f, lit)
        c.drawCircle(70f, 132f, 1.6f, lit)
        c.drawCircle(64f, 189f, 9f, lit)
        c.drawRect(55f, 190f, 73f, 204f, lit)
        for (side in listOf(-1f, 1f)) {
            val mx = 64f + side * 14.5f
            c.drawRect(mx - 2f, 172f, mx + 2f, 204f, lit)
            val spire = Path()
            spire.moveTo(mx - 2f, 172f)
            spire.lineTo(mx, 167f)
            spire.lineTo(mx + 2f, 172f)
            spire.close()
            c.drawPath(spire, lit)
            crescent(c, 64f + side * 25f, 146f, 5f, lit)
        }
        val frame = stroke(2.5f, 0xFFD9A441.toInt())
        c.drawRect(30f, 116f, 98f, 206f, frame)
        c.drawLine(48f, 116f, 48f, 206f, frame)
        c.drawLine(80f, 116f, 80f, 206f, frame)
        val base = Path()
        base.moveTo(30f, 206f)
        base.lineTo(98f, 206f)
        base.lineTo(108f, 224f)
        base.lineTo(20f, 224f)
        base.close()
        c.drawPath(base, metal)
        c.drawRect(18f, 224f, 110f, 230f, metal)
        val vent = cut()
        for (k in 0 until 8) c.drawCircle(26f + k * 11f, 227f, 1.5f, vent)
        for (fx in listOf(26f, 64f, 102f)) c.drawRect(fx - 3f, 230f, fx + 3f, 238f, metal)
    }
}
