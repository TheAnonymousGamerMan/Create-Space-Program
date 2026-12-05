package com.spacemod.worldgen;

/** Added to SurfaceSystem by mixin: the planet circumference of its world (0 = flat world). */
public interface PlanetSurface {
    int spacemod$circumference();

    void spacemod$setCircumference(int circumference);
}
