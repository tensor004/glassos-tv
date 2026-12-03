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
