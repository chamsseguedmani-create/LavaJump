package com.example.lavajump;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.Random;

/**
 * Lava Jump (Android version).
 * Rules: bounce on platforms, climb away from the rising lava.
 * Every 20 seconds there is an 80% chance the lava speeds up;
 * as a trade-off you move faster too.
 * Touch: hold the left or right half of the screen to move. Tap to start/restart.
 */
public class GameView extends View {

    // ===== Tunable settings =====
    static final float W = 420f;                       // logical width (height adapts to the phone)
    static final double GRAVITY = 1500, JUMP_V = -760;
    static final int PW = 34, PH = 34, PLAT_W = 72, PLAT_H = 14;

    static final double EVENT_INTERVAL = 20.0;         // seconds between lava checks
    static final double EVENT_CHANCE = 0.80;           // 80% chance lava speeds up
    static final double LAVA_START = 35, LAVA_STEP = 12, LAVA_MAX = 220;
    static final double MOVE_BASE = 300, MOVE_STEP = 1.06, MOVE_MAX = 520;
    static final double DEATH_ANIM = 1.2, DEATH_TOTAL = 1.5;
    static final double LAVA_MAX_LEAD = 300;
    static final float TOP_PAD = 34f;                  // room for the status bar / notch

    enum State { READY, PLAYING, DYING, OVER }
    enum PType { NORMAL, MOVING, BREAKABLE }

    static class Platform {
        double x, y, w = PLAT_W, dir, speed, fallV;
        PType type = PType.NORMAL;
        boolean solid = true;
    }

    static class Particle {
        double x, y, vx, vy, life, max, size;
    }

    private final Random rnd = new Random();
    private final ArrayList<Platform> platforms = new ArrayList<>();
    private final ArrayList<Particle> particles = new ArrayList<>();
    private final SharedPreferences prefs;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private Shader bgShader, lavaShader, glowShader;

    private float H = 0, scale = 1f;
    private State state = State.READY;
    private boolean touchLeft, touchRight, faceRight = true;
    private double px, py, vy, startPy, minPy;
    private double camY, lavaY, lavaSpeed, moveSpeed, lavaPhase;
    private double gameTime, nextEvent, topY, deathT;
    private PType lastType;
    private int score, best;
    private String msg = "";
    private double msgT;
    private int msgColor = Color.WHITE;
    private long lastNano;

    public GameView(Context context) {
        super(context);
        prefs = context.getSharedPreferences("lavajump", Context.MODE_PRIVATE);
        best = prefs.getInt("best", 0);
        tp.setTypeface(Typeface.DEFAULT_BOLD);
        lastNano = System.nanoTime();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        scale = w / W;
        H = h / scale;
        bgShader = new LinearGradient(0, 0, 0, H, Color.rgb(20, 24, 60), Color.rgb(75, 30, 70), Shader.TileMode.CLAMP);
        lavaShader = new LinearGradient(0, 0, 0, 170, Color.rgb(255, 150, 30), Color.rgb(150, 20, 10), Shader.TileMode.CLAMP);
        glowShader = new LinearGradient(0, -100, 0, 0, Color.argb(0, 255, 100, 20), Color.argb(120, 255, 100, 20), Shader.TileMode.CLAMP);
        reset();
    }

    // ===== Setup =====
    private void reset() {
        platforms.clear();
        particles.clear();
        camY = 0;
        lavaSpeed = LAVA_START;
        moveSpeed = MOVE_BASE;
        gameTime = 0;
        nextEvent = EVENT_INTERVAL;
        score = 0;
        msg = "";
        msgT = 0;
        deathT = 0;

        Platform ground = new Platform();
        ground.x = 0;
        ground.w = W;
        ground.y = H - 60;
        platforms.add(ground);
        topY = ground.y;
        lastType = PType.NORMAL;

        px = W / 2.0 - PW / 2.0;
        py = ground.y - PH;
        vy = 0;
        startPy = py;
        minPy = py;
        lavaY = H + 150;
        generatePlatforms();
        state = State.READY;
    }

