import sys, re
root = sys.argv[1]
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/Overlays.kt"
s = open(p).read()
a = s.index("/** Right-hand glass settings panel. */")
b = s.index("/**\n * Options for the app being moved")
assert a < b
s = s[:a] + s[b:]
open(p, "w").write(s)
print("old SettingsView removed")
