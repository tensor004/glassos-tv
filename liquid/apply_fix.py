import sys
root = sys.argv[1]
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/Setup.kt"
s = open(p).read()
a = "val tw = (panelW - dpi(68f) - dpi(28f) - (cols - 1) * dpi(18f)) / cols"
if s.count(a) != 1:
    print("PATCH FAILED in Setup.kt (grid width)"); sys.exit(1)
# The setup column has 90dp of padding on each side, so the tiles must fit panelW - 180dp (they were cut off at the right).
s = s.replace(a, "val tw = (panelW - dpi(180f) - dpi(28f) - dpi(8f) - (cols - 1) * dpi(18f)) / cols")
open(p, "w").write(s)
print("Setup grid width: applied")

# --- Home: the app lists wait for the opening screen ---
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/HomeScreen.kt"
s = open(p).read()
a = "ui { if (token == appsToken) applyApps(list) }"
if s.count(a) != 1:
    print("PATCH FAILED in HomeScreen.kt (applyApps)"); sys.exit(1)
s = s.replace(a, "ui { Splash.whenIdle { if (token == appsToken) applyApps(list) } }")
open(p, "w").write(s)
print("Home: app lists wait for the opening screen")

# --- Two more icons for the settings categories (Apps: grid, About: info) ---
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/ControlCenter.kt"
s = open(p).read()
a = "MEMORY, SPARKLE, SUN }"
if s.count(a) != 1:
    print("PATCH FAILED in ControlCenter.kt (Glyph enum)"); sys.exit(1)
s = s.replace(a, "MEMORY, SPARKLE, SUN, GRID, INFO }")
b = "            Glyph.SUN -> {\n"
if s.count(b) != 1:
    print("PATCH FAILED in ControlCenter.kt (Glyph draw)"); sys.exit(1)
s = s.replace(b, """            Glyph.GRID -> {
                for (i in 0..1) for (j in 0..1) {
                    val x = cx + (i - 0.5f) * h * 1.0f
                    val y = cy + (j - 0.5f) * h * 1.0f
                    r.set(x - h * 0.36f, y - h * 0.36f, x + h * 0.36f, y + h * 0.36f)
                    c.drawRoundRect(r, h * 0.14f, h * 0.14f, p)
                }
            }
            Glyph.INFO -> {
                c.drawCircle(cx, cy, h * 0.86f, p)
                c.drawLine(cx, cy - h * 0.06f, cx, cy + h * 0.46f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy - h * 0.38f, h * 0.085f, p)
                p.style = Paint.Style.STROKE
            }
""" + b)
open(p, "w").write(s)
print("Glyphs GRID and INFO added")