    private void startGame() {
        state = State.PLAYING;
        vy = JUMP_V;
    }

    private void tryStart() {
        if (state == State.READY) startGame();
        else if (state == State.OVER && deathT > DEATH_TOTAL + 0.4) {
            reset();
            startGame();
        }
    }

    private void generatePlatforms() {
        while (topY > camY - 300) {
            double diff = Math.min(1.0, (startPy - topY) / 6000.0);
            double gap = 55 + rnd.nextDouble() * (60 + 45 * diff);   // max jump height is ~192
            topY -= gap;

            double movingChance = 0.08 + 0.20 * diff;
            double breakChance = 0.08 + 0.17 * diff;
            double r = rnd.nextDouble();
            PType t = PType.NORMAL;
            if (r < movingChance) t = PType.MOVING;
            else if (r < movingChance + breakChance && lastType != PType.BREAKABLE) t = PType.BREAKABLE;

            Platform pl = new Platform();
            pl.type = t;
            pl.x = rnd.nextDouble() * (W - PLAT_W);
            pl.y = topY;
            if (t == PType.MOVING) {
                pl.dir = rnd.nextBoolean() ? 1 : -1;
                pl.speed = 60 + rnd.nextDouble() * 60;
            }
            lastType = t;
            platforms.add(pl);
        }
    }

    // ===== Game loop (driven by onDraw) =====
    @Override
    protected void onDraw(Canvas c) {
        if (H <= 0) return;
        long now = System.nanoTime();
        double dt = Math.min(0.033, (now - lastNano) / 1e9);
        lastNano = now;

        step(dt);

        c.save();
        c.scale(scale, scale);
        render(c);
        c.restore();

        postInvalidateOnAnimation();
    }

    private void step(double dt) {
        lavaPhase += dt;
        if (msgT > 0) msgT -= dt;
        if (state == State.PLAYING) update(dt);
        else if (state == State.DYING) updateDying(dt);
        else if (state == State.OVER) deathT += dt;
        updateParticles(dt);
    }

    private void update(double dt) {
        gameTime += dt;

        // Lava check every 20 seconds: 80% chance it speeds up (and you do too)
        while (gameTime >= nextEvent) {
            nextEvent += EVENT_INTERVAL;
            if (rnd.nextDouble() < EVENT_CHANCE) {
                lavaSpeed = Math.min(LAVA_MAX, lavaSpeed + LAVA_STEP);
                moveSpeed = Math.min(MOVE_MAX, moveSpeed * MOVE_STEP);
                showMsg("LAVA SPEED UP!  You move faster too", Color.rgb(255, 140, 70));
            } else {
                showMsg("The lava stays calm... for now", Color.rgb(130, 225, 255));
            }
        }

        // Horizontal movement (wraps around the screen)
        double dir = (touchRight ? 1 : 0) - (touchLeft ? 1 : 0);
        if (dir > 0) faceRight = true;
        if (dir < 0) faceRight = false;
        px += dir * moveSpeed * dt;
        if (px + PW < 0) px = W;
        if (px > W) px = -PW;

        // Moving / falling platforms
        for (Platform pl : platforms) {
            if (pl.type == PType.MOVING && pl.solid) {
                pl.x += pl.dir * pl.speed * dt;
                if (pl.x < 0) { pl.x = 0; pl.dir = 1; }
                if (pl.x > W - pl.w) { pl.x = W - pl.w; pl.dir = -1; }
            }
            if (!pl.solid) {
                pl.fallV += GRAVITY * 0.6 * dt;
                pl.y += pl.fallV * dt;
            }
        }

        // Vertical movement + landing
        double oldFeet = py + PH;
        vy += GRAVITY * dt;
        py += vy * dt;
        double feet = py + PH;
        if (vy > 0) {
            for (Platform pl : platforms) {
                if (!pl.solid) continue;
                boolean overlapX = px + PW - 6 > pl.x && px + 6 < pl.x + pl.w;
                if (overlapX && oldFeet <= pl.y + 2 && feet >= pl.y) {
                    py = pl.y - PH;
                    vy = JUMP_V;
                    if (pl.type == PType.BREAKABLE) pl.solid = false;   // crumbles after one bounce
                    break;
                }
            }
        }

        // Camera only moves up
        double target = py - H * 0.4;
        if (target < camY) camY = target;

        // Score = height climbed
        minPy = Math.min(minPy, py);
        score = (int) ((startPy - minPy) / 10);

        // Lava rises
        lavaY -= lavaSpeed * dt;
        double maxLavaY = camY + H + LAVA_MAX_LEAD;
        if (lavaY > maxLavaY) lavaY = maxLavaY;

        // Endless generation + cleanup
        generatePlatforms();
        Iterator<Platform> it = platforms.iterator();
        while (it.hasNext()) {
            if (it.next().y - camY > H + 120) it.remove();
        }

        if (py + PH > lavaY) startDeath();
    }

