package io.papermc.paper.fastpaper.visibility;

/**
 * The cell the eye is in and the inclusive block range around it in which the eye may move before the next sweep.
 */
record EyeBox(int eyeX, int eyeY, int eyeZ, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
}
