# Writing companions

Pip, Mallow and Loop are original, locally rendered plush objects. Their forms are smooth combinations of ellipsoids or a bent ring. Surface normals determine the lighting and the direction of individual fleece strands; the eyes are shaded separately so their highlights move with the gaze. Rest and looking poses use the same fixed fiber seed. Tuck is the original optional vector cloth marker in Compose.

To regenerate the transparent assets from the repository root, use Python with NumPy and Pillow installed:

    python3 assets/companions/render.py app/src/main/res/drawable-nodpi

No assets are downloaded. The Android build uses the bundled images; it does not need Python, NumPy, Pillow, or a renderer.