    // ===== Death animation =====
    private void startDeath() {
        state = State.DYING;
        deathT = 0;
        if (score > best) {
            best = score;
            prefs.edit().putInt("best", best).apply();
        }
        double cx = px + PW / 2.0, cy = py + PH / 2.0;
        for (int i = 0; i < 45; i++) spawnParticle(cx, cy);
    }

    private void updateDying(double dt) {
        deathT += dt;
        py += 110 * dt;                       // the player sinks into the lava
        lavaY -= lavaSpeed * 0.3 * dt;
        if (deathT < 1.0 && rnd.nextDouble() < 0.7) {
            spawnParticle(px + PW / 2.0 + (rnd.nextDouble() - 0.5) * 30, lavaY);
        }
        if (deathT >= DEATH_TOTAL) state = State.OVER;
    }

    private void spawnParticle(double x, double y) {
        Particle pt = new Particle();
        pt.x = x;
        pt.y = y;
        pt.vx = (rnd.nextDouble() - 0.5) * 500;
        pt.vy = -(150 + rnd.nextDouble() * 600);
        pt.max = pt.life = 0.6 + rnd.nextDouble() * 0.9;
        pt.size = 4 + rnd.nextDouble() * 7;
        particles.add(pt);
    }

    private void updateParticles(double dt) {
        Iterator<Particle> it = particles.iterator();
        while (it.hasNext()) {
            Particle pt = it.next();
            pt.vy += 700 * dt;
            pt.x += pt.vx * dt;
            pt.y += pt.vy * dt;
            pt.life -= dt;
            if (pt.life <= 0) it.remove();
        }
    }

    private void showMsg(String text, int color) {
        msg = text;
        msgColor = color;
        msgT = 3.0;
    }

    // ===== Drawing =====
    private void fill(int color) {
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setColor(color);
    }

    private void text(Canvas c, String t, float x, float y, float size, int color, Paint.Align align) {
        tp.setTextSize(size);
        tp.setTextAlign(align);
        tp.setColor(Color.argb(170, 0, 0, 0));
        c.drawText(t, x + 1.5f, y + 1.5f, tp);
        tp.setColor(color);
        c.drawText(t, x, y, tp);
    }

    private static int shade(int color, float f) {
        return Color.rgb(Math.min(255, (int) (Color.red(color) * f)),
                Math.min(255, (int) (Color.green(color) * f)),
                Math.min(255, (int) (Color.blue(color) * f)));
    }

