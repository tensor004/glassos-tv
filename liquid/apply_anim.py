import sys
root = sys.argv[1]
p = root + "/app/src/main/java/io/github/abhishekkaisar/glassos/ControlCenter.kt"
s = open(p).read()
def rep(a, b):
    global s
    if s.count(a) != 1:
        print("PATCH FAILED in ControlCenter.kt: expected 1 match, found %d:\n%s" % (s.count(a), a)); sys.exit(1)
    s = s.replace(a, b)
rep("""        dim.animate().alpha(1f).setDuration(220).start()
        panel.alpha = 0f
        panel.scaleX = 0.35f; panel.scaleY = 0.2f
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(OvershootInterpolator(0.9f))
            .setUpdateListener { invalidateDeep(panel) }
            .withEndAction { invalidateDeep(panel) }
            .start()""", """        dim.animate().alpha(1f).setDuration(420).start()
        panel.alpha = 0f
        panel.scaleX = 0.6f; panel.scaleY = 0.5f
        // Moved as one picture (hardware layer): the glass inside is not re-drawn on every frame.
        panel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(560)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.3f, 1f))
            .withEndAction { panel.setLayerType(View.LAYER_TYPE_NONE, null); invalidateDeep(panel) }
            .start()""")
rep("""        dim.animate().alpha(0f).setDuration(180).start()
        panel.animate().alpha(0f).scaleX(0.35f).scaleY(0.2f).setDuration(190)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .setUpdateListener { invalidateDeep(panel) }
            .withEndAction { done() }
            .start()""", """        dim.animate().alpha(0f).setDuration(340).start()
        panel.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        panel.animate().alpha(0f).scaleX(0.6f).scaleY(0.5f).setDuration(380)
            .setInterpolator(android.view.animation.PathInterpolator(0.3f, 0f, 0.4f, 1f))
            .withEndAction { panel.setLayerType(View.LAYER_TYPE_NONE, null); done() }
            .start()""")
open(p, "w").write(s)
print("Control Center animation: all edits applied")