    private void render(Canvas c) {
        // Screen shake while dying
        float shakeX = 0, shakeY = 0;
        if (state == State.DYING && deathT < 0.8) {
            double mag = 9 * (1 - deathT / 0.8);
            shakeX = (float) ((rnd.nextDouble() - 0.5) * 2 * mag);
            shakeY = (float) ((rnd.nextDouble() - 0.5) * 2 * mag);
        }
        c.save();
        c.translate(shakeX, shakeY);

        // Background
        p.setStyle(Paint.Style.FILL);
        p.setShader(bgShader);
        c.drawRect(-20, -20, W + 20, H + 20, p);
        p.setShader(null);

        // Stars (slow parallax)
        fill(Color.argb(120, 255, 255, 255));
        int hInt = Math.max(1, (int) H);
        for (int i = 0; i < 45; i++) {
            int sx = (i * 97 + 13) % (int) W;
            double sy = ((i * 181 + 57) % hInt) - camY * 0.2 * (1 + (i % 3) * 0.5);
            sy = ((sy % H) + H) % H;
            float s = 1 + (i % 3);
            c.drawRect(sx, (float) sy, sx + s, (float) sy + s, p);
        }

        drawPlatforms(c);
        drawPlayer(c);          // drawn before the lava so the player can sink into it
        drawLava(c);
        drawParticles(c);
        drawDangerGlow(c);
        c.restore();

        drawDeathFlash(c);
        drawHud(c);

        if (state == State.READY) {
            float y = H * 0.27f;
            text(c, "LAVA JUMP", W / 2, y, 46, Color.WHITE, Paint.Align.CENTER);
            text(c, "Touch: hold the left / right side", W / 2, y + 55, 17, Color.rgb(220, 220, 220), Paint.Align.CENTER);
            text(c, "Every 20s: 80% chance the lava speeds up", W / 2, y + 90, 15, Color.rgb(255, 170, 110), Paint.Align.CENTER);
            text(c, "...and so do you!", W / 2, y + 112, 15, Color.rgb(255, 170, 110), Paint.Align.CENTER);
            text(c, "Tap to start", W / 2, y + 165, 24, Color.WHITE, Paint.Align.CENTER);
            drawTouchHints(c, y + 200);
        } else if (state == State.OVER) {
            float top = H * 0.30f;
            fill(Color.argb(150, 0, 0, 0));
            rect.set(50, top, W - 50, top + 220);
            c.drawRoundRect(rect, 24, 24, p);
            text(c, "Burned!", W / 2, top + 55, 40, Color.rgb(255, 120, 80), Paint.Align.CENTER);
            text(c, "Score: " + score + "    Best: " + best, W / 2, top + 105, 22, Color.WHITE, Paint.Align.CENTER);
            text(c, "Time: " + (int) gameTime + "s", W / 2, top + 138, 18, Color.rgb(220, 220, 220), Paint.Align.CENTER);
            text(c, "Tap to try again", W / 2, top + 190, 20, Color.WHITE, Paint.Align.CENTER);
        }
    }

    private void drawTouchHints(Canvas c, float top) {
        fill(Color.argb(40, 255, 255, 255));
        rect.set(10, top, W / 2 - 5, top + 90);
        c.drawRoundRect(rect, 22, 22, p);
        rect.set(W / 2 + 5, top, W - 10, top + 90);
        c.drawRoundRect(rect, 22, 22, p);

        fill(Color.argb(140, 255, 255, 255));
        float cy = top + 45, lx = W / 4, rx = 3 * W / 4;
        path.rewind();
        path.moveTo(lx + 14, cy - 18);
        path.lineTo(lx + 14, cy + 18);
        path.lineTo(lx - 14, cy);
        path.close();
        c.drawPath(path, p);
        path.rewind();
        path.moveTo(rx - 14, cy - 18);
        path.lineTo(rx - 14, cy + 18);
        path.lineTo(rx + 14, cy);
        path.close();
        c.drawPath(path, p);
    }

    private void drawPlatforms(Canvas c) {
        for (Platform pl : platforms) {
            float sx = (float) pl.x, sy = (float) (pl.y - camY), sw = (float) pl.w;
            if (sy < -30 || sy > H + 30) continue;
            int col;
            switch (pl.type) {
                case MOVING:    col = Color.rgb(80, 160, 240); break;
                case BREAKABLE: col = Color.rgb(190, 130, 80); break;
                default:        col = Color.rgb(90, 200, 90);  break;
            }
            fill(col);
            rect.set(sx, sy, sx + sw, sy + PLAT_H);
            c.drawRoundRect(rect, 10, 10, p);

            fill(shade(col, 1.25f));
            rect.set(sx + 3, sy + 2, sx + sw - 3, sy + 6);
            c.drawRoundRect(rect, 4, 4, p);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(shade(col, 0.45f));
            rect.set(sx, sy, sx + sw, sy + PLAT_H);
            c.drawRoundRect(rect, 10, 10, p);
            if (pl.type == PType.BREAKABLE) {
                c.drawLine(sx + sw / 3, sy, sx + sw / 3 + 6, sy + PLAT_H, p);
                c.drawLine(sx + 2 * sw / 3, sy, sx + 2 * sw / 3 - 6, sy + PLAT_H, p);
            }
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void drawLava(Canvas c) {
        float ly = (float) (lavaY - camY);
        if (ly > H + 60) return;

        c.save();
        c.translate(0, ly);

        // Glow above the lava
        p.setStyle(Paint.Style.FILL);
        p.setShader(glowShader);
        c.drawRect(0, -100, W, 0, p);

        float bottom = H - ly + 40;
        path.rewind();
        path.moveTo(0, bottom);
        for (int x = 0; x <= W; x += 8) {
            double wave = Math.sin(x * 0.04 + lavaPhase * 2) * 5 + Math.sin(x * 0.09 - lavaPhase * 3) * 3;
            path.lineTo(x, (float) wave);
        }
        path.lineTo(W, bottom);
        path.close();
        p.setShader(lavaShader);
        c.drawPath(path, p);
        p.setShader(null);

        c.restore();
    }

    private void drawPlayer(Canvas c) {
        boolean dying = state == State.DYING;
        if (state == State.OVER || (dying && deathT > DEATH_ANIM)) return;
        double t = dying ? Math.min(1.0, deathT / DEATH_ANIM) : 0;

        c.save();
        c.translate((float) (px + PW / 2.0), (float) (py - camY + PH / 2.0));
        if (dying) {
            c.rotate((float) Math.toDegrees(t * 7));                // spin
            float s = (float) Math.max(0.05, 1 - 0.9 * t);          // shrink
            c.scale(s, s);
        } else {
            float stretch = (float) Math.max(-0.15, Math.min(0.15, -vy / 6000.0));
            c.scale(1 - stretch, 1 + stretch);
        }

        // Body: turns from green to charred black while dying
        fill(Color.rgb((int) (150 - 120 * t), (int) (235 - 205 * t), (int) (90 - 60 * t)));
        rect.set(-PW / 2f, -PH / 2f, PW / 2f, PH / 2f);
        c.drawRoundRect(rect, 18, 18, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(Color.rgb(60, 110, 40));
        c.drawRoundRect(rect, 18, 18, p);

        int ex = faceRight ? 3 : -3;
        if (dying) {
            p.setStrokeWidth(2f);
            p.setColor(Color.WHITE);
            c.drawLine(-11 + ex, -9, -3 + ex, -1, p);
            c.drawLine(-3 + ex, -9, -11 + ex, -1, p);
            c.drawLine(3 + ex, -9, 11 + ex, -1, p);
            c.drawLine(11 + ex, -9, 3 + ex, -1, p);
            rect.set(-6 + ex, 6, 6 + ex, 14);
            c.drawArc(rect, 200, 140, false, p);                    // frown
        } else {
            fill(Color.WHITE);
            rect.set(-11 + ex, -9, -1 + ex, 2);
            c.drawOval(rect, p);
            rect.set(1 + ex, -9, 11 + ex, 2);
            c.drawOval(rect, p);
            fill(Color.BLACK);
            int pupil = faceRight ? 3 : 0;
            rect.set(-9 + ex + pupil, -5, -5 + ex + pupil, 0);
            c.drawOval(rect, p);
            rect.set(3 + ex + pupil, -5, 7 + ex + pupil, 0);
            c.drawOval(rect, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(Color.rgb(60, 110, 40));
            rect.set(-6 + ex, 3, 6 + ex, 11);
            c.drawArc(rect, 20, 140, false, p);                     // smile
        }
        p.setStyle(Paint.Style.FILL);
        c.restore();
    }

    private void drawParticles(Canvas c) {
        for (Particle pt : particles) {
            double f = Math.max(0, pt.life / pt.max);
            fill(Color.argb((int) (255 * f), 255, (int) (60 + 170 * f), (int) (20 * f)));
            float s = (float) Math.max(2, pt.size * f + 1);
            float x = (float) pt.x, y = (float) (pt.y - camY);
            c.drawRect(x - s / 2, y - s / 2, x + s / 2, y + s / 2, p);
        }
    }

    private void drawDangerGlow(Canvas c) {
        if (state != State.PLAYING) return;
        double dist = lavaY - (py + PH);
        if (dist < 200) {
            int alpha = (int) (Math.max(0, Math.min(1, (200 - dist) / 200)) * 90);
            p.setShader(null);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(14);
            p.setColor(Color.argb(alpha, 255, 40, 20));
            c.drawRect(0, 0, W, H, p);
            p.setStyle(Paint.Style.FILL);
        }
    }

    private void drawDeathFlash(Canvas c) {
        if (state == State.DYING && deathT < 0.5) {
            int a = (int) (150 * (1 - deathT / 0.5));
            fill(Color.argb(a, 255, 60, 20));
            c.drawRect(0, 0, W, H, p);
        }
    }

    private void drawHud(Canvas c) {
        text(c, "Score: " + score, 12, TOP_PAD + 26, 22, Color.WHITE, Paint.Align.LEFT);
        text(c, "Best: " + best, W - 12, TOP_PAD + 26, 22, Color.rgb(255, 220, 120), Paint.Align.RIGHT);
        text(c, "Lava speed: " + (int) lavaSpeed + " px/s", 12, TOP_PAD + 48, 13, Color.rgb(255, 160, 100), Paint.Align.LEFT);
        text(c, "Your speed: " + (int) (moveSpeed / MOVE_BASE * 100) + "%", 12, TOP_PAD + 66, 13, Color.rgb(160, 235, 120), Paint.Align.LEFT);

        // Countdown bar to the next lava check
        if (state == State.PLAYING) {
            double frac = 1.0 - (nextEvent - gameTime) / EVENT_INTERVAL;
            float bw = 120, bx = W - 12 - bw, by = TOP_PAD + 38;
            fill(Color.argb(120, 0, 0, 0));
            rect.set(bx, by, bx + bw, by + 10);
            c.drawRoundRect(rect, 8, 8, p);
            fill(Color.rgb(255, 130, 50));
            rect.set(bx, by, bx + (float) (bw * Math.max(0, Math.min(1, frac))), by + 10);
            c.drawRoundRect(rect, 8, 8, p);
            text(c, "next lava check", W - 12, by + 26, 11, Color.rgb(230, 230, 230), Paint.Align.RIGHT);
        }

        if (msgT > 0) {
            int alpha = (int) (255 * Math.min(1.0, msgT));
            int col = Color.argb(alpha, Color.red(msgColor), Color.green(msgColor), Color.blue(msgColor));
            text(c, msg, W / 2, TOP_PAD + 120, 19, col, Paint.Align.CENTER);
        }
    }

    // ===== Touch =====
    // Hold the left half to move left, the right half to move right (multi-touch aware).
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        boolean l = false, r = false;

        if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) {
            int skip = (action == MotionEvent.ACTION_POINTER_UP) ? e.getActionIndex() : -1;
            for (int i = 0; i < e.getPointerCount(); i++) {
                if (i == skip) continue;
                if (e.getX(i) < getWidth() / 2f) l = true;
                else r = true;
            }
        }
        touchLeft = l;
        touchRight = r;

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            tryStart();
        }
        return true;
    }
}
